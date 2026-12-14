package com.chronos.ai.data.remote

import com.chronos.ai.data.remote.dto.ChatCompletionRequest
import com.chronos.ai.data.remote.dto.ChatCompletionResponse
import com.chronos.ai.data.remote.dto.ModelsListResponse
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Url

/**
 * OpenAI 兼容协议 Retrofit 接口
 * 使用 @Url 支持用户随时切换 BYOK Base URL，无需重建整个 Retrofit 实例。
 */
interface OpenAiApiService {

    @POST
    suspend fun createChatCompletion(
        @Url fullEndpointUrl: String,
        @Header("Authorization") authorization: String,
        @Body request: ChatCompletionRequest
    ): Response<ChatCompletionResponse>

    @GET
    suspend fun listModels(
        @Url fullModelsUrl: String,
        @Header("Authorization") authorization: String
    ): Response<ModelsListResponse>

    @GET
    suspend fun getRawJson(
        @Url fullUrl: String,
        @Header("Authorization") authorization: String
    ): Response<ResponseBody>
}
