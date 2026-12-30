package com.chronos.ai

import com.chronos.ai.school.LessonAnswers
import com.chronos.ai.ui.school.readWorksheetAnswers
import com.chronos.ai.ui.school.worksheet
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class OfflineWorksheetTest {
    private val id = "test-lesson"

    @Test fun neverAcceptsAnAnswerForAnotherLessonOrAnInvalidField() {
        fun read(data: String) = readWorksheetAnswers(id, data.reader())
        val valid = """{"id":"test-lesson","recall":"第一题","transfer":"下一题"}"""
        assertEquals(LessonAnswers("第一题", "下一题"), read("\uFEFF$valid"))
        listOf(valid.replace(id, "old-lesson"), valid.replace("第一题", "   "),
            valid.replace("\"下一题\"", "42"), valid.replace("\"第一题\"", "null"),
            valid.replace("第一题", "长".repeat(4_001)), valid + " ".repeat(32_000),
            valid.dropLast(2)).forEach { assertTrue(runCatching { read(it) }.isFailure) }
    }

    @Test fun exportedPageIsSelfContainedAndHasNoAnswerKey() {
        val html = worksheet(id, "请解释 <a> 与 <b> 的联系。", "新情况\n请举例。")
        assertTrue(html.contains("&lt;a&gt;"))
        assertTrue(html.contains("default-src 'none'"))
        assertFalse(html.contains("expectedAnswer"))
        assertFalse(html.contains("https://"))
        assertFalse(html.contains("fetch("))
        assertTrue(runCatching { worksheet("invalid id", "a", "b") }.isFailure)
        val output = File("build/reports/worksheet-demo.html")
        checkNotNull(output.parentFile).mkdirs()
        output.writeText(html)
    }
}
