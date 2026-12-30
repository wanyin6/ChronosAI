package com.chronos.ai

import com.chronos.ai.school.*
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.io.File
import java.net.Proxy
import java.net.URLEncoder
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ComputerClassTest {
    private val example = "chronos-link://connect?token=" + "Q".repeat(43) + "&pin=sha256%2F" + "B".repeat(43) + "%3D&url="
    private val privateIp = "https://192.168.1.4:38471"
    private fun parse(url: String, suffix: String = "") = ComputerLessonBridge.validatePairingLink(example + URLEncoder.encode(url, "UTF-8") + suffix)

    @Test fun validatesEndpointAndRejectsDuplicateOrAmbiguousFields() {
        assertEquals("192.168.1.4", parse(privateIp).endpoint.host)
        listOf("http://192.168.1.4:38471", "https://8.8.8.8:8888", "https://localhost:8443",
            "https://127.0.0.1:8443", "https://172.32.1.1:8443", "https://192.168.001.2:1234",
            "https://user@192.168.0.1:8443", "https://10.0.0.1:443", "https://10.1.1.1:9876/path",
            "$privateIp#x", "$privateIp?x=y").forEach { assertTrue(it, runCatching { parse(it) }.isFailure) }
        listOf("&url=extra", "&pin=extra", "&token=extra", "&extra=1", "#fragment").forEach {
            assertTrue(runCatching { parse(privateIp, it) }.isFailure)
        }
        val client = ComputerLessonBridge.clientFor(parse(privateIp).pin)
        assertEquals(Proxy.NO_PROXY, client.proxy)
        assertFalse(client.followRedirects)
        assertFalse(client.retryOnConnectionFailure)
    }

    private val lesson = LearningLesson(title = "演算", coreIdea = "core", recallQuestion = "如何判断？",
        transferQuestion = "请迁移应用。", expectedAnswer = "privateAnswer", rubric = "privateRubric",
        sourceIds = listOf("privateMaterial"), sources = listOf(LearningSourceRef(title = "privateFile")))

    @Test fun minimalWorksheetDoesNotSendAnswersOrSources() {
        val normal = ComputerLessonBridge.lessonPayload(lesson, false)
        val closed = ComputerLessonBridge.lessonPayload(lesson, true)
        assertFalse(normal.toString().contains("private"))
        assertTrue(normal.containsKey("coreIdea"))
        assertEquals(setOf("title", "recallQuestion", "transferQuestion"), closed.keys)
    }

    @Test fun realQrAndPinnedTlsTalksToDesktop() {
        val python = System.getenv("CHRONOS_DESKTOP_PYTHON")
        assumeTrue("Set CHRONOS_DESKTOP_PYTHON to run the Windows companion contract", !python.isNullOrBlank())
        val script = listOf(File("../desktop/contract_fixture.py"), File("desktop/contract_fixture.py")).first { it.isFile }
        val process = ProcessBuilder(python, "-X", "utf8", script.absolutePath).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val reader = process.inputStream.bufferedReader()
        val writer = process.outputStream.bufferedWriter()
        try {
            val matrix = Base64.getDecoder().decode(requireNotNull(reader.readLine()))
            val size = kotlin.math.sqrt(matrix.size.toDouble()).toInt()
            val pixels = IntArray(matrix.size) { if (matrix[it].toInt() == 1) 0 else 0xffffff }
            val source = RGBLuminanceSource(size, size, pixels)
            val decoded = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
            val link = ComputerLessonBridge.validatePairingLink(decoded)
            val local = "https://127.0.0.1:${link.endpoint.port}".toHttpUrl()
            val pair = ComputerPairingLink(local, link.token, link.pin)
            val example = LearningLessonResult(LearningUnit("u", "g", 1, "t", "o", "c", estimateMinutes = 30), lesson, "id")
            val draft = LessonAnswers("初始回答", "示例")
            runBlocking {
                withTimeout(25_000) {
                    val wrong = ComputerPairingLink(local, link.token, "sha256/" + "A".repeat(43) + "=")
                    assertTrue(runCatching { ComputerLessonBridge.pair(wrong, example, draft) }.isFailure)
                    val session = ComputerLessonBridge.pair(pair, example, draft)
                    assertTrue(runCatching { ComputerLessonBridge.pair(pair, example, draft) }.isFailure)
                    assertEquals(draft, session.poll().draft)
                    writer.write("inspect\n"); writer.flush()
                    val fields = reader.readLine()
                    assertFalse(fields.contains("expectedAnswer"))
                    assertTrue(fields.contains("transferQuestion"))
                    val phone = LessonAnswers("回答🙂", "多行\n文本")
                    val written = session.push(0, phone)
                    assertEquals(1L, written.revision)
                    writer.write("answer\n"); writer.flush()
                    assertEquals("conflict", reader.readLine())
                    val conflict = session.poll()
                    assertEquals(phone, conflict.conflict?.phone)
                    assertEquals("电脑新情境", conflict.conflict?.computer?.transfer)
                    val resolved = session.resolve(conflict.revision, true)
                    assertEquals("PC", resolved.draft.recall)
                    assertNull(resolved.conflict)
                    session.close()
                    assertTrue(runCatching { session.poll() }.isFailure)
                }
            }
        } finally {
            writer.close()
            process.destroy()
        }
    }
}
