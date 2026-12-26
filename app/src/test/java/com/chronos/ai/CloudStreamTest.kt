package com.chronos.ai

import com.chronos.ai.ai.CloudHttpException
import com.chronos.ai.ai.CloudReplyAccumulator
import com.chronos.ai.ai.cloudTemperature
import com.chronos.ai.ai.isContextOverflowError
import com.chronos.ai.ai.parseRetryAfterMillis
import com.chronos.ai.ai.shouldFallbackToNonStream
import com.chronos.ai.ai.requireSecureCloudUrl
import com.chronos.ai.ai.estimatePromptTokens
import com.chronos.ai.data.remote.dto.OpenAiMessage
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class CloudStreamTest {
    @Test fun streamAccumulatesTextReasoningAndToolFragments() {
        val acc = CloudReplyAccumulator()
        assertFalse(acc.accept("""{"choices":[{"delta":{"reasoning_content":"先想"}}]}"""))
        assertFalse(acc.accept("""{"choices":[{"delta":{"reasoning_content":"一下"}}]}"""))
        assertEquals(4, acc.reasoningLength())
        assertTrue(acc.accept("""{"choices":[{"delta":{"content":"好的，"}}]}"""))
        assertTrue(acc.accept("""{"choices":[{"delta":{"content":"已安排"}}]}"""))
        assertFalse(acc.accept("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_a","function":{"name":"create_tasks","arguments":"{\"title\":"}}]}}]}"""))
        assertFalse(acc.accept("""{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"取件\"}"}}]}}]}"""))
        assertEquals("好的，已安排", acc.decode().text)
        assertEquals(1, acc.decode().toolCalls?.size)
        assertEquals("create_tasks", acc.decode().toolCalls?.first()?.function?.name)
        assertEquals("{\"title\":\"取件\"}", acc.decode().toolCalls?.first()?.function?.arguments)
    }

    @Test fun reasoningOnlyIsNotMistakenForFinalAnswer() {
        val acc = CloudReplyAccumulator()
        assertFalse(acc.accept("""{"choices":[{"delta":{"reasoning_content":"隐藏思考"}}]}"""))
        assertNull(acc.decode().text)
        assertTrue(acc.reasoningLength() > 0)
    }

    @Test fun inStreamErrorObjectFailsFast() {
        val acc = CloudReplyAccumulator()
        try {
            acc.accept("""{"error":{"message":"quota exceeded"}}""")
            fail("expected error")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("quota exceeded"))
        }
    }

    @Test fun retryAfterSupportsSecondsAndHttpDate() {
        assertEquals(2000L, parseRetryAfterMillis("2"))
        assertEquals(5000L, parseRetryAfterMillis("5"))
        assertEquals(10000L, parseRetryAfterMillis("999"))
        assertNull(parseRetryAfterMillis(null))
        assertNull(parseRetryAfterMillis("not-a-date"))
        assertEquals(0L, parseRetryAfterMillis("Wed, 21 Oct 2015 07:28:04 GMT"))
    }

    @Test fun modelCapabilitiesAvoidUnsupportedParameters() {
        assertNull(cloudTemperature("o3-mini"))
        assertNull(cloudTemperature("gpt-5.2"))
        assertEquals(0.3, cloudTemperature("gpt-4o-mini")!!, 0.0)
        assertTrue(shouldFallbackToNonStream(CloudHttpException(400, null, "unsupported stream_options param")))
        assertFalse(shouldFallbackToNonStream(CloudHttpException(401, null, "stream is unauthorized")))
        assertFalse(shouldFallbackToNonStream(CloudHttpException(429, null, "stream rate limit")))
    }

    @Test fun insecureRemoteBaseUrlIsRejectedBeforeSendingApiKey() {
        try { requireSecureCloudUrl("http://api.example.com/v1"); fail("expected insecure url rejection") } catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("HTTPS")) }
        assertEquals("https://api.example.com/v1", requireSecureCloudUrl(" https://api.example.com/v1 "))
        assertEquals("http://127.0.0.1:8080/v1", requireSecureCloudUrl("http://127.0.0.1:8080/v1"))
    }

    @Test fun secureUrlRejectsCredentialsAndMalformedRemoteAddresses() {
        try { requireSecureCloudUrl("https://user:pass@api.example.com/v1"); fail("expected userinfo rejection") } catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("用户名")) }
        try { requireSecureCloudUrl("not a url"); fail("expected malformed url rejection") } catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("格式")) }
        assertEquals("http://localhost:8080/v1", requireSecureCloudUrl("http://localhost:8080/v1"))
        try { requireSecureCloudUrl("http://[::1]:8080/v1"); fail("IPv6 loopback is intentionally not allowed until cleartext policy supports it") } catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("HTTPS")) }
        assertTrue(estimatePromptTokens("你好世界") >= 4)
        assertTrue(estimatePromptTokens("hello world") >= 1)
        val multimodal = OpenAiMessage.multimodal("看图", listOf("data:image/jpeg;base64,AAAA"))
        assertTrue(estimatePromptTokens(listOf(multimodal)) >= 520)
    }

    @Test fun contextOverflowDetectionDoesNotTriggerOnRateLimit() {
        assertTrue(isContextOverflowError(IOException("This model's maximum context length is 8192 tokens")))
        assertTrue(isContextOverflowError(IOException("context_length_exceeded")))
        assertFalse(isContextOverflowError(IOException("HTTP 429 token rate limit")))
        assertFalse(isContextOverflowError(IOException("HTTP 503 maximum overloaded")))
    }
}
