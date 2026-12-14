package com.chronos.ai.data.repository

import com.chronos.ai.data.local.entity.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

data class GoalSpec(
    val title: String, val unit: String, val total: Int, val done: Int,
    val due: LocalDate, val start: LocalTime, val end: LocalTime,
    val minutesPerUnit: Int, val dailyLimit: Int, val weekdaysOnly: Boolean,
    val priority: TaskPriority
)

data class Allocation(val date: String, val time: String, val count: Int, val minutes: Int)
data class GoalPlan(val days: List<Allocation>, val shortage: Int) {
    fun tasks(goal: GoalSpec): List<TaskEntity> {
        require(shortage == 0 && days.sumOf { it.count } == goal.total - goal.done)
        var progress = goal.done
        return days.map { day ->
            val begin = progress + 1
            progress += day.count
            TaskEntity(
                title = "${goal.title} · ${day.count}${goal.unit}",
                description = "第 $begin–$progress${goal.unit} · 预计 ${day.minutes} 分钟 · ${goal.due} 前完成 ${goal.total}${goal.unit}",
                scheduledDate = day.date, scheduledTime = day.time, durationMinutes = day.minutes,
                taskType = TaskType.PROJECT, projectGroup = goal.title, priority = goal.priority, priorityLocked = true
            )
        }
    }
}

object GoalPlanner {
    private fun LocalTime.minuteOfDay() = hour * 60 + minute
    private data class Slot(val date: String, val start: Int, val capacity: Int)

    fun plan(goal: GoalSpec, schedule: List<DailyScheduleSnapshot>, now: LocalDateTime): GoalPlan {
        require(goal.total in 1..100000 && goal.done in 0 until goal.total) { "请检查总量和已完成量" }
        require(goal.minutesPerUnit in 1..720 && goal.dailyLimit in 1..720 && goal.start < goal.end) { "请检查每天的时段和分钟数" }
        val slots = schedule.mapNotNull { day ->
            val date = LocalDate.parse(day.date)
            if (date < now.toLocalDate() || date >= goal.due || (goal.weekdaysOnly && day.dayOfWeek > 5)) return@mapNotNull null
            val start = maxOf(goal.start.minuteOfDay(), if (date == now.toLocalDate()) now.toLocalTime().minuteOfDay() + 1 else 0)
            val end = goal.end.minuteOfDay()
            if (start >= end) return@mapNotNull null
            val free = BooleanArray(end - start) { true }
            fun block(from: Int, until: Int) {
                for (m in maxOf(start, from) until minOf(end, until)) free[m-start] = false
            }
            for (course in day.courses) block(LocalTime.parse(course.startTime).minuteOfDay(), LocalTime.parse(course.endTime).minuteOfDay())
            var flexible = 0
            for (task in day.tasks.filter { it.status == TaskStatus.TODO }) {
                val duration = task.durationMinutes?.coerceIn(1,1440) ?: 30
                val fixed = task.scheduledTime?.let { runCatching { LocalTime.parse(it).minuteOfDay() }.getOrNull() }
                if (fixed == null) flexible += duration else block(fixed, fixed + duration)
            }
            var run = 0
            var longest = 0
            var first = 0
            free.forEachIndexed { i, available ->
                run = if (available) run + 1 else 0
                if (run > longest) { longest = run; first = start + i + 1 - run }
            }
            val capacity = minOf(longest, free.count { it } - flexible, goal.dailyLimit) / goal.minutesPerUnit
            if (capacity > 0) Slot(day.date, first, capacity) else null
        }
        // Allocate proportionally to available time. Round cumulative totals to avoid losing units.
        val capacity = slots.sumOf { it.capacity }
        val need = goal.total - goal.done
        val target = minOf(need, capacity)
        var used = 0
        var cumulative = 0
        val days = slots.mapNotNull { slot ->
            cumulative += slot.capacity
            val next = ((cumulative.toLong() * target + capacity / 2) / capacity).toInt()
            val count = next - used
            used = next
            if (count == 0) null else Allocation(slot.date, LocalTime.ofSecondOfDay(slot.start * 60L).toString(), count, count * goal.minutesPerUnit)
        }
        return GoalPlan(days, need - target)
    }
}
