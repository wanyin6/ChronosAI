package com.chronos.ai.ai

import com.chronos.ai.data.remote.OpenAiClientFactory
import com.chronos.ai.data.remote.dto.FunctionCallDto
import com.chronos.ai.data.remote.dto.TokenUsageDto
import com.chronos.ai.data.remote.dto.ToolCallDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.io.IOException

internal class CloudHttpException(
    val statusCode: Int,
    val retryAfterMs: Long?,
    message: String,
    /**
     * Raw provider diagnostics are kept only in memory for local protocol classification.
     * Never append this to a user-facing message: some relays echo submitted text or credentials in errors.
     */
    private val diagnosticBody: String = ""
) : IOException(message) {
    internal fun diagnosticFor(probe: (String) -> Boolean): Boolean =
        probe(diagnosticBody.ifBlank { message.orEmpty() })
}

internal fun parseRetryAfterMillis(header: String?, nowMillis: Long = System.currentTimeMillis()): Long? {
    val value = header?.trim().orEmpty()
    if (value.isEmpty()) return null
    val seconds = value.toLongOrNull()
    if (seconds != null) return seconds.coerceIn(0L, 10L) * 1000L
    return runCatching {
        val date = java.time.ZonedDateTime.parse(value, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
        (date.toInstant().toEpochMilli() - nowMillis).coerceIn(0L, 10_000L)
    }.getOrNull()
}

internal fun cloudTemperature(modelName: String): Double? {
    val model = modelName.lowercase()
    return if (model.startsWith("o1") || model.startsWith("o3") || model.startsWith("o4") ||
        model.startsWith("gpt-5")) null else 0.3
}

internal fun isContextOverflowError(error: Throwable): Boolean {
    fun matches(raw: String): Boolean {
        val text = raw.lowercase()
        return text.contains("context_length_exceeded") || text.contains("context length") ||
            text.contains("maximum context") || text.contains("too many tokens") ||
            text.contains("token limit") || text.contains("token budget") ||
            text.contains("prompt is too long") || text.contains("too long") && text.contains("token")
    }
    if (error is CloudHttpException) return error.diagnosticFor(::matches)
    return matches(error.message ?: "")
}

internal fun shouldFallbackToNonStream(error: Throwable): Boolean {
    val http = error as? CloudHttpException ?: return false
    if (http.statusCode != 400) return false
    return http.diagnosticFor { raw ->
        val text = raw.lowercase()
        text.contains("stream_options") || text.contains("streaming") ||
            text.contains("stream=true") || text.contains("stream is not") ||
            text.contains("does not support stream")
    }
}

/** Retry without the image only when the provider actually rejected image input. */
internal fun rejectsImageInput(error: Throwable?): Boolean {
    val http = error as? CloudHttpException ?: return false
    if (http.statusCode !in setOf(400, 415, 422)) return false
    return http.statusCode == 415 || http.diagnosticFor { raw ->
        if (raw.startsWith(cloudErrorHint(http.statusCode))) return@diagnosticFor false
        val text = raw.lowercase()
        listOf("image", "vision", "multimodal", "multi-modal", "图片", "图像", "多模态").any(text::contains)
    }
}

/** An incomplete second call must never cause the first action to run on its own. */
internal fun validateCloudTools(calls: List<ToolCallDto>?, reason: String?) {
    val invalid = "模型返回的工具指令不完整，本次操作未执行。请重新发送。"
    if (calls.isNullOrEmpty()) {
        check(reason?.lowercase() !in setOf("tool_calls", "function_call")) { invalid }
        return
    }
    val seen = mutableSetOf<String>()
    check(calls.size <= 128) { invalid }
    for (call in calls) {
        check(call.type == "function" && call.id.isNotBlank() && seen.add(call.id) && call.function.name.isNotBlank()) { invalid }
        val arguments = call.function.arguments
        check(arguments.length <= 1_048_576 && runCatching {
            Json.parseToJsonElement(arguments) is JsonObject
        }.getOrDefault(false)) { invalid }
    }
}

/** A 400 explicitly blaming max_tokens allows one retry without that optional field. Never retry auth or quota errors. */
internal fun rejectsMaxTokens(error: Throwable): Boolean {
    val http = error as? CloudHttpException ?: return false
    if (http.statusCode != 400) return false
    return http.diagnosticFor { raw ->
        val text = raw.lowercase()
        text.contains("max_tokens") || text.contains("max_completion_tokens") || text.contains("max tokens") ||
            text.contains("max_output_tokens") || text.contains("maximum token") && text.contains("parameter")
    } && !isContextOverflowError(error)
}

internal data class DecodedCloudReply(
    val text: String?,
    val reasoningLength: Int,
    val toolCalls: List<ToolCallDto>?,
    val usage: TokenUsageDto?
)

/** Accumulates OpenAI-compatible SSE deltas without losing split tool arguments or reasoning. */
internal class CloudReplyAccumulator {
    private val text = StringBuilder()
    private var reasoningChars = 0
    private val toolBuilders = sortedMapOf<Int, ToolCallBuilder>()
    var finishReason: String? = null
        private set
    var usage: TokenUsageDto? = null
        private set

    private class ToolCallBuilder {
        val id = StringBuilder()
        val name = StringBuilder()
        val arguments = StringBuilder()
    }

    /** @return true when visible assistant text grew. */
    fun accept(payload: String): Boolean {
        val chunk = OpenAiClientFactory.json.parseToJsonElement(payload).jsonObject
        (chunk["error"] as? JsonObject)?.let { err ->
            val message = (err["message"] as? JsonPrimitive)?.contentOrNull
                ?: (err["code"] as? JsonPrimitive)?.contentOrNull
                ?: "未知错误"
            throw IOException("服务商返回错误：$message")
        }
        chunk["usage"]?.let { usageElem ->
            runCatching { OpenAiClientFactory.json.decodeFromJsonElement(TokenUsageDto.serializer(), usageElem) }
                .getOrNull()?.let { usage = it }
        }
        val choices = (chunk["choices"] as? kotlinx.serialization.json.JsonArray) ?: return false
        val firstChoice = choices.firstOrNull()?.let { runCatching { it.jsonObject }.getOrNull() } ?: return false
        (firstChoice["finish_reason"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
            finishReason = it
        }
        val delta = (firstChoice["delta"] as? JsonObject) ?: (firstChoice["message"] as? JsonObject) ?: return false

        val content = (delta["content"] as? JsonPrimitive)?.contentOrNull
        if (!content.isNullOrEmpty()) text.append(content)

        val reasoningPart = (delta["reasoning_content"] as? JsonPrimitive)?.contentOrNull
            ?: (delta["reasoning"] as? JsonPrimitive)?.contentOrNull
        if (!reasoningPart.isNullOrEmpty()) reasoningChars += reasoningPart.length

        val toolCallDeltas = delta["tool_calls"]?.takeUnless { it == JsonNull } ?: return !content.isNullOrEmpty()
        require(toolCallDeltas is JsonArray)
        toolCallDeltas.forEachIndexed { position, tcElem ->
            val tcObj = tcElem.jsonObject
            val idx = if ("index" in tcObj) requireNotNull((tcObj["index"] as? JsonPrimitive)?.intOrNull) else position
            require(idx in 0..127)
            require(tcObj["type"] == null || tcObj["type"] == JsonNull || tcObj["type"] == JsonPrimitive("function"))
            val builder = toolBuilders.getOrPut(idx) { ToolCallBuilder() }
            (tcObj["id"] as? JsonPrimitive)?.contentOrNull?.let { builder.id.append(it) }
            val fnObj = tcObj["function"]?.takeUnless { it == JsonNull }?.jsonObject ?: return@forEachIndexed
            (fnObj["name"] as? JsonPrimitive)?.contentOrNull?.let { builder.name.append(it) }
            (fnObj["arguments"] as? JsonPrimitive)?.contentOrNull?.let { builder.arguments.append(it) }
        }
        return !content.isNullOrEmpty()
    }

    fun textSnapshot(): String = text.toString()

    fun reasoningLength(): Int = reasoningChars

    fun decode(): DecodedCloudReply {
        val toolCalls = toolBuilders.entries.mapIndexed { position, (idx, b) ->
            check(position == idx) { "工具指令缺少片段，未执行任何操作。" }
            ToolCallDto(
                id = b.id.toString().ifBlank { "call_stream_$idx" },
                type = "function",
                function = FunctionCallDto(name = b.name.toString(), arguments = b.arguments.toString())
            )
        }.takeIf { it.isNotEmpty() }
        validateCloudTools(toolCalls, finishReason)
        return DecodedCloudReply(
            text = text.toString().takeIf { it.isNotBlank() },
            reasoningLength = reasoningChars,
            toolCalls = toolCalls,
            usage = usage
        )
    }
}

internal fun requireSecureCloudUrl(rawBaseUrl: String): String = com.chronos.ai.data.remote.requireSecureCloudUrl(rawBaseUrl)
