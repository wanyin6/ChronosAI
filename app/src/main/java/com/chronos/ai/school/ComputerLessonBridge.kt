package com.chronos.ai.school

import java.io.IOException
import java.net.Proxy
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

@Serializable
data class LessonAnswers(val recall: String, val transfer: String) {
    init { require(recall.length <= 4_000 && transfer.length <= 4_000) { "每题最多 4000 字" } }
    override fun toString() = "LessonAnswers(redacted)"
}

@Serializable
data class DraftConflict(val phone: LessonAnswers, val computer: LessonAnswers)

@Serializable
data class ComputerPairState(val revision: Long, val draft: LessonAnswers, val conflict: DraftConflict? = null) {
    init { require(revision >= 0) }
}

class ComputerPairingLink internal constructor(val endpoint: HttpUrl, internal val token: String, internal val pin: String)

private val codec = Json { ignoreUnknownKeys = true }
private val jsonType = "application/json; charset=utf-8".toMediaType()
private const val MAX_RESPONSE = 160 * 1024L
private val tokenFormat = Regex("[A-Za-z0-9_-]{43}")

/** Read only bounded JSON and cancel the underlying socket even while waiting for headers. */
private suspend fun OkHttpClient.exchange(request: Request, acceptConflict: Boolean = false): String =
    suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching {
                    response.use {
                        check(it.isSuccessful || (acceptConflict && it.code == 409)) {
                            if (it.code in setOf(403, 404, 410)) "配对已过期或电脑已断开，请生成新二维码。"
                            else "电脑未能接收本次请求，请检查电脑课堂。（HTTP ${it.code}）"
                        }
                        val source = requireNotNull(it.body).source()
                        check(!source.request(MAX_RESPONSE + 1)) { "电脑返回的数据超出限制" }
                        source.readUtf8()
                    }
                })
            }
        })
    }

/** Each write acknowledges the exact revision the learner saw, never the latest poll. */
class ComputerLessonSession internal constructor(
    private val endpoint: HttpUrl, private val sessionToken: String, private val client: OkHttpClient
) {
    private suspend fun exchange(path: String, body: JsonObject? = null): String {
        val request = Request.Builder().url(endpoint.newBuilder().addPathSegments("v1/$path").build())
            .header("Authorization", "Bearer $sessionToken")
        if (body != null) request.post(body.toString().toRequestBody(jsonType))
        return client.exchange(request.build(), acceptConflict = path == "draft" || path == "resolve")
    }

    suspend fun poll(): ComputerPairState = codec.decodeFromString(exchange("state"))
    suspend fun push(revision: Long, answers: LessonAnswers): ComputerPairState =
        codec.decodeFromString(exchange("draft", buildJsonObject {
            put("baseRevision", revision)
            put("recall", answers.recall)
            put("transfer", answers.transfer)
        }))

    suspend fun resolve(revision: Long, preferComputer: Boolean): ComputerPairState =
        codec.decodeFromString(exchange("resolve", buildJsonObject {
            put("baseRevision", revision)
            put("choice", if (preferComputer) "computer" else "phone")
        }))

    suspend fun close() {
        try { exchange("close", buildJsonObject { }) } finally { client.connectionPool.evictAll() }
    }
}

