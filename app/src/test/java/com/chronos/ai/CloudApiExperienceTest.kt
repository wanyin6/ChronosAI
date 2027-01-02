package com.chronos.ai

import com.chronos.ai.ai.cloudErrorText
import com.chronos.ai.ai.isRetryableCloudFailure
import com.chronos.ai.ai.redactSecret
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.SocketException

class CloudApiExperienceTest {
    @Test fun interruptedRelayCannotReplayRequests() {
        assertFalse(isRetryableCloudFailure(IOException("network", SocketException("Connection reset"))))
        assertFalse(isRetryableCloudFailure(IOException("unexpected end of stream")))
        assertFalse(isRetryableCloudFailure(java.net.SocketTimeoutException("timeout")))
        assertFalse(com.chronos.ai.data.remote.OpenAiClientFactory.createOkHttpClient().retryOnConnectionFailure)
    }

    @Test fun retryableFailuresAreLimitedToTransientCloudConditions() {
        assertTrue(isRetryableCloudFailure(IOException("请求过于频繁或额度不足，请稍后重试 (HTTP 429)")))
        assertTrue(isRetryableCloudFailure(IOException("服务商返回错误 HTTP 503")))
        assertTrue(isRetryableCloudFailure(IOException("请求超时，请检查网络")))
        assertFalse("Connection reset might already be billed", isRetryableCloudFailure(SocketException("Connection reset")))
        assertFalse(isRetryableCloudFailure(IOException("API Key 无效或已过期 (HTTP 401)")))
        assertFalse(isRetryableCloudFailure(IOException("接口地址或模型名不存在 (HTTP 404)")))
        assertFalse(isRetryableCloudFailure(IllegalArgumentException("bad request")))
    }

    @Test fun cloudErrorsAreClassifiedByHttpStatusAndKeepShortProviderMessage() {
        assertEquals("请求过于频繁或额度不足，请稍后重试 (HTTP 429) · rate limit", cloudErrorText(429, "rate limit"))
        assertTrue(cloudErrorText(401, "invalid key").startsWith("API Key 无效、已过期或没有该模型权限 (HTTP 401)"))
        assertTrue(cloudErrorText(403, "forbidden").startsWith("API Key 无效、已过期或没有该模型权限 (HTTP 403)"))
        assertTrue(cloudErrorText(408, "timeout").contains("处理超时"))
        assertTrue(cloudErrorText(413, "too large").contains("请求内容过大"))
        assertTrue(cloudErrorText(422, "bad content").contains("拒绝"))
        assertTrue(cloudErrorText(503, "   ").startsWith("服务商暂时不可用，请稍后重试 (HTTP 503)"))
        assertTrue(cloudErrorText(400, "image unsupported").contains("图片"))
        assertTrue(isRetryableCloudFailure(com.chronos.ai.ai.CloudHttpException(408, null, "timeout")))
        assertFalse(isRetryableCloudFailure(com.chronos.ai.ai.CloudHttpException(413, null, "too large")))
        assertTrue(isRetryableCloudFailure(com.chronos.ai.ai.CloudHttpException(503, null, "down")))
        assertEquals("invalid [已隐藏]", redactSecret("invalid sk-test-secret", "sk-test-secret"))
    }
}
