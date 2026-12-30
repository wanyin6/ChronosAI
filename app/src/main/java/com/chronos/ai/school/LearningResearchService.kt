package com.chronos.ai.school

import com.chronos.ai.ai.WebSearchClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Dns
import okio.Buffer
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** The bounded bodies are short-lived and never join the goal conversation or Room. */
internal class PendingResearch(val result: LearningResearchResult, val bodies: Map<String, String>)

/** Fetch without replacing any on-disk evidence until the whole review is ready to commit. */
class LearningResearchService(
    private val search: WebSearchClient,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS)
        .proxy(java.net.Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val resolved = InetAddress.getAllByName(hostname).toList()
                require(resolved.isNotEmpty() && resolved.all { address -> isRoutablePublicAddress(address) }) { "研究来源解析到非公网地址" }
                return resolved
            }
        }).build()
) {
    internal suspend fun research(goalId: String, query: String, limit: Int = 4): Result<PendingResearch> =
        withContext(Dispatchers.IO) { researchOnIo(goalId, query, limit) }

    private suspend fun researchOnIo(goalId: String, query: String, limit: Int): Result<PendingResearch> {
        val cleanQuery = query.replace(Regex("[\\p{Cc}]"), " ").trim().take(240)
        if (cleanQuery.isBlank()) return Result.failure(IllegalArgumentException("研究主题不能为空"))
        val found = search.search(cleanQuery, limit.coerceIn(1, 6)).getOrElse {
            if (it is kotlinx.coroutines.CancellationException) throw it
            return Result.success(PendingResearch(LearningResearchResult(emptyList(), "联网搜索未得到结果。课程可以继续，但当前结论不会标成已检索核验。"), emptyMap()))
        }
        val saved = mutableListOf<LearningMaterial>()
        val bodies = mutableMapOf<String, String>()
        for (item in found.take(limit.coerceIn(1, 6))) {
            coroutineContext.ensureActive()
            val parsed = parsePublicHttps(item.url) ?: continue
            val fetched = runCatching { fetchText(parsed) }.getOrNull()
            coroutineContext.ensureActive()
            val body = (fetched?.body ?: item.snippet.take(2_000)).trim().take(MAX_SNAPSHOT_CHARS)
            if (body.isBlank()) continue
            val finalUrl = fetched?.origin ?: parsed
            val tier = LearningEvidencePolicy.tier(finalUrl.host, fetched != null)
            val id = "web-" + sha256(goalId + finalUrl.toString()).take(20)
            if (saved.any { it.id == id }) continue
            bodies[id] = body
            saved += LearningMaterial(
                id = id, goalId = goalId, title = item.title.take(240), kind = MaterialKind.PUBLIC_WEB.name,
                workspacePath = "", extractedPath = "",
                sourceUrl = finalUrl.toString(), host = finalUrl.host, trustedHost = tier.startsWith("GOVERNMENT_") || tier == "KNOWN_PROVIDER_DOMAIN_CLUE",
                mimeType = fetched?.mimeType ?: "text/plain; search snippet",
                contentHash = sha256(body), characterCount = body.length,
                chunkCount = LearningRetrieval.split(body).size,
                state = if (fetched == null) MaterialState.PARTIAL.name else MaterialState.INDEXED.name,
                checkedAt = System.currentTimeMillis(),
                note = (if (fetched == null) "搜索摘要快照，仅作线索，未抓取原网页。" else
                    "HTTPS 页面已抓取。域名类别为 $tier，只是来源线索，不自动证明身份或内容准确。") +
                    (fetched?.publishedDate?.let { " 可识别发布日期：$it。" } ?: " 未识别到可靠发布日期。"),
                publishedDate = fetched?.publishedDate, sourceTier = tier,
                evidenceState = if (fetched == null) LearningEvidencePolicy.INSUFFICIENT else LearningEvidencePolicy.UNKNOWN
            )
        }
        val note = when {
            saved.isEmpty() -> "搜索到了结果，但网页未通过安全检查或内容不可读取。未将其标为已核验来源。"
            saved.any { it.state == MaterialState.PARTIAL.name } -> "已保存公开网页快照与搜索摘要。带‘摘要’标记的资料尚未抓取完整页面。"
            else -> "已保存 " + saved.size + " 个公开网页快照。官方域名标记仅是线索，关键结论仍要看原文日期与交叉来源。"
        }
        return Result.success(PendingResearch(LearningResearchResult(saved, note), bodies))
    }

    private data class FetchedPage(val body: String, val mimeType: String, val publishedDate: String?, val origin: HttpUrl)

    private suspend fun fetchText(start: HttpUrl): FetchedPage? = withContext(Dispatchers.IO) {
        var url = start
        repeat(5) { hop ->
            coroutineContext.ensureActive()
            if (!isPublicHost(url.host)) return@withContext null
            val req = Request.Builder().url(url).header("User-Agent", "ChronosAI-Learning/1.0 (+https)")
                .header("Accept", "text/html,text/plain;q=0.9").get().build()
            val response = try {
                client.newCall(req).awaitResponse()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) { return@withContext null }
            response.use { resp ->
                if (resp.code in setOf(301, 302, 303, 307, 308)) {
                    if (hop >= 4) return@withContext null
                    val location = resp.header("Location") ?: return@withContext null
                    url = url.resolve(location) ?: return@withContext null
                    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.encodedPassword.isNotEmpty() || !isPublicHost(url.host)) return@withContext null
                } else {
                    if (!resp.isSuccessful) return@withContext null
                    val type = resp.header("Content-Type").orEmpty().substringBefore(';').lowercase()
                    if (type !in setOf("text/html", "application/xhtml+xml", "text/plain")) return@withContext null
                    val body = resp.body ?: return@withContext null
                    if (body.contentLength() > MAX_PAGE_BYTES) return@withContext null
                    val source = body.source()
                    val buffer = Buffer()
                    var remaining = MAX_PAGE_BYTES + 1L
                    while (remaining > 0) {
                        coroutineContext.ensureActive()
                        val n = source.read(buffer, minOf(8_192L, remaining))
                        if (n < 0) break
                        remaining -= n
                    }
                    if (buffer.size > MAX_PAGE_BYTES) return@withContext null
                    val raw = buffer.readUtf8()
                    val publishedDate = if (type == "text/plain") null else LearningEvidencePolicy.publishedDate(raw)
                    val visible = if (type == "text/plain") raw else stripHtml(raw)
                    if (visible.length < 80) return@withContext null
                    return@withContext FetchedPage(visible.take(MAX_SNAPSHOT_CHARS), type, publishedDate, url)
                }
            }
        }
        null
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun okhttp3.Call.awaitResponse(): okhttp3.Response = kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) = continuation.resumeWith(Result.failure(e))
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                continuation.resume(response) { _, value, _ -> value.close() }
            }
        })
    }

    private fun parsePublicHttps(raw: String): HttpUrl? {
        val url = raw.toHttpUrlOrNull() ?: return null
        if (url.toString().length > 2_000 || !url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.encodedPassword.isNotEmpty()) return null
        return url.takeIf { isPublicHost(it.host) }
    }

    private fun isPublicHost(host: String): Boolean {
        if (host.equals("localhost", true) || host.endsWith(".localhost", true) || host.endsWith(".local", true)) return false
        if (host.matches(Regex("[0-9.]+")) || host.contains(':')) return false
        return runCatching {
            val addresses = InetAddress.getAllByName(host)
            addresses.isNotEmpty() && addresses.all(::isRoutablePublicAddress)
        }.getOrDefault(false)
    }

    private fun stripHtml(html: String): String = html
        .replace(Regex("(?is)<(script|style|noscript|svg|nav|footer|header)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?is)<(br|/p|/div|/li|/h[1-6]|/tr|/section|/article)[^>]*>"), "\n")
        .replace(Regex("(?s)<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'")
        .replace(Regex("&#(\\d+);")) { match -> match.groupValues[1].toIntOrNull()?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) } ?: " " }
        .replace(Regex("[\\t\\x0B\\f\\r ]+"), " ").replace(Regex(" *\\n+ *"), "\n").trim()

    private fun sha256(text: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    companion object { private const val MAX_PAGE_BYTES = 1_500_000L; private const val MAX_SNAPSHOT_CHARS = 250_000 }
}


private fun isRoutablePublicAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) return false
    val bytes = address.address.map { it.toInt() and 255 }
    if (address is Inet6Address) {
        val first = bytes[0] and 0xFF
        if ((first and 0xFE) == 0xFC || first !in 0x20..0x3F) return false
        if (bytes.take(4) == listOf(0x20, 0x01, 0x0D, 0xB8)) return false
        return true
    }
    if (bytes.size != 4) return false
    val a = bytes[0]; val b = bytes[1]; val c = bytes[2]
    return when {
        a == 0 || a == 10 || a == 127 || a >= 224 -> false
        a == 100 && b in 64..127 -> false
        a == 169 && b == 254 -> false
        a == 172 && b in 16..31 -> false
        a == 192 && (b == 168 || b == 0 || b == 2) -> false
        a == 198 && b in 18..19 -> false
        a == 198 && b == 51 && c == 100 -> false
        a == 203 && b == 0 && c == 113 -> false
        else -> true
    }
}

data class LearningResearchResult(
    val materials: List<LearningMaterial>, val note: String, val review: EvidenceReview? = null
)
