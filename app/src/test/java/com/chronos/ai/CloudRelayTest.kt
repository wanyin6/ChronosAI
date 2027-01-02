package com.chronos.ai

import com.chronos.ai.ai.*
import com.chronos.ai.data.remote.dto.ChatCompletionRequest
import com.chronos.ai.data.remote.dto.OpenAiMessage
import com.chronos.ai.data.remote.dto.StreamOptionsDto
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class CloudRelayTest {
    private val server = MockWebServer().apply { start() }
    private val client = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
    private fun call() = client.newCall(Request.Builder().url(server.url("/v1/chat/completions"))
        .post("{}".toRequestBody()).build())
    private suspend fun read(visible: (String, Boolean) -> Unit = { _, _ -> }) =
        CloudResponseReader.execute(call(), visible) { code, _ -> "服务异常 $code" }
    private val data = """{"choices":[{"delta":{"content":"主动回忆"}}]}"""
    @After fun shutdown() { server.shutdown() }

    private suspend fun compatible() = CloudResponseReader.request(
        client, server.url("/v1/chat/completions").toString(), "local-fixture",
        ChatCompletionRequest("model", listOf(OpenAiMessage.text("user", "复习")),
            stream = true, streamOptions = StreamOptionsDto(includeUsage = true)),
        { _, _ -> }, { code, _ -> cloudErrorHint(code) }
    )

    @Test fun serverDisconnectAfterAcceptingPostDoesNotReplay() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setResponseCode(401))
        val failure = runCatching {
            CloudResponseReader.request(com.chronos.ai.data.remote.OpenAiClientFactory.createOkHttpClient(),
                server.url("/v1/chat/completions").toString(), "local-fixture",
                ChatCompletionRequest("model", listOf(OpenAiMessage.text("user", "测试")), stream = true),
                { _, _ -> }, { code, _ -> cloudErrorHint(code) })
        }.exceptionOrNull()!!
        assertEquals(1, server.requestCount)
        assertTrue(isInterruptedRelay(failure))
        assertFalse(isRetryableCloudFailure(failure))
    }

    @Test fun streamOptionsRejectionKeepsStreamingWithoutUsage() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("unsupported stream_options"))
        server.enqueue(MockResponse().setBody("data: $data\n\ndata: [DONE]\n\n"))
        assertEquals("主动回忆", compatible().message.textContent)
        assertEquals(2, server.requestCount)
        assertTrue(server.takeRequest().body.readUtf8().contains("stream_options"))
        val sent = server.takeRequest()
        assertEquals("text/event-stream", sent.getHeader("Accept"))
        val raw = sent.body.readUtf8()
        assertFalse(raw.contains("stream_options"))
        assertTrue(raw.contains("\"stream\":true"))
    }

    @Test fun jsonFallbackAlsoRejectsTruncatedResponsesWithoutAnotherPost() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("streaming not supported"))
        server.enqueue(MockResponse().setBody("""{"choices":[{"finish_reason":"length","message":{"role":"assistant","content":"截断的课堂"}}]}"""))
        val failure = runCatching { compatible() }.exceptionOrNull()!!
        assertTrue(failure.message.orEmpty().contains("长度限制"))
        assertFalse(isRetryableCloudFailure(failure))
        assertEquals(2, server.requestCount)
        server.takeRequest()
        val sent = server.takeRequest()
        assertEquals("application/json", sent.getHeader("Accept"))
        assertFalse(sent.body.readUtf8().contains("\"stream"))
    }

    @Test fun secondBrokenCallInvalidatesEntireBatchInBothProtocols() = runBlocking {
        val valid = """{"id":"first","function":{"name":"create_tasks","arguments":"{}"}}"""
        for (broken in listOf(
            """{"id":"next","function":{"name":"second","arguments":"{"}}""",
            """{"id":"next","function":{"name":"","arguments":"{}"}}""",
            """{"id":"next","function":{"name":"second","arguments":"[]"}}""",
            valid
        )) {
            val calls = """{"role":"assistant","tool_calls":[$valid,$broken]}"""
            for (body in listOf("""{"choices":[{"message":$calls}]}""",
                "data: {\"choices\":[{\"delta\":$calls}]}\n\ndata: [DONE]\n\n")) {
                server.enqueue(MockResponse().setBody(body))
                val failure = runCatching { read() }.exceptionOrNull()
                assertTrue(failure is IllegalStateException)
                assertFalse(isRetryableCloudFailure(failure!!))
            }
        }
    }

    @Test fun classroomCannotRunToolsAndUnrelatedErrorsNeverTriggerImageRetry() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"role":"assistant","tool_calls":[{"id":"one","function":{"name":"create_tasks","arguments":"{}"}}]}}]}"""))
        assertTrue(runCatching { compatible() }.exceptionOrNull()?.message.orEmpty().contains("未启用"))
        assertEquals(1, server.requestCount)
        assertFalse(rejectsImageInput(CloudHttpException(400, null, cloudErrorHint(400), "invalid model")))
        assertFalse(rejectsImageInput(CloudHttpException(400, null, cloudErrorHint(400))))
        assertFalse(rejectsImageInput(CloudHttpException(401, null, "image model refused")))
        assertTrue(rejectsImageInput(CloudHttpException(400, null, cloudErrorHint(400), "unsupported image_url")))
    }

    @Test fun abruptEofNeverCommitsAnActionOrPartialText() = runBlocking {
        val tool = """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"schedule","arguments":"{}"}}]}}]}"""
        for (chunk in listOf(data, tool)) {
            var publishedFinal = false
            server.enqueue(MockResponse().setBody("data: $chunk\n\n"))
            val failure = runCatching { read { _, final -> publishedFinal = final } }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertFalse(publishedFinal)
        }
        assertEquals(2, server.requestCount)
    }

    @Test fun normalFinishWithoutDoneWorksButLengthLimitCannotPass() = runBlocking {
        server.enqueue(MockResponse().setBody("data: $data\n\ndata: {\"choices\":[{\"finish_reason\":\"stop\"}]}\n\n"))
        assertEquals("主动回忆", read().message.textContent)
        for (body in listOf(
            "data: $data\n\ndata: {\"choices\":[{\"finish_reason\":\"length\"}]}\n\ndata: [DONE]\n\n",
            """{"choices":[{"finish_reason":"length","message":{"role":"assistant","content":"incomplete"}}]}"""
        )) {
            server.enqueue(MockResponse().setBody(body))
            assertTrue(runCatching { read() }.exceptionOrNull()?.message.orEmpty().contains("长度限制"))
        }
        assertEquals(3, server.requestCount)
    }

    @Test fun ignoresMisleadingContentTypeAndDoesNotRepeatBilling() = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody(""" {"choices":[{"message":{"role":"assistant","content":"一次"}}],"usage":{"total_tokens":15}}"""))
        val result = read()
        assertEquals("一次", result.message.textContent)
        assertEquals(15, result.usage?.totalTokens)
        assertEquals(1, server.requestCount)
    }

    @Test fun doneClosesStreamWithoutWaitingForProviderSocket() = runBlocking {
        val body = "data: $data\n\ndata: [DONE]\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(body)
            .setHeader("Content-Length", body.toByteArray().size + 3000).setSocketPolicy(SocketPolicy.KEEP_OPEN))
        val updates = mutableListOf<String>()
        val result = withTimeout(3000) { read { text, _ -> updates += text } }
        assertEquals("主动回忆", result.message.textContent)
        assertEquals("主动回忆", updates.last())
        assertTrue(updates.size >= 2)
        assertEquals(1, server.requestCount)
    }

    @Test fun missingBlankLinesAndSplitUtf8Work() = runBlocking {
        server.enqueue(MockResponse().setChunkedBody(": ping\r\ndata: $data\r\ndata: $data\r\ndata: [DONE]\r\n", 2))
        assertEquals("主动回忆主动回忆", read().message.textContent)
    }

    @Test fun httpErrorDoesNotEchoOrRetryCredentials() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("private-response"))
        val failure = runCatching { read() }.exceptionOrNull() as CloudHttpException
        assertFalse(failure.message.orEmpty().contains("private-response"))
        assertFalse(isRetryableCloudFailure(failure))
        assertFalse(shouldFallbackToNonStream(failure))
        assertEquals(1, server.requestCount)
    }

    @Test fun malformedFrameCannotProducePartialResults() = runBlocking {
        server.enqueue(MockResponse().setBody("data: $data\n\ndata: {broken\n\ndata: [DONE]\n\n"))
        val failure = requireNotNull(runCatching { read() }.exceptionOrNull())
        assertFalse(isRetryableCloudFailure(failure))
        assertEquals(1, server.requestCount)
    }

    @Test fun cancellationInterruptsWaitingForHeadersAndStopsProgress() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val request = call()
        val updates = AtomicInteger(0)
        val work = launch(Dispatchers.IO) {
            CloudResponseReader.execute(request, { _, _ -> updates.incrementAndGet() }) { _, _ -> "error" }
        }
        assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
        withTimeout(2_000) { work.cancelAndJoin() }
        assertTrue(request.isCanceled())
        assertEquals(0, updates.get())
    }

    @Test fun cancellationDuringOutputDoesNotWaitForEof() = runBlocking {
        val body = "data: $data\n\n"
        server.enqueue(MockResponse().setBody(body).setHeader("Content-Length", body.toByteArray().size + 1000))
        val request = call()
        val first = CompletableDeferred<String>()
        val work = launch(Dispatchers.IO) {
            CloudResponseReader.execute(request, { content, _ -> first.complete(content) }) { _, _ -> "error" }
        }
        assertEquals("主动回忆", withTimeout(2_000) { first.await() })
        withTimeout(2_000) { work.cancelAndJoin() }
        assertTrue(request.isCanceled())
    }
}
