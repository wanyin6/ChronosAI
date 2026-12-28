package com.chronos.ai.ai

import com.chronos.ai.data.remote.OpenAiClientFactory
import com.chronos.ai.data.remote.dto.FunctionCallDto
import com.chronos.ai.data.remote.dto.TokenUsageDto
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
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
        probe("$message\n$diagnosticBody")
}

internal fun parseRetryAfterMillis(header: String?, nowMillis: Long = System.currentTimeMillis()): Long? {
    val value = header?.trim().orEmpty()
    if (value.isEmpty()) return null
    val seconds = value.toLongOrNull()
    if (seconds != null) return (seconds * 1000L).coerceIn(0L, 10_000L)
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
    val toolCalls: List<com.chronos.ai.data.remote.dto.ToolCallDto>?,
    val usage: TokenUsageDto?
)

/** Accumulates OpenAI-compatible SSE deltas without losing split tool arguments or reasoning. */
internal class CloudReplyAccumulator {
    private val text = StringBuilder()
    private val reasoning = StringBuilder()
    private val toolBuilders = sortedMapOf<Int, ToolCallBuilder>()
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
        val delta = (firstChoice["delta"] as? JsonObject) ?: return false

        val content = (delta["content"] as? JsonPrimitive)?.contentOrNull
        if (!content.isNullOrEmpty()) text.append(content)

        val reasoningPart = (delta["reasoning_content"] as? JsonPrimitive)?.contentOrNull
            ?: (delta["reasoning"] as? JsonPrimitive)?.contentOrNull
        if (!reasoningPart.isNullOrEmpty()) reasoning.append(reasoningPart)

        val toolCallDeltas = (delta["tool_calls"] as? kotlinx.serialization.json.JsonArray) ?: return !content.isNullOrEmpty()
        toolCallDeltas.forEach { tcElem ->
            val tcObj = runCatching { tcElem.jsonObject }.getOrNull() ?: return@forEach
            val idx = (tcObj["index"] as? JsonPrimitive)?.intOrNull ?: 0
            val builder = toolBuilders.getOrPut(idx) { ToolCallBuilder() }
            (tcObj["id"] as? JsonPrimitive)?.contentOrNull?.let { builder.id.append(it) }
            val fnObj = (tcObj["function"] as? JsonObject) ?: return@forEach
            (fnObj["name"] as? JsonPrimitive)?.contentOrNull?.let { builder.name.append(it) }
            (fnObj["arguments"] as? JsonPrimitive)?.contentOrNull?.let { builder.arguments.append(it) }
        }
        return !content.isNullOrEmpty()
    }

    fun textSnapshot(): String = text.toString()

    fun reasoningLength(): Int = reasoning.length

    fun decode(): DecodedCloudReply {
        val toolCalls = toolBuilders.entries.mapNotNull { (idx, b) ->
            val fnName = b.name.toString()
            if (fnName.isBlank()) return@mapNotNull null
            com.chronos.ai.data.remote.dto.ToolCallDto(
                id = b.id.toString().ifBlank { "call_stream_$idx" },
                type = "function",
                function = FunctionCallDto(name = fnName, arguments = b.arguments.toString().ifBlank { "{}" })
            )
        }.takeIf { it.isNotEmpty() }
        return DecodedCloudReply(
            text = text.toString().takeIf { it.isNotBlank() },
            reasoningLength = reasoning.length,
            toolCalls = toolCalls,
            usage = usage
        )
    }
}

internal fun requireSecureCloudUrl(rawBaseUrl: String): String = com.chronos.ai.data.remote.requireSecureCloudUrl(rawBaseUrl)