object ComputerLessonBridge {
    fun validatePairingLink(raw: String): ComputerPairingLink {
        require(raw.length in 1..1024) { "配对链接长度无效" }
        val uri = runCatching { URI(raw.trim()) }.getOrNull()
        require(uri != null && uri.scheme == "chronos-link" && uri.rawAuthority == "connect" &&
            uri.rawPath.isNullOrEmpty() && uri.rawFragment == null) { "请扫描 Chronos 电脑课堂的二维码" }
        val fields = uri.rawQuery.orEmpty().split('&').map { field ->
            field.substringBefore('=') to URLDecoder.decode(field.substringAfter('=', ""), "UTF-8")
        }
        val values = fields.toMap()
        require(fields.size == 3 && values.keys == setOf("url", "token", "pin")) { "配对字段无效" }
        val rawEndpoint = values.getValue("url")
        val endpoint = rawEndpoint.toHttpUrlOrNull()
        require(endpoint != null && endpoint.isHttps && endpoint.port in 1024..65535 &&
            rawEndpoint == "https://${endpoint.host}:${endpoint.port}" && isPrivateIPv4(endpoint.host)) {
            "只能连接同一局域网内的 Chronos 电脑课堂"
        }
        val token = values.getValue("token")
        val pin = values.getValue("pin")
        require(tokenFormat.matches(token) && pin.matches(Regex("sha256/[A-Za-z0-9+/]{43}="))) { "配对码或电脑指纹不完整" }
        return ComputerPairingLink(endpoint, token, pin)
    }

    private fun isPrivateIPv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4 || parts.any { (it.toIntOrNull() ?: -1) !in 0..255 || it != it.toInt().toString() }) return false
        val a = parts[0].toInt()
        val b = parts[1].toInt()
        return a == 10 || a == 172 && b in 16..31 || a == 192 && b == 168
    }

    // The QR is the trust anchor for this session. OkHttp also verifies the IP SAN.
    internal fun clientFor(pin: String): OkHttpClient {
        val expected = Base64.getDecoder().decode(pin.removePrefix("sha256/"))
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("不支持客户端证书")
            }
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val cert = chain?.singleOrNull() ?: throw CertificateException("电脑证书链无效")
                cert.checkValidity()
                if (cert.subjectX500Principal != cert.issuerX500Principal || cert.basicConstraints >= 0 ||
                    cert.keyUsage?.getOrNull(0) != true || "1.3.6.1.5.5.7.3.1" !in cert.extendedKeyUsage.orEmpty() ||
                    !MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded))) {
                    throw CertificateException("电脑课堂指纹不一致")
                }
                cert.verify(cert.publicKey)
            }
        }
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        return OkHttpClient.Builder().sslSocketFactory(ssl.socketFactory, trust).proxy(Proxy.NO_PROXY)
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS).callTimeout(9, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
    }

    @Serializable private data class Handshake(val status: String, val sessionToken: String)

    internal fun lessonPayload(lesson: LearningLesson, closedBook: Boolean): JsonObject = buildJsonObject {
        put("title", lesson.title)
        put("recallQuestion", lesson.recallQuestion)
        put("transferQuestion", lesson.transferQuestion)
        if (!closedBook) {
            put("coreIdea", lesson.coreIdea)
            put("analogy", lesson.analogy)
            put("outline", lesson.conceptMap.joinToString(" → "))
            put("steps", lesson.steps.mapIndexed { i, text -> "${i+1}. $text" }.joinToString("\n"))
            put("workedExample", lesson.workedExample)
            put("commonMistake", lesson.commonMistake)
        }
    }

    suspend fun pair(pairing: ComputerPairingLink, result: LearningLessonResult, answers: LessonAnswers): ComputerLessonSession =
        withContext(Dispatchers.IO) {
            val payload = buildJsonObject {
                put("token", pairing.token)
                put("lessonId", result.worksheetId)
                put("lesson", lessonPayload(result.lesson, result.lesson.closedBook))
                putJsonObject("draft") { put("recall", answers.recall); put("transfer", answers.transfer) }
            }.toString()
            require(payload.toByteArray().size <= 131_072) { "课件过长，仍可导出离线答题页。" }
            val client = clientFor(pairing.pin)
            val request = Request.Builder().url(pairing.endpoint.newBuilder().addPathSegments("v1/pair").build())
                .post(payload.toRequestBody(jsonType)).build()
            val handshake = codec.decodeFromString<Handshake>(client.exchange(request))
            require(handshake.status == "paired" && tokenFormat.matches(handshake.sessionToken))
            ComputerLessonSession(pairing.endpoint, handshake.sessionToken, client)
        }
}
