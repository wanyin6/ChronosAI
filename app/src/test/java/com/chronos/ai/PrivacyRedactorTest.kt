package com.chronos.ai

import com.chronos.ai.ai.PrivacyRedactor
import com.chronos.ai.ai.CloudHttpException
import com.chronos.ai.ai.cloudErrorHint
import com.chronos.ai.ai.cloudErrorText
import com.chronos.ai.ai.isContextOverflowError
import com.chronos.ai.ai.shouldFallbackToNonStream
import com.chronos.ai.data.local.datastore.AppConfig
import com.chronos.ai.data.remote.OpenAiClientFactory
import com.chronos.ai.data.remote.dto.FunctionCallDto
import com.chronos.ai.data.remote.dto.OpenAiMessage
import com.chronos.ai.data.remote.dto.ToolCallDto
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PrivacyRedactorTest {
    private val phone = "13800138000"
    private val email = "alice.private@example.com"
    private val id = "11010519491231002X"
    private val card = "4111111111111111"
    private val school = "厦门大学"
    private val name = "林晚晴"
    private val address = "福建省厦门市思明区思明南路422号"

    @Test fun defaultConfigurationTurnsCloudRedactionOn() {
        assertTrue(AppConfig().redactCloudPersonalData)
        val prefs = source("data/local/datastore/AppPreferences.kt")
        assertTrue(prefs.contains("prefs[Keys.REDACT_CLOUD_PERSONAL_DATA] ?: true"))
        assertTrue(source("ui/schedule/ScheduleSettingsScreen.kt").contains("发送云端前脱敏"))
    }

    @Test fun highConfidencePiiIsMaskedThenRestoredExactly() {
        val redactor = PrivacyRedactor(nonce = "TEST01")
        val input = "手机号：$phone，邮箱：$email；身份证：$id；银行卡号：$card；学号：20240001；学校：$school；姓名：$name；地址：$address；密码：VeryPass123"
        val masked = redactor.redact(input)
        for (secret in listOf(phone, email, id, card, "20240001", school, name, address, "VeryPass123")) {
            assertFalse("leaked $secret in $masked", masked.contains(secret))
        }
        assertTrue(masked.contains("{{PHONE_TEST01_1}}"))
        assertTrue(masked.contains("{{EMAIL_TEST01_1}}"))
        assertEquals(input, redactor.restore(masked))
        assertEquals("手机号：{{PHONE_TEST01_1}}", redactor.redact("手机号：$phone"))
        assertEquals("手机号：$phone", redactor.restore("手机号：{{PHONE_TEST01_1}}"))
    }

    @Test fun requestNonceIsRandomSoRelaysCannotCorrelateIdentities() {
        val a = PrivacyRedactor()
        val b = PrivacyRedactor()
        val pa = a.redact("邮箱：$email")
        val pb = b.redact("邮箱：$email")
        assertTrue(pa.contains("{{EMAIL_"))
        assertTrue(pb.contains("{{EMAIL_"))
        assertNotEquals(pa, pb)
        assertEquals("邮箱：$email", a.restore(pa))
        assertEquals("邮箱：$email", b.restore(pb))
    }

    @Test fun labelledAndSelfIntroducedNamesAreMaskedWithoutEatingOrdinaryTaskWords() {
        val r = PrivacyRedactor(nonce = "ABC123")
        val input = "我叫林晚晴，老师：王老师，姓名：周明。学生复习课程表，老师说认真复习。"
        val masked = r.redact(input)
        assertFalse(masked.contains("林晚晴"))
        assertFalse(masked.contains("周明"))
        assertTrue(masked.contains("学生复习课程表"))
        assertTrue(masked.contains("老师说认真复习"))
        assertEquals(input, r.restore(masked))
    }

    @Test fun ordinaryDatesCoursesAndOrderNumbersAreNotRemoved() {
        val text = "2026-12-28 08:00 高等数学 1-2节，订单号 202412310001，课程代码 CS101，截止时间 23:59。"
        val masked = PrivacyRedactor(nonce = "SAFE01").redact(text)
        assertEquals(text, masked)
    }

    @Test fun jsonStructuredToolArgumentsSurviveEscapeSensitiveValues() {
        val r = PrivacyRedactor(nonce = "JSON01")
        val input = """{"tasks_list":[{"title":"给林晚晴交材料","description":"邮箱：$email 手机：$phone","scheduled_date":"2026-12-31","priority":"HIGH"}],"note":"a\"b"}"""
        val masked = r.redactToolArguments(input)
        assertFalse(masked.contains(email))
        assertFalse(masked.contains(phone))
        assertTrue(masked.contains("2026-12-31"))
        assertTrue(masked.contains("HIGH"))
        val parsed: JsonObject = OpenAiClientFactory.json.parseToJsonElement(masked).jsonObject
        assertEquals("HIGH", parsed["tasks_list"]!!.jsonArray[0].jsonObject["priority"]!!.jsonPrimitive.content)
        assertEquals(input, r.restoreToolArguments(masked))
    }

    @Test fun streamedReplyRestoresPlaceholderSplitAcrossChunks() {
        val r = PrivacyRedactor(nonce = "STREAM")
        val p = r.redact("邮箱：$email").substringAfter("邮箱：")
        for (cut in 1 until p.length) {
            val partial = p.take(cut)
            assertFalse("leaked partial placeholder at $cut", r.restoreVisiblePrefix(partial).contains("{{"))
        }
        assertEquals("联系 $email。", r.restoreVisiblePrefix("联系 $p。", flush = true))
    }

    @Test fun jsonReplyEnvelopeStreamsOnlyHumanTextAndRestoresPlaceholder() {
        val r = PrivacyRedactor(nonce = "ENVELOP")
        val maskedPhone = r.redact("手机号：$phone").substringAfter("手机号：")
        val envelope = """ {"reply":"给 $maskedPhone 发消息","tool":"none"}"""
        assertFalse(r.restoreVisiblePrefix(envelope.take(15)).contains("{{"))
        assertFalse(r.restoreVisiblePrefix(envelope, flush = false).contains("reply"))
        assertEquals("给 $phone 发消息", r.restoreVisiblePrefix(envelope, flush = true))
    }

    @Test fun multimodalRawImageIsDroppedButOcrTextIsMasked() {
        val r = PrivacyRedactor(nonce = "IMAGE1")
        val message = OpenAiMessage.multimodal("手机号：$phone", listOf("data:image/png;base64,PRIVATE_PIXELS"))
        val masked = r.redactMessage(message)
        val encoded = OpenAiClientFactory.json.encodeToString(com.chronos.ai.data.remote.dto.OpenAiMessage.serializer(), masked)
        assertFalse(encoded.contains("PRIVATE_PIXELS"))
        assertFalse(encoded.contains(phone))
        assertTrue(encoded.contains("{{PHONE_IMAGE1_1}}"))
        assertEquals("手机号：$phone", r.restoreMessage(masked).textContent)
    }

    @Test fun toolCallsKeepToolNameAndRestoreArgumentsAsValidJson() {
        val r = PrivacyRedactor(nonce = "TOOL01")
        val call = ToolCallDto("c1", function = FunctionCallDto("update_task", """{"task_id":42,"fields":{"title":"联系人：$name","description":"邮箱：$email","task_type":"ONE_OFF"}}"""))
        val message = OpenAiMessage.text("assistant", null, listOf(call))
        val masked = r.redactMessage(message)
        val sent = OpenAiClientFactory.json.encodeToString(com.chronos.ai.data.remote.dto.OpenAiMessage.serializer(), masked)
        assertFalse(sent.contains(name))
        assertFalse(sent.contains(email))
        assertTrue(sent.contains("update_task"))
        assertTrue(sent.contains("task_id"))
        val restored = r.restoreMessage(masked)
        val args = restored.toolCalls!!.first().function.arguments
        assertEquals("update_task", restored.toolCalls!!.first().function.name)
        assertEquals("ONE_OFF", OpenAiClientFactory.json.parseToJsonElement(args).jsonObject["fields"]!!.jsonObject["task_type"]!!.jsonPrimitive.content)
        assertTrue(args.contains(name))
        assertTrue(args.contains(email))
    }

    @Test fun toolResultsAreMaskedOnNextRoundWithoutChangingLocalTaskWrites() {
        val r = PrivacyRedactor(nonce = "RESULT")
        val result = OpenAiMessage.text("tool", """{"status":"success","title":"联系人：$name","description":"邮箱：$email","created_count":1}""")
        val masked = r.redactMessage(result)
        val sent = masked.textContent.orEmpty()
        assertFalse(sent.contains(name))
        assertFalse(sent.contains(email))
        assertTrue(sent.contains("{{"))
        assertEquals("联系人：$name", r.restoreMessage(masked).textContent!!.let { OpenAiClientFactory.json.parseToJsonElement(it).jsonObject["title"]!!.jsonPrimitive.content })
    }

    @Test fun customTermsAreNormalizedAndMaskedRepeatedly() {
        val r = PrivacyRedactor(customTerms = listOf("  星河实验室 ", "a", "星河实验室"), nonce = "CUSTOM")
        val text = "星河实验室 的 星河实验室 项目"
        val masked = r.redact(text)
        assertFalse(masked.contains("星河实验室"))
        assertEquals(2, Regex("\\{\\{CUSTOM_CUSTOM_").findAll(masked).count())
        assertEquals(text, r.restore(masked))
    }

    @Test fun searchingPrivateTermIsRefusedButPublicQueryStaysAllowed() {
        val r = PrivacyRedactor(nonce = "SEARCH")
        assertNull(r.outboundSearchQuery("查询 $phone 的课程"))
        assertNull(r.outboundSearchQuery("查询 $email 的账号"))
        assertEquals("2026年下半年大学英语四级考试时间", r.outboundSearchQuery("2026年下半年大学英语四级考试时间"))
        assertNull(r.outboundSearchQuery("{{PHONE_OTHER_1}}"))
    }

    @Test fun jsonEmbeddedInChatIsRedactedByFieldWithoutHidingOrdinaryTasks() {
        val r = PrivacyRedactor(customTerms = listOf(name), nonce = "FIELD1")
        val nested = """{"query":"联系 $email 后查询考试时间","tasks":[{"title":"给林晚晴交材料","description":"普通复习","scheduled_date":"2026-12-31"}],"reply":"手机号：$phone"}"""
        val message = OpenAiMessage.text("user", "请看这段 JSON：$nested")
        val sent = r.redactMessage(message).textContent.orEmpty()
        assertFalse(sent.contains(email))
        assertFalse(sent.contains(name))
        assertFalse(sent.contains(phone))
        assertTrue(sent.contains("普通复习"))
        assertTrue(sent.contains("交材料"))
        assertTrue(sent.contains("查询考试时间"))
        assertTrue(sent.contains("scheduled_date"))
        val roundTrip = r.restore(sent)
        assertTrue(roundTrip.contains(email))
        assertTrue(roundTrip.contains(name))
        assertTrue(roundTrip.contains(phone))
    }

    @Test fun structuredToolDefinitionsAreCheckedBeforeCloudSending() {
        val r = PrivacyRedactor(nonce = "SCHEMA")
        val safe = com.chronos.ai.data.remote.dto.ToolDefinition(
            function = com.chronos.ai.data.remote.dto.FunctionDefinition(
                name = "create_tasks",
                description = "创建任务",
                parameters = kotlinx.serialization.json.buildJsonObject {
                    put("type", kotlinx.serialization.json.JsonPrimitive("object"))
                }
            )
        )
        assertEquals(listOf(safe), r.redactToolDefinitions(listOf(safe)))
        val suspicious = safe.copy(function = safe.function.copy(description = "联系人邮箱：$email"))
        val leakySchema = safe.copy(function = safe.function.copy(parameters = kotlinx.serialization.json.buildJsonObject {
            put("type", kotlinx.serialization.json.JsonPrimitive("object"))
            put("properties", kotlinx.serialization.json.buildJsonObject {
                put("phone", kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("string")) })
            })
        }))
        val out = r.redactToolDefinitions(listOf(suspicious, leakySchema))
        val outFunction = out.first().function
        assertFalse(outFunction.description.contains(email))
        assertFalse(outFunction.description.contains("邮箱"))
        assertTrue(outFunction.parameters.toString().contains("additionalProperties"))
        assertEquals("create_tasks", outFunction.name)
        val fallback = out[1].function
        assertTrue(fallback.parameters.toString().contains("additionalProperties"))
        assertFalse(fallback.parameters["properties"].toString().contains("phone"))
    }

    @Test fun disabledModeDoesNotAlterTextOrDropMedia() {
        val r = PrivacyRedactor(enabled = false, nonce = "OFF001")
        val input = "手机号：$phone"
        assertEquals(input, r.redact(input))
        val media = OpenAiMessage.multimodal(input, listOf("data:image/png;base64,AAAA"))
        val out = OpenAiClientFactory.json.encodeToString(com.chronos.ai.data.remote.dto.OpenAiMessage.serializer(), r.redactMessage(media))
        assertTrue(out.contains("AAAA"))
        assertTrue(out.contains(phone))
    }

    @Test fun cloudErrorMessageDoesNotEchoProviderBodyByName() {
        val r = PrivacyRedactor(nonce = "ERRORS")
        val reflected = "上游错误：姓名：$name 手机：$phone"
        val masked = r.redact(reflected)
        assertFalse(masked.contains(name))
        assertFalse(masked.contains(phone))
        assertTrue(cloudErrorText(400, masked).contains("HTTP 400"))
    }

    @Test fun hiddenProviderErrorsStillDriveStreamFallbackAndContextCompaction() {
        // The visible error is constant, while local classification sees the diagnostic.
        // PII and API keys must never be put into that visible message.
        val overflow = CloudHttpException(
            400, null, "请求参数不被模型接受（错误详情已隐藏）", "context_length_exceeded: user $phone"
        )
        assertTrue(isContextOverflowError(overflow))
        assertFalse(overflow.message.orEmpty().contains(phone))
        assertFalse(overflow.message.orEmpty().contains("context_length_exceeded"))

        val noStream = CloudHttpException(
            400, null, "请求参数不被模型接受（错误详情已隐藏）", "unsupported stream_options parameter"
        )
        assertTrue(shouldFallbackToNonStream(noStream))
        assertFalse(noStream.message.orEmpty().contains("stream_options"))

        val hint = cloudErrorHint(401)
        assertTrue(hint.contains("API Key"))
        assertFalse(hint.contains("sk-"))
    }

    @Test fun settingsAndCloudBoundariesAreWiredToSharedRedactor() {
        val settings = source("ui/schedule/ScheduleSettingsScreen.kt")
        val vm = source("ui/schedule/ScheduleSettingsViewModel.kt")
        val orchestrator = source("ai/AiOrchestrator.kt")
        val search = source("ai/WebSearchClient.kt")
        assertTrue(settings.contains("onSetCloudRedactionEnabled"))
        assertTrue(settings.contains("自定义隐私词条"))
        assertTrue(vm.contains("setCloudRedactionEnabled"))
        assertTrue(orchestrator.contains("map(exchange::redactOutbound)"))
        assertTrue(orchestrator.contains("exchange.restoreInbound"))
        assertTrue(search.contains("outboundSearchQuery"))
        assertFalse(orchestrator.contains("imageUrls = processed"))
    }

    @Test fun externalSearchDoesNotIssueHttpForPrivateQuery() = kotlinx.coroutines.runBlocking {
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        val client = okhttp3.OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet()
            error("network must not be reached for private query")
        }.build()
        val search = com.chronos.ai.ai.WebSearchClient(clientOverride = client, privacyForSearch = {
            PrivacyRedactor(nonce = "SEARCH", enabled = true)
        })
        val result = search.search("手机号：$phone 的课程")
        assertTrue(result.isFailure)
        assertEquals(0, calls.get())
        assertTrue(result.exceptionOrNull()!!.message!!.contains("未发送"))
    }

    private fun source(relativePath: String): String = listOf(
        File("app/src/main/java/com/chronos/ai/$relativePath"),
        File("src/main/java/com/chronos/ai/$relativePath")
    ).firstOrNull { it.exists() }?.readText() ?: error("Missing $relativePath")
}
