package com.chronos.ai

import com.chronos.ai.ai.WebSearchClient
import com.chronos.ai.data.remote.OpenAiClientFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class NetworkSafetyTest {
    @Test fun balanceClientHasBoundedTimeouts() {
        val client = OpenAiClientFactory.createBalanceOkHttpClient()
        assertEquals(3_000, client.connectTimeoutMillis)
        assertEquals(8_000, client.readTimeoutMillis)
        assertEquals(9_000, client.callTimeoutMillis)
        assertFalse(client.retryOnConnectionFailure)
    }

    @Test fun webSearchRejectsOversizedChunkedResponse() = runBlocking {
        val oversized = "x".repeat(2_000_001)
        val client = OkHttpClient.Builder()
            .addInterceptor {
                Response.Builder()
                    .request(it.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(oversized.toResponseBody("text/html".toMediaType()))
                    .build()
            }
            .readTimeout(3, TimeUnit.SECONDS)
            .build()
        val result = WebSearchClient(client).search("高数")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IllegalStateException)
    }

    @Test fun webSearchCancellationStopsPendingRequest() = runBlocking {
        val entered = java.util.concurrent.CountDownLatch(1)
        val client = OkHttpClient.Builder()
            .addInterceptor {
                entered.countDown()
                try {
                    Thread.sleep(10_000)
                } catch (_: InterruptedException) {
                    throw CancellationException("cancelled")
                }
                throw IOException("unreachable")
            }
            .build()
        val scope = CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
        val job = scope.launch { WebSearchClient(client).search("高数") }
        entered.await()
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
    }

    @Test fun schoolAccountAutoRenewalIsRemovedWhileCookieSyncRemains() {
        val engine = source("system/worker/CourseSyncEngine.kt")
        for (removed in listOf(
            "verifySaveCredentialsAndSync",
            "loginWithCredentials",
            "encryptZfPassword",
            ".add(\"mm\",",
            "自动续期"
        )) {
            assertFalse("CourseSyncEngine still contains $removed", engine.contains(removed))
        }
        assertTrue(engine.contains("syncCoursesNow"))
        assertTrue(engine.contains("fetchZfSoftCoursesDirectly"))
        assertTrue(engine.contains("readTextWithSizeLimit"))
        assertTrue(engine.contains("MAX_RESPONSE_BYTES"))

        val importUi = source("ui/schedule/CourseImportScreen.kt")
        for (removed in listOf("loadCredentials", "credScript", "账号密码", "自动续期")) {
            assertFalse("CourseImportScreen still contains $removed", importUi.contains(removed))
        }
        assertTrue(importUi.contains("多校通用"))

        val settings = source("ui/schedule/ScheduleSettingsScreen.kt")
        for (removed in listOf("SchoolAccountDialog", "账号自动续期", "管理本地账号")) {
            assertFalse("ScheduleSettingsScreen still contains $removed", settings.contains(removed))
        }
        assertTrue(settings.contains("教务自动同步"))
    }

    @Test fun legacySchoolAccountCredentialsArePurgedOnStartup() {
        val app = source("ChronosApp.kt")
        assertTrue(app.contains("purgeLegacyAccountCredentials"))
        val store = source("data/local/security/LocalSecretStore.kt")
        assertTrue(store.contains("LEGACY_ACCOUNT_PREFS"))
        assertTrue(store.contains("chronos_school_cred_enc"))
        assertTrue(store.contains("clear()"))
        assertEquals(1, Regex("""chronos_school_cred_aes_key""").findAll(store).count())
    }

    private fun source(relativePath: String): String {
        val candidates = listOf(
            File("app/src/main/java/com/chronos/ai/$relativePath"),
            File("src/main/java/com/chronos/ai/$relativePath")
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("Unable to locate source file: $relativePath")
    }
}
