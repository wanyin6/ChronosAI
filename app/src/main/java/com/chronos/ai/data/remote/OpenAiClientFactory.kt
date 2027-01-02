package com.chronos.ai.data.remote

import com.chronos.ai.BuildConfig
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit

/**
 * OkHttp / Retrofit 客户端与 URL 规范化工厂
 */
object OpenAiClientFactory {

    /**
     * 容错型全局 JSON 解析器：
     * - ignoreUnknownKeys: 兼容各家厂商（DeepSeek / SiliconFlow / OneAPI 等）返回的额外字段
     * - isLenient: 允许非严格 JSON
     * - explicitNulls = false: 省略 null 字段，避免部分 API 拒收 null tool_calls
     */
    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun createOkHttpClient(): OkHttpClient {
        val logging = HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) {
                HttpLoggingInterceptor.Level.BASIC
            } else {
                HttpLoggingInterceptor.Level.NONE
            }
        }

        return OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS) // 兼顾长文本/推理模型响应耗时
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .addInterceptor(logging)
            .build()
    }

    /** Short-lived client for optional balance probes; chat keeps its longer timeouts. */
    fun createBalanceOkHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(3, TimeUnit.SECONDS)
            .callTimeout(9, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    fun createService(client: OkHttpClient = createOkHttpClient()): OpenAiApiService {

        val retrofit = Retrofit.Builder()
            .baseUrl("https://api.openai.com/v1/") // 实际请求使用 @Url 动态覆盖
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()

        return retrofit.create(OpenAiApiService::class.java)
    }

    /**
     * 智能规范化用户填写的 Base URL，统一拼接出正确的 chat/completions 地址。
     * 示例兼容：
     * - "https://api.openai.com/v1" -> "https://api.openai.com/v1/chat/completions"
     * - "https://api.deepseek.com" -> "https://api.deepseek.com/v1/chat/completions"
     * - "https://xxx.com/v1/chat/completions" -> 保持不变
     */
    fun resolveChatCompletionsUrl(rawBaseUrl: String): String {
        val trimmed = rawBaseUrl.trim().trimEnd('/')
        if (trimmed.isBlank()) {
            return "https://api.openai.com/v1/chat/completions"
        }
        return when {
            trimmed.endsWith("/chat/completions", ignoreCase = true) -> trimmed
            trimmed.endsWith("/v1", ignoreCase = true) -> "$trimmed/chat/completions"
            Regex(".*/v\\d+$", RegexOption.IGNORE_CASE).matches(trimmed) -> "$trimmed/chat/completions"
            else -> "$trimmed/v1/chat/completions"
        }
    }

    /**
     * 根据 Base URL 解析出标准 /models 接口地址
     */
    fun resolveModelsUrl(rawBaseUrl: String): String {
        val trimmed = rawBaseUrl.trim().trimEnd('/')
        if (trimmed.isBlank()) {
            return "https://api.openai.com/v1/models"
        }
        return when {
            trimmed.endsWith("/models", ignoreCase = true) -> trimmed
            trimmed.endsWith("/chat/completions", ignoreCase = true) ->
                trimmed.removeSuffix("/chat/completions") + "/models"
            trimmed.endsWith("/v1", ignoreCase = true) -> "$trimmed/models"
            Regex(".*/v\\d+$", RegexOption.IGNORE_CASE).matches(trimmed) -> "$trimmed/models"
            else -> "$trimmed/v1/models"
        }
    }

    /**
     * 从任意 Base URL 提取主机根地址（如 https://api.deepseek.com）
     */
    fun resolveApiOrigin(rawBaseUrl: String): String {
        val trimmed = rawBaseUrl.trim().trimEnd('/')
        if (trimmed.isBlank()) return "https://api.openai.com"
        val cleaned = trimmed
            .removeSuffix("/chat/completions")
            .removeSuffix("/models")
            .replace(Regex("/v\\d+$", RegexOption.IGNORE_CASE), "")
            .trimEnd('/')
        return cleaned.ifBlank { "https://api.openai.com" }
    }
}
