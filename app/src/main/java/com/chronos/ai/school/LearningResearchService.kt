package com.chronos.ai.school

import com.chronos.ai.ai.WebSearchClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** Search public sources and snapshot bounded text into the app-private workspace. */
class LearningResearchService(
    private val search: WebSearchClient,
    private val workspace: LearningMaterialWorkspace,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
) {
    suspend fun research(goalId: String, query: String, limit: Int = 4): Result<LearningResearchResult> =
        withContext(Dispatchers.IO) { researchOnIo(goalId, query, limit) }

    private suspend fun researchOnIo(goalId: String, query: String, limit: Int): Result<LearningResearchResult> {
        val cleanQuery = query.replace(Regex("[\\p{Cc}]"), " ").trim().take(240)
        if (cleanQuery.isBlank()) return Result.failure(IllegalArgumentException("研究主题不能为空"))
        val found = search.search(cleanQuery, limit.coerceIn(1, 6)).getOrElse {
            return Result.success(LearningResearchResult(emptyList(), "联网搜索未得到结果。课程可以继续，但当前结论不会标成已检索核验。"))
        }
        val saved = mutableListOf<LearningMaterial>()
        for (item in found.take(limit.coerceIn(1, 6))) {
            coroutineContext.ensureActive()
            val parsed = parsePublicHttps(item.url) ?: continue
            val fetched = runCatching { fetchText(parsed) }.getOrNull()
            coroutineContext.ensureActive()
            val body = fetched?.first ?: item.snippet.take(2_000)
            if (body.isBlank()) continue
            val trusted = isOfficialHost(parsed.host)
            val id = "web-" + sha256(goalId + parsed.toString()).take(20)
            val snapshot = workspace.storePublicSnapshot(goalId, id, item.title, parsed.toString(), parsed.host, body)
            saved += LearningMaterial(
                id = id, goalId = goalId, title = snapshot.title, kind = MaterialKind.PUBLIC_WEB.name,
                workspacePath = snapshot.extractedPath, extractedPath = snapshot.extractedPath,
                sourceUrl = snapshot.url, host = snapshot.host, trustedHost = trusted,
                mimeType = fetched?.second ?: "text/plain; search snippet",
                contentHash = snapshot.contentHash, characterCount = snapshot.characterCount,
                chunkCount = snapshot.chunkCount,
                state = if (fetched == null) MaterialState.PARTIAL.name else MaterialState.INDEXED.name,
                checkedAt = System.currentTimeMillis(),
                note = if (fetched == null) "搜索摘要快照，仅作线索，未抓取原网页。" else if (trusted)
                    "HTTPS 页面已抓取。教育或政府域名标记只是线索，不自动证明页面内容正确。"
                else "HTTPS 页面已抓取。该来源未被确认为官方机构，关键结论需交叉核对。"
            )
        }
        val note = when {
            saved.isEmpty() -> "搜索到了结果，但网页未通过安全检查或内容不可读取。未将其标为已核验来源。"
            saved.any { it.state == MaterialState.PARTIAL.name } -> "已保存公开网页快照与搜索摘要。带‘摘要’标记的资料尚未抓取完整页面。"
            else -> "已保存 " + saved.size + " 个公开网页快照。官方域名标记仅是线索，关键结论仍要看原文日期与交叉来源。"
        }
        return Result.success(LearningResearchResult(saved, note))
    }

    private suspend fun fetchText(start: HttpUrl): Pair<String, String>? = withContext(Dispatchers.IO) {
        var url = start
        repeat(5) { hop ->
            coroutineContext.ensureActive()
            if (!isPublicHost(url.host)) return@withContext null
            val req = Request.Builder().url(url).header("User-Agent", "ChronosAI-Learning/1.0 (+https)")
                .header("Accept", "text/html,text/plain;q=0.9").get().build()
            val response = runCatching { client.newCall(req).execute() }.getOrNull() ?: return@withContext null
            response.use { resp ->
                if (resp.code in setOf(301, 302, 303, 307, 308)) {
                    if (hop >= 4) return@withContext null
                    val location = resp.header("Location") ?: return@withContext null
                    url = url.resolve(location) ?: return@withContext null
                    if (!url.isHttps || url.port != 443) return@withContext null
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
                        val n = source.read(buffer, minOf(8_192L, remaining))
                        if (n < 0) break
                        remaining -= n
                    }
                    if (buffer.size > MAX_PAGE_BYTES) return@withContext null
                    val raw = buffer.readUtf8()
                    val visible = if (type == "text/plain") raw else stripHtml(raw)
                    if (visible.length < 80) return@withContext null
                    return@withContext visible.take(MAX_SNAPSHOT_CHARS) to type
                }
            }
        }
        null
    }

    private fun parsePublicHttps(raw: String): HttpUrl? {
        val url = raw.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.encodedPassword.isNotEmpty()) return null
        return url.takeIf { isPublicHost(it.host) }
    }

    private fun isPublicHost(host: String): Boolean {
        if (host.equals("localhost", true) || host.endsWith(".localhost", true) || host.endsWith(".local", true)) return false
        if (host.matches(Regex("[0-9.]+")) || host.contains(':')) return false
        return runCatching {
            val addresses = InetAddress.getAllByName(host)
            addresses.isNotEmpty() && addresses.all { address ->
                val bytes = address.address
                val uniqueLocalV6 = address is Inet6Address && (bytes[0].toInt() and 0xFE) == 0xFC
                !address.isAnyLocalAddress && !address.isLoopbackAddress && !address.isLinkLocalAddress &&
                    !address.isSiteLocalAddress && !address.isMulticastAddress && !uniqueLocalV6
            }
        }.getOrDefault(false)
    }

    private fun isOfficialHost(host: String): Boolean =
        host == "gov.cn" || host.endsWith(".gov.cn", true) || host == "edu.cn" || host.endsWith(".edu.cn", true) ||
            host.endsWith(".gov", true) || host.endsWith(".edu", true) ||
            host == "ielts.org" || host.endsWith(".ielts.org", true) || host == "ets.org" || host.endsWith(".ets.org", true) ||
            host == "collegeboard.org" || host.endsWith(".collegeboard.org", true)

    private fun stripHtml(html: String): String = html
        .replace(Regex("(?is)<(script|style|noscript|svg|nav|footer|header)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?is)<(br|/p|/div|/li|/h[1-6]|/tr|/section|/article)[^>]*>"), "\n")
        .replace(Regex("(?s)<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'")
        .replace(Regex("&#(\\d+);")) { match -> match.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: " " }
        .replace(Regex("[\\t\\x0B\\f\\r ]+"), " ").replace(Regex(" *\\n+ *"), "\n").trim()

    private fun sha256(text: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    companion object { private const val MAX_PAGE_BYTES = 1_500_000L; private const val MAX_SNAPSHOT_CHARS = 250_000 }
}

data class LearningResearchResult(val materials: List<LearningMaterial>, val note: String)
