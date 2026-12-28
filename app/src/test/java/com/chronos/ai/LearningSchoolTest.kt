package com.chronos.ai

import com.chronos.ai.data.local.entity.CourseEntity
import com.chronos.ai.data.local.entity.TaskEntity
import com.chronos.ai.data.repository.DailyScheduleSnapshot
import com.chronos.ai.school.AdaptiveLearningPlanner
import com.chronos.ai.school.LearningRetrieval
import com.chronos.ai.school.LearningUnit
import com.chronos.ai.school.streamedJsonString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class LearningSchoolTest {
    @Test fun lessonStreamExposesOnlyDecodedVisibleField() {
        val complete = """{"coreIdea":"第一行\n\u8bfe\u5802","expectedAnswer":"教师专用答案"}"""
        assertEquals("第一行\n课堂", streamedJsonString(complete, "coreIdea"))
        assertEquals("逐步讲解", streamedJsonString("""{"coreIdea":"逐步讲解""", "coreIdea"))
        assertTrue(!streamedJsonString(complete, "coreIdea").contains("教师专用答案"))
    }

    @Test fun retrievalReturnsAttributableSmallExcerpts() {
        val source = "--- 第 3 页 ---\n主动回忆可以通过先合上书，再用自己的话解释概念。\n\n间隔复习应该在逐渐拉长的间隔中进行。"
        val hits = LearningRetrieval.search("m1", "教材", source, "主动回忆", limit = 2)
        assertEquals(1, hits.size)
        assertEquals("第 3 页", hits.single().locator)
        assertTrue(hits.single().excerpt.contains("主动回忆"))
    }

    @Test fun retrievalContextDoesNotContainUnselectedDocumentTail() {
        val hits = LearningRetrieval.search("m1", "教材", "这是关于四级词汇的章节。另一个无关章节包含秘密尾巴。", "四级词汇")
        val context = LearningRetrieval.buildPromptContext(listOf("m1" to "教材"), hits)
        assertTrue(context.contains("四级词汇"))
        assertTrue(!context.contains("秘密尾巴"))
    }

    @Test fun planUsesDayCapacityWithoutFixingClockTime() {
        val today = LocalDate.now()
        val calendar = (0..2).map { offset ->
            val date = today.plusDays(offset.toLong())
            DailyScheduleSnapshot(
                date = date.toString(), dayOfWeek = date.dayOfWeek.value, weekNumber = 1,
                courses = if (offset == 0) listOf(CourseEntity(courseName = "课", dayOfWeek = 1, startTime = "08:00", endTime = "18:00")) else emptyList(),
                tasks = if (offset == 1) listOf(TaskEntity(title = "DDL", scheduledDate = date.toString(), durationMinutes = 120)) else emptyList()
            )
        }
        val unit = LearningUnit("u1", "g1", 1, "词汇", "掌握 30 个词", "能在新句子中正确使用", metric = "词", targetCount = 30, estimateMinutes = 90)
        val result = AdaptiveLearningPlanner.plan("g1", listOf(unit), calendar, today = today)
        assertTrue(result.items.isNotEmpty())
        assertTrue(result.items.all { it.startMinute == null })
        assertTrue(result.items.sumOf { it.targetCount } <= 30)
    }

    @Test fun scheduleRiskIsExplicitWhenDeadlineCapacityIsInsufficient() {
        val today = LocalDate.now()
        val calendar = listOf(DailyScheduleSnapshot(today.toString(), today.dayOfWeek.value, 1, emptyList(), emptyList()))
        val unit = LearningUnit("u1", "g1", 1, "大课", "完成", "通过", estimateMinutes = 2_400)
        val result = AdaptiveLearningPlanner.plan("g1", listOf(unit), calendar, today = today)
        assertEquals("AT_RISK", result.risk)
        assertTrue(result.explanation.contains("超过可安排容量"))
    }

    @Test fun reservedWorkAndDailyTargetsAreConserved() {
        val today = LocalDate.now()
        val days = (0L..6L).map { offset ->
            DailyScheduleSnapshot(today.plusDays(offset).toString(), 1, 1, emptyList(), emptyList())
        }
        val unit = LearningUnit("u", "g", 1, "阅读", "精读", "复述", metric = "篇", targetCount = 12, estimateMinutes = 180)
        val result = AdaptiveLearningPlanner.plan("g", listOf(unit), days, today = today, reserved = mapOf(today.toString() to 90))
        assertEquals(6, result.items.size)
        assertEquals(12, result.items.sumOf { it.targetCount })
        assertEquals(180, result.items.sumOf { it.durationMinutes })
        assertTrue(result.items.none { it.dateIso == today.toString() })
    }

    @Test fun worksheetTreatsQuestionAsText() {
        val html = com.chronos.ai.ui.school.worksheet("id", "</textarea><script>bad()", "a & b")
        assertTrue(html.contains("&lt;script&gt;bad()"))
        assertTrue(html.contains("a &amp; b"))
    }
}
