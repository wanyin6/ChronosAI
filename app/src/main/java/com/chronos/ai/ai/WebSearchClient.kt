package com.chronos.ai.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class WebSearchItem(
    val title: String,
    val url: String,
    val snippet: String
)

/**
 * 免 API Key、国内直连可用的联网搜索客户端（基于 cn.bing.com）
 */
class WebSearchClient {

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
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

        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val bingItems = runCatching {
            val url = "https://cn.bing.com/search?q=$encoded"
            val request = Request.Builder()
                .url(url)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
                )
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .get()
                .build()

            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("搜索引擎返回 HTTP ${resp.code}")
                }
                parseBingHtml(resp.body?.string().orEmpty(), limit)
            }
        }.getOrNull().orEmpty()

        if (bingItems.isNotEmpty()) {
            return@withContext Result.success(bingItems)
        }

        // Bing 无结果或失败时，降级尝试搜狗移动版
        val sogouItems = runCatching {
            val url = "https://m.sogou.com/web/searchList.jsp?keyword=$encoded"
            val request = Request.Builder()
                .url(url)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
                )
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .get()
                .build()
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("备用搜索返回 HTTP ${resp.code}")
                }
                parseSogouHtml(resp.body?.string().orEmpty(), limit)
            }
        }.getOrNull().orEmpty()

        if (sogouItems.isNotEmpty()) {
            Result.success(sogouItems)
        } else {
            Result.failure(IllegalStateException("未检索到有效网页结果，请换个关键词重试"))
        }
    }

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
