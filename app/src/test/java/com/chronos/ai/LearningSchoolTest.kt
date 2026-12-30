package com.chronos.ai

import com.chronos.ai.data.local.entity.CourseEntity
import com.chronos.ai.data.local.entity.TaskEntity
import com.chronos.ai.data.repository.DailyScheduleSnapshot
import com.chronos.ai.school.AdaptiveLearningPlanner
import com.chronos.ai.school.LearningRetrieval
import com.chronos.ai.school.LearningUnit
import com.chronos.ai.school.LearningReviewSchedule
import com.chronos.ai.school.RecallRating
import com.chronos.ai.school.RecallState
import com.chronos.ai.school.LearningRemediation
import com.chronos.ai.school.LearningGrade
import com.chronos.ai.school.LearningMistake
import com.chronos.ai.school.LearningEvidencePolicy
import com.chronos.ai.school.EvidenceReview
import com.chronos.ai.school.EvidenceFinding
import com.chronos.ai.school.CrossGoalLearningScheduler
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
    @Test fun fsrsMatchesReferenceWithDelayedSameDayAndFailedRecalls() {
        // py-fsrs 6.3.5, no fuzz, no learning/relearning steps, default retention.
        val vector = listOf(
            doubleArrayOf(0.0, 3.0, 2.3065, 2.1181039705, 2.0),
            doubleArrayOf(3.0, 3.0, 13.8269036944, 2.1112142358, 14.0),
            doubleArrayOf(15.0, 2.0, 41.0615903852, 4.7482847616, 41.0),
            doubleArrayOf(0.0, 2.0, 41.0615903852, 6.4988950641, 41.0),
            doubleArrayOf(30.0, 1.0, 2.5232232461, 8.8344389844, 3.0),
            doubleArrayOf(0.0, 3.0, 2.5232232461, 8.8208329147, 3.0),
            doubleArrayOf(1.0, 4.0, 4.8230301283, 8.4120385933, 5.0),
            doubleArrayOf(6.0, 2.0, 8.4458089631, 8.9310655885, 8.0)
        )
        var prior: RecallState? = null
        for ((days, rating, stability, difficulty, interval) in vector) {
            val state = LearningReviewSchedule.update(prior, days.toLong(), RecallRating.entries[rating.toInt() - 1])
            assertEquals(stability, state.stability, 1e-8)
            assertEquals(difficulty, state.difficulty, 1e-8)
            assertEquals(interval.toInt(), LearningReviewSchedule.interval(state.stability, 0.90))
            prior = state
        }
    }

    @Test fun legacyUnitAndNextDayRemediationGetSafeIntervals() {
        val date = LocalDate.of(2026, 11, 15)
        val legacy = LearningUnit("u", "g", 1, "背诵单词", "运用", "", estimateMinutes = 15,
            lastStudiedDate = date.minusDays(10).toString(), intervalDays = 10)
        val goal = com.chronos.ai.school.LearningGoal(id = "g", title = "外语学习")
        assertEquals(0.10, LearningReviewSchedule.forgetting(legacy, date)!!, 1e-9)
        val lapse = LearningReviewSchedule.record(legacy, goal, date, RecallRating.AGAIN, 100)
        val retry = LearningReviewSchedule.record(lapse.copy(status = "IN_PROGRESS"), goal,
            date.plusDays(2), RecallRating.EASY, 200)
        assertEquals("MEMORY", retry.reviewProfile)
        assertEquals(1, retry.intervalDays)
        assertEquals(2, retry.reviewCount)
        assertEquals(date.plusDays(3).toString(), retry.nextReviewDate)
    }

    @Test fun fsrsUsesDifficultyRecallAndProfileSpecificRetention() {
        val first = LearningReviewSchedule.update(null, 0, RecallRating.GOOD)
        assertEquals(2.3065, first.stability, 0.0001)
        assertEquals(6.4133 - kotlin.math.exp(0.8334 * 2) + 1, first.difficulty, 0.0001)
        assertEquals(1.0, LearningReviewSchedule.retrievability(first.stability, 0), 1e-9)
        val overdue = LearningReviewSchedule.retrievability(first.stability, 10)
        assertTrue(overdue in 0.0..0.9)
        val review = LearningReviewSchedule.update(first, 10, RecallRating.GOOD)
        assertTrue(review.stability > first.stability)
        assertTrue(review.difficulty in 1.0..10.0)
        assertTrue(LearningReviewSchedule.interval(review.stability, 0.95) < LearningReviewSchedule.interval(review.stability, 0.88))
    }

    @Test fun fsrsFailureLapsesAndSameDayRetryDoesNotCreateLongInterval() {
        val start = LearningReviewSchedule.update(null, 0, RecallRating.GOOD)
        val lapse = LearningReviewSchedule.update(start, 8, RecallRating.AGAIN)
        assertTrue(lapse.stability < start.stability)
        val sameDay = LearningReviewSchedule.update(lapse, 0, RecallRating.GOOD)
        assertTrue(sameDay.stability.isFinite())
        val unit = LearningUnit("u", "g", 1, "单元", "会", "", estimateMinutes = 20, status = "MASTERED")
        val goal = com.chronos.ai.school.LearningGoal(id = "g", title = "四级备考", targetDate = "2026-12-30")
        val recorded = LearningReviewSchedule.record(unit, goal, LocalDate.parse("2026-12-29"), RecallRating.GOOD, 1234)
        assertEquals("EXAM", recorded.reviewProfile)
        assertEquals(1, recorded.intervalDays)
        assertEquals(1, recorded.reviewCount)
        val failed = LearningReviewSchedule.record(recorded.copy(status = "NEEDS_REVIEW"), goal, LocalDate.parse("2026-12-29"), RecallRating.AGAIN, 1235)
        assertEquals(null, failed.nextReviewDate)
        assertEquals(1, failed.lapses)
        assertTrue((failed.forgettingAtReview ?: -1.0) in 0.0..1.0)
    }

    @Test fun remediationUsesMissedSkillAndCannotBePassedByHighOverallScoreAlone() {
        val grade = LearningGrade(
            recallScore = 96, transferScore = 64, score = 100, confidence = 95,
            feedback = "会背诵但不会应用", mistakeTypes = listOf("TRANSFER_GAP")
        )
        val decision = LearningRemediation.decide(grade, 90)
        assertTrue(!decision.passed)
        assertEquals(RecallRating.AGAIN, decision.rating)
        assertEquals("换场景应用", LearningRemediation.activity("NEW", decision.evidence).title)
    }

    @Test fun evidenceReviewRequiresDistinctHostsAndRejectsUnboundSources() {
        val m1 = com.chronos.ai.school.LearningMaterial("m1", "g", "A", "PUBLIC_WEB", "a", "a", sourceUrl = "https://exam.gov.cn/x", host = "exam.gov.cn", contentHash = "a", sourceTier = "GOVERNMENT_DOMAIN_CLUE")
        val m2 = com.chronos.ai.school.LearningMaterial("m2", "g", "B", "PUBLIC_WEB", "b", "b", sourceUrl = "https://school.example/a", host = "school.example", contentHash = "b", sourceTier = "EDUCATION_DOMAIN_CLUE")
        val m3 = com.chronos.ai.school.LearningMaterial("m3", "g", "C", "PUBLIC_WEB", "c", "c", host = "school.example", contentHash = "c")
        val texts = mapOf("m1" to "本次考试将在公告所列时间举行", "m2" to "学校将按公告列出的考试时间组织")
        val same = EvidenceReview("CONVERGENT", "一致", listOf(EvidenceFinding("同一主张", listOf("m1", "m2"), true, quotes = texts)))
        val sources = listOf(m1, m2).map { it.copy(publishedDate = "2026-12-01") }
        fun review(value: EvidenceReview) = LearningEvidencePolicy.normalize(value, sources, "考试时间", texts, LocalDate.parse("2026-12-30"))
        assertEquals(LearningEvidencePolicy.CORROBORATED, review(same).status)
        val forged = same.copy(findings = listOf(EvidenceFinding("杜撰", listOf("not-imported"), true)))
        assertEquals(LearningEvidencePolicy.INSUFFICIENT, review(forged).status)
        val conflict = same.copy(status = "CONFLICT", findings = listOf(same.findings.first().copy(agrees = false)))
        assertEquals(LearningEvidencePolicy.CONFLICT, review(conflict).status)
        assertEquals("GOVERNMENT_DOMAIN_CLUE", LearningEvidencePolicy.tier("agency.gov.cn", true))
        assertEquals("SEARCH_SNIPPET", LearningEvidencePolicy.tier("agency.gov.cn", false))
        assertEquals("exam.gov.cn", LearningEvidencePolicy.siteKey("www.exam.gov.cn"))
        assertTrue(!LearningEvidencePolicy.normalize(same, listOf(m1, m3), "考试日期").status.equals(LearningEvidencePolicy.CORROBORATED))
        assertTrue(LearningEvidencePolicy.stale("2024-01-01", "下一次考试日期", LocalDate.parse("2026-12-29")))
        assertTrue(!LearningEvidencePolicy.stale("2026-12-28", "下一次考试日期", LocalDate.parse("2026-12-29")))
    }

    @Test fun publicationMetadataNeverTreatsExamEventDateAsPublicationDate() {
        assertEquals("2026-06-10", LearningEvidencePolicy.publishedDate("<meta property='article:published_time' content='2026-06-10T08:30:00Z'>"))
        assertEquals("2025-11-03", LearningEvidencePolicy.publishedDate("""<script type='application/ld+json'>{"datePublished":"2025-11-03"}</script>"""))
        assertEquals("2024-01-01", LearningEvidencePolicy.publishedDate("<time itemprop='datePublished' datetime='2024-01-01'></time>"))
        assertEquals(null, LearningEvidencePolicy.publishedDate("<time class='event-date' datetime='2030-01-01'>考试日期</time>"))
        assertEquals(null, LearningEvidencePolicy.publishedDate("<meta name='description' content='Exam date 2030-01-01'>"))
    }

    @Test fun lessonQualityGateRejectsLeadingAndDuplicateQuestions() {
        val lesson = LearningLesson(
            title = "函数",
            coreIdea = "函数把输入映射到输出。",
            conceptMap = listOf("输入", "映射"),
            steps = listOf("确定输入", "应用规则"),
            recallQuestion = "请解释函数。",
            transferQuestion = "请解释函数。",
            rubric = "能独立说明函数映射的规则", expectedAnswer = "函数把输入映射到输出。"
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

    @Test fun priorityDoesNotInventAvailableStudyMinutes() {
        val today = LocalDate.now()
        val days = (0..2).map { offset ->
            val date = today.plusDays(offset.toLong())
            DailyScheduleSnapshot(date.toString(), date.dayOfWeek.value, 1, emptyList(), emptyList())
        }
        val unit = LearningUnit("u", "g", 1, "练习", "完成", "通过", estimateMinutes = 120)
        val low = AdaptiveLearningPlanner.plan("g", listOf(unit), days, today = today, priority = 0)
        val high = AdaptiveLearningPlanner.plan("g", listOf(unit), days, today = today, priority = 4)
        assertEquals(low.availableMinutes, high.availableMinutes)
    }

    @Test fun crossGoalSchedulerPrioritizesUrgentGoalAndPreservesStartedProgress() {
        val today = LocalDate.parse("2026-12-29")
        val days = (0..1).map { offset ->
            val date = today.plusDays(offset.toLong())
            DailyScheduleSnapshot(date.toString(), date.dayOfWeek.value, 1, emptyList(), emptyList())
        }
        val urgent = com.chronos.ai.school.LearningGoal(id = "urgent", title = "考试", targetDate = today.toString(), priority = 4, status = "ACTIVE")
        val calm = com.chronos.ai.school.LearningGoal(id = "calm", title = "编程", targetDate = today.plusDays(1).toString(), priority = 1, status = "ACTIVE")
        val u1 = LearningUnit("u1", "urgent", 1, "紧急", "掌握", "通过", estimateMinutes = 60)
        val u2 = LearningUnit("u2", "calm", 1, "普通", "掌握", "通过", estimateMinutes = 60)
        val fixed = com.chronos.ai.school.LearningDayItem("fixed", "urgent", "u1", today.toString(), durationMinutes = 30, status = "IN_PROGRESS")
        val high = com.chronos.ai.school.LearningDayItem("high", "urgent", "u1", today.plusDays(1).toString(), durationMinutes = 60)
        val low = com.chronos.ai.school.LearningDayItem("low", "calm", "u2", today.toString(), durationMinutes = 60)
        val result = CrossGoalLearningScheduler.rebalance(listOf(urgent, calm), listOf(u1, u2), listOf(fixed, high, low), days, today)
        assertTrue(result.atRiskGoalIds.isEmpty())
        assertEquals(today.toString(), result.items.first { it.id == "high" }.dateIso)
        assertEquals(today.plusDays(1).toString(), result.items.first { it.id == "low" }.dateIso)
        assertEquals(fixed, result.items.first { it.id == "fixed" })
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
