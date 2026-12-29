package com.chronos.ai

import com.chronos.ai.data.local.entity.CourseEntity
import com.chronos.ai.data.local.entity.TaskEntity
import com.chronos.ai.data.repository.DailyScheduleSnapshot
import com.chronos.ai.school.AdaptiveLearningPlanner
import com.chronos.ai.school.LearningRetrieval
import com.chronos.ai.school.LearningUnit
import com.chronos.ai.school.LearningReviewSchedule
import com.chronos.ai.school.LearningLesson
import com.chronos.ai.school.LearningQualityGate
import com.chronos.ai.school.LearningSearchSafety
import com.chronos.ai.school.streamedJsonString
import com.chronos.ai.data.local.backup.ChronosBackupPayload
import com.chronos.ai.data.local.backup.LearningMaterialBackup
import com.chronos.ai.data.local.backup.LocalBackupValidation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlinx.serialization.encodeToString

class LearningSchoolTest {
    @Test fun adaptiveReviewBringsWeakAnswersBackSooner() {
        assertEquals(1, LearningReviewSchedule.nextInterval(14, 58, 80, 3, mistakeCount = 1))
        assertEquals(3, LearningReviewSchedule.nextInterval(14, 72, 60, 2))
        assertEquals(90, LearningReviewSchedule.nextInterval(14, 96, 92, 3))
    }
    @Test fun lessonQualityGateRejectsLeadingAndDuplicateQuestions() {
        val lesson = LearningLesson(
            title = "函数",
            coreIdea = "函数把输入映射到输出。",
            conceptMap = listOf("输入", "映射"),
            steps = listOf("确定输入", "应用规则"),
            recallQuestion = "请解释函数。",
            transferQuestion = "请解释函数。",
            expectedAnswer = "函数把输入映射到输出。"
        )
        assertTrue(LearningQualityGate.validateLesson(lesson, false).isFailure)
    }

    @Test fun publicSearchQueryRemovesPersonalDataAtTheNetworkBoundary() {
        val query = LearningSearchSafety.sanitizeQuery("四级官方考试时间，邮箱 zhangsan@example.com，手机号 13800138000")
        assertTrue(query.contains("四级官方考试时间"))
        assertTrue(!query.contains("zhangsan@example.com"))
        assertTrue(!query.contains("13800138000"))
    }
    @Test fun oldBackupRemainsReadableAndNewBackupIncludesLearningEvidence() {
        val old = kotlinx.serialization.json.Json.decodeFromString<ChronosBackupPayload>(
            "{\"version\":1,\"exportedAt\":1,\"courses\":[],\"tasks\":[],\"chatMessages\":[]}"
        )
        LocalBackupValidation.validate(old)
        assertTrue(old.learningGoals.isEmpty())

        val goal = com.chronos.ai.school.LearningGoal(id = "goal")
        val unit = LearningUnit("unit", "goal", 1, "基础", "解释", "复述", estimateMinutes = 20)
        val material = com.chronos.ai.school.LearningMaterial(
            id = "material", goalId = "goal", title = "课程讲义", kind = "UPLOAD",
            workspacePath = "restored/material.txt", extractedPath = "restored/material.txt",
            contentHash = "hash"
        )
        val payload = old.copy(
            learningGoals = listOf(goal), learningUnits = listOf(unit),
            learningMaterials = listOf(LearningMaterialBackup(material, "只恢复提取文本"))
        )
        LocalBackupValidation.validate(payload)
        val restored = kotlinx.serialization.json.Json.decodeFromString<ChronosBackupPayload>(
            kotlinx.serialization.json.Json.encodeToString(payload)
        )
        assertEquals("只恢复提取文本", restored.learningMaterials.single().extractedText)
        assertEquals("unit", restored.learningUnits.single().id)
    }

    @Test fun learningBackupRejectsOrphanedEvidenceBeforeRestore() {
        val payload = ChronosBackupPayload(
            learningGoals = listOf(com.chronos.ai.school.LearningGoal(id = "goal")),
            learningUnits = listOf(LearningUnit("unit", "goal", 1, "基础", "解释", "复述", estimateMinutes = 20)),
            learningMaterials = listOf(LearningMaterialBackup(
                com.chronos.ai.school.LearningMaterial("m", "missing-goal", "资料", "UPLOAD", "x", "x", contentHash = "h"), "文字"
            ))
        )
        try {
            LocalBackupValidation.validate(payload)
            throw AssertionError("orphaned material must be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("学习资料记录无效"))
        }
    }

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

    @Test fun higherPriorityGoalReceivesMoreCapacityWithSameCalendar() {
        val today = LocalDate.now()
        val days = (0..2).map { offset ->
            val date = today.plusDays(offset.toLong())
            DailyScheduleSnapshot(date.toString(), date.dayOfWeek.value, 1, emptyList(), emptyList())
        }
        val unit = LearningUnit("u", "g", 1, "练习", "完成", "通过", estimateMinutes = 120)
        val low = AdaptiveLearningPlanner.plan("g", listOf(unit), days, today = today, priority = 0)
        val high = AdaptiveLearningPlanner.plan("g", listOf(unit), days, today = today, priority = 4)
        assertTrue(high.availableMinutes >= low.availableMinutes)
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
        assertTrue(html.contains("localStorage.setItem"))
        assertTrue(html.contains("localStorage.removeItem"))
    }
}
