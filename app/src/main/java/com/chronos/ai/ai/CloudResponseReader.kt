package com.chronos.ai.ai

import com.chronos.ai.data.remote.OpenAiClientFactory
import com.chronos.ai.data.remote.dto.ChatCompletionRequest
import com.chronos.ai.data.remote.dto.ChatCompletionResponse
import com.chronos.ai.data.remote.dto.OpenAiMessage
import com.chronos.ai.data.remote.dto.TokenUsageDto
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.encodeToString
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource

internal data class CloudResponse(val message: OpenAiMessage, val usage: TokenUsageDto?)

/** A completed HTTP exchange is consumed once, even when a relay ignores stream=true. */
internal object CloudResponseReader {
    private const val MAX_LINE = 1_048_576L
    private const val MAX_JSON = 4_194_304L
    private const val MAX_STREAM = 16_777_216L
    private const val NO_REPLY = "模型没有返回可用的答案。请重试或检查模型设置。"

    /** Share limits, cancellation and finish checks between SSE, ordinary JSON and fallback. */
    suspend fun request(
        client: OkHttpClient,
        url: String,
        apiKey: String,
        request: ChatCompletionRequest,
        onProgress: (String, Boolean) -> Unit,
        safeError: (Int, String) -> String
    ): CloudResponse {
        var payload = request
        while (true) {
            currentCoroutineContext().ensureActive()
            val post = Request.Builder().url(url)
                .header("Authorization", "Bearer $apiKey")
                .header("Accept", if (payload.stream == true) "text/event-stream" else "application/json")
                .post(OpenAiClientFactory.json.encodeToString(payload)
                    .toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            val response = try {
                execute(client.newCall(post), onProgress, safeError)
            } catch (failure: CloudHttpException) {
                if (payload.stream != true || !shouldFallbackToNonStream(failure)) throw failure
                // A relay can reject usage reporting but still support streaming.
                payload = if (payload.streamOptions != null && failure.diagnosticFor { "stream_options" in it.lowercase() }) {
                    payload.copy(streamOptions = null)
                } else payload.copy(stream = null, streamOptions = null)
                continue
            }
            val allowed = request.tools.orEmpty().map { it.function.name }.toSet()
            check(response.message.toolCalls.orEmpty().all { it.function.name in allowed }) {
                "模型请求了当前未启用的工具，本次操作未执行。"
            }
            return response
        }
    }

    suspend fun execute(
        call: Call,
        onProgress: (String, Boolean) -> Unit,
        safeError: (Int, String) -> String
    ): CloudResponse = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.timeout().timeout(4, TimeUnit.MINUTES)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching {
                    response.use { resp ->
                        if (!resp.isSuccessful) {
                            val diagnostic = resp.peekBody(8_192).string()
                            throw CloudHttpException(resp.code, parseRetryAfterMillis(resp.header("Retry-After")),
                                safeError(resp.code, diagnostic), diagnostic)
                        }
                        val source = resp.body?.source() ?: throw IOException(NO_REPLY)
                        // Some providers label SSE as JSON, and some label ordinary JSON as SSE.
                        val peek = source.peek()
                        var first: Char? = null
                        for (i in 0..128) {
                            if (peek.exhausted()) break
                            val ch = peek.readUtf8CodePoint().toChar()
                            if (ch != '\uFEFF' && !ch.isWhitespace()) { first = ch; break }
                        }
                        if (first == '{') return@use readJson(source, safeError)
                        readStream(source, { text, final ->
                            if (!continuation.isActive) throw CancellationException()
                            onProgress(text, final)
                        }, safeError)
                    }
                })
            }
        })
    }

    private fun readJson(source: BufferedSource, safeError: (Int, String) -> String): CloudResponse {
        if (source.request(MAX_JSON + 1)) throw IOException("服务商返回内容过大")
        val raw = source.readUtf8().removePrefix("\uFEFF")
        val reply = try {
            OpenAiClientFactory.json.decodeFromString(ChatCompletionResponse.serializer(), raw)
        } catch (_: Exception) {
            throw IOException("服务商返回的 JSON 格式无法识别。请检查接口类型。")
        }
        reply.error?.let { throw IllegalStateException(safeError(502, it.message.orEmpty())) }
        val choice = reply.choices.firstOrNull() ?: throw IOException(NO_REPLY)
        requireComplete(choice.finishReason, explicitEnd = true)
        val message = choice.message ?: throw IOException(NO_REPLY)
        validateCloudTools(message.toolCalls, choice.finishReason)
        if (message.textContent.isNullOrBlank() && message.toolCalls.isNullOrEmpty()) throw IOException(NO_REPLY)
        return CloudResponse(message, reply.usage)
    }

    private fun requireComplete(reason: String?, explicitEnd: Boolean) {
        when (reason?.lowercase()) {
            "length", "max_tokens", "max_output_tokens" -> throw IllegalStateException("回答达到长度限制，未采用截断结果。请缩小问题范围或调整模型上限。")
            "content_filter", "error", "cancelled", "canceled" -> throw IllegalStateException("服务商提前停止生成，本次结果未采用。")
            "stop", "tool_calls", "function_call", "end_turn" -> return
            else -> if (!explicitEnd) throw IllegalStateException("生成途中断开，未收到结束标记。已保留输入，请手动重试。")
        }
    }

    private fun readStream(
        source: BufferedSource,
        publish: (String, Boolean) -> Unit,
        safeError: (Int, String) -> String
    ): CloudResponse {
        val acc = CloudReplyAccumulator()
        val frame = StringBuilder()
        var lastPublished = 0L
        var received = 0L
        var done = false
        var progress = false
        var invalid = false
        fun flush() {
            val data = frame.toString().trim()
            frame.setLength(0)
            if (data == "[DONE]") { done = true; return }
            if (data.isBlank()) return
            val visible = try { acc.accept(data) }
            catch (e: IOException) { throw IllegalStateException(safeError(502, e.message.orEmpty())) }
            catch (_: Exception) {
                // Ignore keepalives, but never execute a potentially damaged partial tool call.
                if (data.startsWith("{")) invalid = true
                return
            }
            val now = System.nanoTime()
            if (visible && (lastPublished == 0L || now - lastPublished >= 32_000_000L)) {
                lastPublished = now
                publish(acc.textSnapshot(), false)
            } else if (!progress && acc.reasoningLength() > 0 && acc.textSnapshot().isEmpty()) {
                progress = true
                publish("正在思考推理过程…", false)
            }
        }
        try {
            while (!done) {
                val end = source.indexOf('\n'.code.toByte(), 0, MAX_LINE + 1)
                if (end < 0 && source.buffer.size > MAX_LINE) throw IOException("服务商单条响应内容过大")
                val line = source.readUtf8Line()?.removePrefix("\uFEFF") ?: break
                received += (if (end >= 0) end else line.length.toLong()) + 1
                if (received > MAX_STREAM || frame.length + line.length > MAX_JSON) throw IOException("服务商返回内容过大")
                when {
                    line.isBlank() -> flush()
                    line.startsWith("data:") -> {
                        val part = line.removePrefix("data:").trimStart()
                        // Also support relays that omit blank event separators.
                        if (part == "[DONE]" || (part.startsWith('{') && frame.endsWith('}'))) flush()
                        if (frame.isNotEmpty()) frame.append('\n')
                        frame.append(part)
                        if (part.trim() == "[DONE]") flush()
                    }
                }
            }
            if (!done) flush()
        } catch (e: IOException) {
            if (received > 0 && !e.message.orEmpty().contains("内容过大")) {
                throw IllegalStateException("生成途中断开，已保留输入。请手动重试。")
            }
            throw e
        }
        if (invalid) throw IllegalStateException("服务商返回了损坏的流式数据，本次结果未采用。")
        requireComplete(acc.finishReason, done)
        val reply = acc.decode()
        if (reply.text == null && reply.toolCalls == null) {
            throw IOException(if (reply.reasoningLength > 0) "模型只输出了推理过程，请重试或关闭深度思考模式。" else NO_REPLY)
        }
        publish(acc.textSnapshot(), true)
        return CloudResponse(OpenAiMessage.text("assistant", reply.text, toolCalls = reply.toolCalls), reply.usage)
    }
}
