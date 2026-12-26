package com.chronos.ai

import com.chronos.ai.ai.cloudErrorText
import com.chronos.ai.ai.isRetryableCloudFailure
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class CloudApiExperienceTest {
    @Test fun retryableFailuresAreLimitedToTransientCloudConditions() {
        assertTrue(isRetryableCloudFailure(IOException("请求过于频繁或额度不足，请稍后重试 (HTTP 429)")))
        assertTrue(isRetryableCloudFailure(IOException("服务商返回错误 HTTP 503")))
        assertTrue(isRetryableCloudFailure(IOException("请求超时，请检查网络")))
        assertFalse(isRetryableCloudFailure(IOException("API Key 无效或已过期 (HTTP 401)")))
        assertFalse(isRetryableCloudFailure(IOException("接口地址或模型名不存在 (HTTP 404)")))
        assertFalse(isRetryableCloudFailure(IllegalArgumentException("bad request")))
    }

    @Test fun cloudErrorsAreClassifiedByHttpStatusAndKeepShortProviderMessage() {
        assertEquals("请求过于频繁或额度不足，请稍后重试 (HTTP 429) · rate limit", cloudErrorText(429, "rate limit"))
        assertTrue(cloudErrorText(401, "invalid key").startsWith("API Key 无效、已过期或没有该模型权限 (HTTP 401)"))
        assertTrue(cloudErrorText(503, "   ").startsWith("服务商暂时不可用，请稍后重试 (HTTP 503)"))
        assertTrue(cloudErrorText(400, "image unsupported").contains("图片"))
    }
}
