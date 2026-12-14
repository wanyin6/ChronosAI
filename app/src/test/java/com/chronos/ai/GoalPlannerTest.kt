package com.chronos.ai

import com.chronos.ai.ai.local.localHistory
import com.chronos.ai.data.local.entity.*
import com.chronos.ai.data.repository.*
import java.time.*
import org.junit.Assert.*
import org.junit.Test

class GoalPlannerTest {
    private val date = LocalDate.of(2026,12,14)
    private val now = date.atTime(12,0)
    private val goal = GoalSpec("四级","词",120,30,date.plusDays(2),LocalTime.of(19,0),
        LocalTime.of(20,0),1,60,false,TaskPriority.HIGH)
    private fun day(n: Int, tasks: List<TaskEntity> = emptyList(), courses: List<CourseEntity> = emptyList()): DailyScheduleSnapshot {
        val d = date.plusDays(n.toLong())
        return DailyScheduleSnapshot(d.toString(),d.dayOfWeek.value,1,courses,tasks)
    }
    private val meeting = TaskEntity(title="会议",scheduledDate=date.toString(),scheduledTime="19:00",durationMinutes=30)

    @Test fun worksAroundExistingTimeAndPreservesProgress() {
        val plan = GoalPlanner.plan(goal,listOf(day(0,listOf(meeting)),day(1),day(2)),now)
        assertEquals(listOf(30,60),plan.days.map { it.count })
        assertEquals("19:30",plan.days.first().time)
        val tasks = plan.tasks(goal)
        assertEquals("四级 · 30词",tasks.first().title)
        assertTrue(tasks.last().description.contains("61–120"))
        assertTrue(tasks.all { it.priority == TaskPriority.HIGH && it.priorityLocked })
    }
    @Test fun secondGoalUsesOnlyRemainingSlots() {
        val first = GoalPlanner.plan(goal,listOf(day(0),day(1)),now).tasks(goal)
        val next = goal.copy(title="听力",total=2,done=0,minutesPerUnit=15)
        val plan = GoalPlanner.plan(next,listOf(day(0,listOf(first[0])),day(1,listOf(first[1]))),now)
        assertEquals(0,plan.shortage)
        assertEquals(listOf("19:45","19:45"),plan.days.map { it.time })
    }
    @Test fun avoidsClassesAndCannotMergeFragments() {
        val course = CourseEntity(courseName="数学",dayOfWeek=1,startTime="19:20",endTime="19:40")
        val plan = GoalPlanner.plan(goal,listOf(day(0,courses=listOf(course))),now)
        assertEquals(20,plan.days.single().minutes)
        assertEquals(70,plan.shortage)
        assertThrows(IllegalArgumentException::class.java) { plan.tasks(goal) }
    }
    @Test fun reserveFlexibleTimeAndIgnoreDone() {
        val tasks = listOf(meeting.copy(status=TaskStatus.DONE),meeting.copy(scheduledTime=null,durationMinutes=null))
        val plan = GoalPlanner.plan(goal,listOf(day(0,tasks)),now)
        assertEquals(30,plan.days.single().minutes)
        assertEquals("19:00",plan.days.single().time)
    }
    @Test fun neverSchedulesInPastOrOnDeadline() {
        val plan = GoalPlanner.plan(goal,listOf(day(-1),day(0),day(2)),date.atTime(21,0))
        assertEquals(90,plan.shortage)
        assertTrue(plan.days.isEmpty())
    }
    @Test fun respectsWeekendsAndMultiMonthTargets() {
        val spec = goal.copy(total=1000,due=date.plusDays(90),weekdaysOnly=true,minutesPerUnit=2)
        val plan = GoalPlanner.plan(spec,(0..89).map { day(it) },now)
        assertTrue(plan.days.all { LocalDate.parse(it.date).dayOfWeek.value <= 5 && it.minutes <= 60 })
        assertEquals(970,plan.days.sumOf { it.count })
        assertTrue(LocalDate.parse(plan.days.last().date) > date.plusDays(31))
    }
    @Test fun noZeroDurationOrOvercompletedGoals() {
        listOf(goal.copy(done=120),goal.copy(minutesPerUnit=0)).forEach {
            assertThrows(IllegalArgumentException::class.java) { GoalPlanner.plan(it, emptyList(),now) }
        }
    }
    @Test fun localHistoryBoundedAndSessionScoped() {
        val history = localHistory(listOf(ChatMessageEntity(role="assistant",content="答复"),
            ChatMessageEntity(role="tool",content="secret"),
            ChatMessageEntity(role="user",content="问题".repeat(500)),
            ChatMessageEntity(role="assistant",cardType=ChatCardType.SESSION_HANDOFF),
            ChatMessageEntity(role="user",content="old")))
        assertTrue(history.indexOf("问题") in 0 until history.indexOf("答复"))
        assertFalse(history.contains("secret") || history.contains("old"))
        assertTrue(history.length < 200)
    }
}
