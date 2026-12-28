package com.chronos.ai.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * OpenAI 兼容 Chat Completions 请求体（支持 Function Calling / Tool Use）
 */
@Serializable
data class ChatCompletionRequest(
    val model: String,
    val messages: List<OpenAiMessage>,
    val tools: List<ToolDefinition>? = null,
    @SerialName("tool_choice")
    val toolChoice: String? = null, // "auto" / "none"
    val temperature: Double? = 0.3,
    val stream: Boolean? = null,
    @SerialName("stream_options")
    val streamOptions: StreamOptionsDto? = null,
    @SerialName("max_tokens")
    val maxTokens: Int? = null
)

@Serializable
data class StreamOptionsDto(
    @SerialName("include_usage")
    val includeUsage: Boolean = true
)

/**
 * OpenAI 对话消息体（涵盖 system / user / assistant / tool 四种角色）
 */
@Serializable
data class OpenAiMessage(
    val role: String,
    val content: JsonElement? = null,
    @SerialName("tool_calls")
    val toolCalls: List<ToolCallDto>? = null,
    @SerialName("tool_call_id")
    val toolCallId: String? = null,
    val name: String? = null
) {
    val textContent: String?
        get() = when (content) {
            is JsonPrimitive -> content.contentOrNull
            is JsonArray -> content.mapNotNull { elem ->
                runCatching {
                    val obj = elem.jsonObject
                    if ((obj["type"] as? JsonPrimitive)?.contentOrNull == "text") {
                        (obj["text"] as? JsonPrimitive)?.contentOrNull
                    } else null
                }.getOrNull()
            }.joinToString("\n").takeIf { it.isNotBlank() }
            else -> null
        }

    companion object {
        fun text(
            role: String,
            content: String?,
            toolCalls: List<ToolCallDto>? = null,
            toolCallId: String? = null,
            name: String? = null
        ): OpenAiMessage = OpenAiMessage(
            role = role,
            content = content?.let { JsonPrimitive(it) },
            toolCalls = toolCalls,
            toolCallId = toolCallId,
            name = name
        )

        fun multimodal(text: String, imageDataUrls: List<String>): OpenAiMessage {
            val parts = buildJsonArray {
                add(buildJsonObject {
                    put("type", "text")
                    put("text", text)
                })
                imageDataUrls.forEach { url ->
                    add(buildJsonObject {
                        put("type", "image_url")
                        put("image_url", buildJsonObject {
                            put("url", url)
                        })
                    })
                }
            }
            return OpenAiMessage(role = "user", content = parts)
        }
    }
}

@Serializable
data class ToolDefinition(
    val type: String = "function",
    val function: FunctionDefinition
)

@Serializable
data class FunctionDefinition(
    val name: String,
    val description: String,
    val parameters: JsonObject
)

@Serializable
data class ToolCallDto(
    val id: String,
    val type: String = "function",
    val function: FunctionCallDto
)

@Serializable
data class FunctionCallDto(
    val name: String,
    val arguments: String // 大模型返回的参数 JSON 字符串
)

/**
 * OpenAI 兼容 Chat Completions 响应体
 */
@Serializable
data class ChatCompletionResponse(
    val id: String? = null,
    val choices: List<ChatChoice> = emptyList(),
    val usage: TokenUsageDto? = null,
    val error: OpenAiErrorBody? = null
)

@Serializable
data class TokenUsageDto(
    @SerialName("prompt_tokens")
    val promptTokens: Int = 0,
    @SerialName("completion_tokens")
    val completionTokens: Int = 0,
    @SerialName("total_tokens")
    val totalTokens: Int = 0,
    @SerialName("prompt_cache_hit_tokens")
    val promptCacheHitTokens: Int? = null,
    @SerialName("prompt_cache_miss_tokens")
    val promptCacheMissTokens: Int? = null,
    @SerialName("prompt_tokens_details")
    val promptTokensDetails: PromptTokensDetailsDto? = null
) {
    val resolvedCacheHitTokens: Int
        get() = promptCacheHitTokens ?: promptTokensDetails?.cachedTokens ?: 0
}

@Serializable
data class PromptTokensDetailsDto(
    @SerialName("cached_tokens")
    val cachedTokens: Int = 0
)

@Serializable
data class ChatChoice(
    val index: Int = 0,
    val message: OpenAiMessage? = null,
    @SerialName("finish_reason")
    val finishReason: String? = null
)

@Serializable
data class OpenAiErrorBody(
    val message: String? = null,
    val type: String? = null,
    val code: JsonElement? = null
)

@Serializable
data class ModelsListResponse(
    val data: List<ModelItemDto> = emptyList()
)

@Serializable
data class ModelItemDto(
    val id: String
)
