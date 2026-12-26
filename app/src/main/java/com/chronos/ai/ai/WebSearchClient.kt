package com.chronos.ai.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class WebSearchItem(
    val title: String,
    val url: String,
    val snippet: String
)

/**
 * 免 API Key、国内直连可用的联网搜索客户端（基于 cn.bing.com）
 */
class WebSearchClient(
    private val clientOverride: OkHttpClient? = null
) {

    private val client: OkHttpClient by lazy {
        clientOverride ?: OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    suspend fun search(query: String, limit: Int = 6): Result<List<WebSearchItem>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("搜索关键词不能为空"))
        }
        if (trimmed.length > 300) {
            return@withContext Result.failure(IllegalArgumentException("搜索关键词过长，请精简到 300 字以内"))
        }

        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val bingItems = try {
            parseBingHtml(
                fetchHtml(
                    url = "https://cn.bing.com/search?q=$encoded",
                    userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
                ),
                limit
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }

        if (bingItems.isNotEmpty()) {
            return@withContext Result.success(bingItems)
        }

        // Bing 无结果或失败时，降级尝试搜狗移动版
        val sogouItems = try {
            parseSogouHtml(
                fetchHtml(
                    url = "https://m.sogou.com/web/searchList.jsp?keyword=$encoded",
                    userAgent = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
                ),
                limit
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }

        if (sogouItems.isNotEmpty()) {
            Result.success(sogouItems)
        } else {
            Result.failure(IllegalStateException("未检索到有效网页结果，请换个关键词重试"))
        }
    }

    private suspend fun fetchHtml(url: String, userAgent: String): String =
        suspendCancellableCoroutine { continuation ->
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .get()
                .build()
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            // Reading the body inside OkHttp's dispatcher callback would tie
            // up a callback thread. Execute on IO so cancellation still calls
            // call.cancel() promptly without blocking the caller's dispatcher.
            clientDispatcher.execute {
                try {
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) {
                            throw IllegalStateException("搜索引擎返回 HTTP ${resp.code}")
                        }
                        val body = resp.body ?: return@execute continuation.resume("")
                        val declared = body.contentLength()
                        if (declared > MAX_HTML_BYTES) throw IOException("搜索结果页过大")
                        val bounded = Buffer()
                        val source = body.source()
                        var remaining = MAX_HTML_BYTES + 1L
                        while (remaining > 0) {
                            val read = source.read(bounded, minOf(8_192L, remaining))
                            if (read == -1L) break
                            remaining -= read
                        }
                        if (bounded.size > MAX_HTML_BYTES) throw IOException("搜索结果页过大")
                        val html = bounded.readUtf8()
                        if (!continuation.isCancelled) continuation.resume(html)
                    }
                } catch (e: IOException) {
                    if (!continuation.isCancelled) continuation.resumeWithException(e)
                } catch (e: Exception) {
                    if (!continuation.isCancelled) continuation.resumeWithException(e)
                }
            }
        }

    companion object {
        private const val MAX_HTML_BYTES = 2_000_000L
    }

    private val clientDispatcher
        get() = client.dispatcher.executorService

    private fun parseSogouHtml(html: String, limit: Int): List<WebSearchItem> {
        val items = mutableListOf<WebSearchItem>()
        val blockRegex = Regex("<div class=\"vrResult\"[^>]*>([\\s\\S]*?)</div>\\s*</div>", RegexOption.IGNORE_CASE)
        val linkRegex = Regex("<a[^>]*href=\"([^\"]+)\"[^>]*>([\\s\\S]*?)</a>", RegexOption.IGNORE_CASE)
        val snippetRegex = Regex("<p[^>]*>([\\s\\S]*?)</p>", RegexOption.IGNORE_CASE)

        for (match in blockRegex.findAll(html)) {
            if (items.size >= limit) break
            val block = match.groupValues[1]
            val linkMatch = linkRegex.find(block) ?: continue
            val href = decodeHtml(linkMatch.groupValues[1])
            val title = cleanHtmlText(linkMatch.groupValues[2])
            if (title.isBlank()) continue
            val snippet = snippetRegex.find(block)?.groupValues?.get(1)?.let { cleanHtmlText(it) }.orEmpty()
            items.add(WebSearchItem(title = title, url = href, snippet = snippet))
        }
        return items
    }

    private fun parseBingHtml(html: String, limit: Int): List<WebSearchItem> {
        val items = mutableListOf<WebSearchItem>()
        val blockRegex = Regex("<li class=\"b_algo\"[^>]*>([\\s\\S]*?)</li>", RegexOption.IGNORE_CASE)
        val titleRegex = Regex("<h2[^>]*>\\s*<a[^>]*href=\"([^\"]+)\"[^>]*>([\\s\\S]*?)</a>", RegexOption.IGNORE_CASE)
        val snippetRegex = Regex("<div class=\"b_caption\"[^>]*>[\\s\\S]*?<p[^>]*>([\\s\\S]*?)</p>", RegexOption.IGNORE_CASE)

        for (match in blockRegex.findAll(html)) {
            if (items.size >= limit) break
            val block = match.groupValues[1]
            val titleMatch = titleRegex.find(block) ?: continue
            val href = decodeHtml(titleMatch.groupValues[1])
            val title = cleanHtmlText(titleMatch.groupValues[2])
            if (title.isBlank()) continue

            val snippet = snippetRegex.find(block)?.groupValues?.get(1)?.let { cleanHtmlText(it) }.orEmpty()
            items.add(WebSearchItem(title = title, url = href, snippet = snippet))
        }
        return items
    }

    private fun cleanHtmlText(raw: String): String {
        return decodeHtml(raw.replace(Regex("<[^>]+>"), " "))
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun decodeHtml(text: String): String {
        return text
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace("&ensp;", " ")
            .replace("&#0183;", "·")
            .replace("&middot;", "·")
    }
}
