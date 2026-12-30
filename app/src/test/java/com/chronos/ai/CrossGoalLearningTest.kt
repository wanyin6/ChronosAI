package com.chronos.ai

import com.chronos.ai.data.local.entity.CourseEntity
import com.chronos.ai.data.repository.DailyScheduleSnapshot
import com.chronos.ai.school.*
import java.time.LocalDate
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class CrossGoalLearningTest {
    @Test fun teacherSeesOnlyOutstandingPracticeInARepeatedUnit() {
        val lesson = LearningUnit("chapter", "goal", 1, "语法", "应用", "", metric = "题", estimateMinutes = 80)
        val one = LearningDayItem("a", "goal", lesson.id, "2026-03-01", durationMinutes = 25, targetCount = 5, status = "COMPLETED")
        val two = one.copy(id = "b", targetCount = 8, status = "NEEDS_REPLAN", completedCount = 3)
        val progress = practiceScope(lesson, two, listOf(one, two))
        assertTrue(progress.contains("剩余 5 题"))
        assertTrue(progress.contains("第 9 至 13 项"))
        assertTrue(practiceScope(lesson, two.copy(completedCount = 8), listOf(one, two)).contains("不重复布置"))
        assertTrue(practiceScope(lesson, two.copy(kind = "REVIEW"), listOf(one, two)).contains("到期复习"))
    }

    private val day = LocalDate.of(2026, 12, 20)
    private val today = day.toString()
    private val tomorrow = day.plusDays(1).toString()
    private val late = day.minusDays(2).toString()
    private val calendar = (0L..4L).map { DailyScheduleSnapshot(day.plusDays(it).toString(), 1, 1, emptyList(), emptyList()) }
    private val a = LearningGoal("a", targetDate = tomorrow, priority = 4, status = "ACTIVE")
    private val b = LearningGoal("b", targetDate = today, priority = 1, status = "ACTIVE")
    private val ua = LearningUnit("ua", "a", 1, "A", "practice", "test", metric = "题", estimateMinutes = 90)
    private val ub = ua.copy(id = "ub", goalId = "b")
    private val first = LearningDayItem("first", "a", "ua", today, durationMinutes = 90, targetCount = 9)
    private val other = first.copy(id = "other", goalId = "b", unitId = "ub")

    @Test fun previewsAndUnrecordedHistoryDontStealCapacity() {
        val yesterday = first.copy(id = "yesterday", dateIso = late)
        val result = CrossGoalLearningScheduler.rebalance(listOf(a, b.copy(status = "READY")), listOf(ua, ub),
            listOf(yesterday, first, other), calendar, day)
        assertEquals(yesterday, result.items.first())
        assertEquals(today, result.items[1].dateIso)
        assertEquals(other, result.items.last())
        assertTrue(result.explanation.contains("尚未核实"))
        assertNull(CrossGoalLearningScheduler.recentCompletion(listOf(yesterday), setOf("a"), day))
    }

    @Test fun closerDeadlineBeatsPriorityButPriorityBreaksTies() {
        fun allocate(deadline: String) = CrossGoalLearningScheduler.rebalance(listOf(a, b.copy(targetDate = deadline)),
            listOf(ua, ub), listOf(first, other), calendar, day).items
        assertEquals(tomorrow, allocate(today).first().dateIso)
        assertEquals(today, allocate(tomorrow).first().dateIso)
    }

    @Test fun firstPassPreservesSpacedPaceAndSecondPassSplitsToKeepDeadline() {
        val spaced = listOf(first.copy(durationMinutes = 15), first.copy(id = "later", dateIso = tomorrow, durationMinutes = 15))
        val ok = CrossGoalLearningScheduler.rebalance(listOf(a), listOf(ua), spaced, calendar, day)
        assertEquals(listOf(today, tomorrow), ok.items.map { it.dateIso })
        val reviews = listOf(first.copy(id = "r1", durationMinutes = 30, kind = "REVIEW"),
            first.copy(id = "r2", durationMinutes = 45, kind = "REVIEW", dateIso = tomorrow))
        val split = CrossGoalLearningScheduler.rebalance(listOf(a), listOf(ua), reviews + first, calendar, day)
        val new = split.items.filter { it.kind == "NEW" }
        assertTrue(split.atRiskGoalIds.isEmpty())
        assertEquals(reviews, split.items.take(2))
        assertEquals(2, new.size)
        assertEquals(90, new.sumOf { it.durationMinutes })
        assertEquals(9, new.sumOf { it.targetCount })
        assertEquals(4, split.items.distinctBy { it.id }.size)
    }

    @Test fun confirmedMissedItemCanMoveButUnconfirmedAndPartialRowsStay() {
        val correction = first.copy(status = "NEEDS_REPLAN", dateIso = late, completedCount = 2, durationMinutes = 65)
        val partial = first.copy(id = "p", status = "PARTIAL", dateIso = late, durationMinutes = 30)
        val result = CrossGoalLearningScheduler.rebalance(listOf(a), listOf(ua), listOf(correction, partial), calendar, day)
        assertEquals(tomorrow, result.items.first().dateIso)
        assertEquals(2, result.items.first().completedCount)
        assertEquals(partial, result.items.last())
    }

    @Test fun fullDayAndInfeasiblePlanNeverFabricateAvailability() {
        val full = calendar.first().copy(courses = listOf(CourseEntity(courseName = "实验", dayOfWeek = 1, startTime = "08:00", endTime = "20:00")))
        assertEquals(0, AdaptiveLearningPlanner.capacity(full).effortMinutes)
        val failed = CrossGoalLearningScheduler.rebalance(listOf(b), listOf(ub), listOf(other), listOf(full), day)
        assertEquals(setOf("b"), failed.atRiskGoalIds)
        assertEquals(listOf(other), failed.items)
        val small = AdaptiveLearningPlanner.plan("a", listOf(ua), calendar, today = day)
        assertEquals(450, small.availableMinutes)
    }

    @Test fun randomizedSchedulesConserveMinutesCountsAndNeverDoubleBook() {
        val random = Random(31)
        repeat(200) {
            val rows = (1..random.nextInt(1, 11)).map { index ->
                val base = if (random.nextBoolean()) first else other
                base.copy(id = "row-$index", durationMinutes = random.nextInt(5, 90),
                    targetCount = random.nextInt(1, 500), createdAt = index.toLong())
            }
            val goals = listOf(a.copy(targetDate = calendar.last().date), b.copy(targetDate = calendar[2].date))
            val result = CrossGoalLearningScheduler.rebalance(goals, listOf(ua, ub), rows, calendar, day)
            if (result.atRiskGoalIds.isNotEmpty()) assertEquals(rows, result.items) else {
                assertTrue(result.items.groupBy { it.dateIso }.values.all { pieces -> pieces.sumOf { it.durationMinutes } <= 90 })
                for (goal in goals) {
                    val old = rows.filter { it.goalId == goal.id }
                    val new = result.items.filter { it.goalId == goal.id }
                    assertEquals(old.sumOf { it.durationMinutes }, new.sumOf { it.durationMinutes })
                    assertEquals(old.sumOf { it.targetCount }, new.sumOf { it.targetCount })
                    assertTrue(new.all { it.dateIso <= requireNotNull(goal.targetDate) && it.startMinute == null })
                }
            }
        }
    }
}
