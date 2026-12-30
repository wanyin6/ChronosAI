package com.chronos.ai.school

import com.chronos.ai.data.local.entity.TaskStatus
import com.chronos.ai.data.repository.DailyScheduleSnapshot
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/** A day-level workload estimate. Study is never assigned a clock time. */
data class LearningDayCapacity(val date: LocalDate, val effortMinutes: Int, val reasons: List<String>)
data class LearningPlanResult(val items: List<LearningDayItem>, val requiredMinutes: Int, val availableMinutes: Int, val risk: String, val explanation: String)

object AdaptiveLearningPlanner {
    fun capacity(day: DailyScheduleSnapshot, completionRate: Double? = null): LearningDayCapacity {
        val courseMinutes = day.courses.sumOf { course ->
            runCatching { ChronoUnit.MINUTES.between(LocalTime.parse(course.startTime), LocalTime.parse(course.endTime)).toInt() }
                .getOrDefault(0).coerceAtLeast(0)
        }
        val tasks = day.tasks.filter { it.status == TaskStatus.TODO }
        val taskMinutes = tasks.sumOf { task ->
            val estimate = task.durationMinutes ?: when (task.priority.name) {
                "REDLINE" -> 60; "HIGH" -> 35; "LOW" -> 10; else -> 20
            }
            estimate.coerceIn(5, 720)
        }
        val courseLoad = (courseMinutes / 4).coerceIn(0, 60)
        val taskLoad = (taskMinutes / 2).coerceIn(0, 45)
        val observed = completionRate?.coerceIn(0.35, 1.15) ?: 1.0
        val effort = (90 - courseLoad - taskLoad).coerceIn(18, 90)
        val adjusted = if (courseMinutes + taskMinutes >= 12 * 60) 0 else (effort * observed).toInt().coerceIn(15, 90)
        val reasons = buildList {
            if (courseMinutes > 240) add("课程较多，减少新内容")
            if (taskMinutes > 60) add("已有待办较多，控制学习量")
            if (completionRate != null && completionRate < 0.7) add("近期完成量偏低，先缩小每日步长")
        }
        return LearningDayCapacity(LocalDate.parse(day.date), adjusted, reasons)
    }

    internal fun target(unit: LearningUnit, count: Int, minutes: Int): String = when {
        count > 0 -> "完成 $count " + unit.metric.ifBlank { "项练习" } + "，再做 1 道回忆题和 1 道迁移题"
        else -> "用约 $minutes 分钟练习「" + unit.title.take(80) + "」，做 1 道回忆题和 1 道迁移题"
    }

    fun plan(
        goalId: String,
        units: List<LearningUnit>,
        calendar: List<DailyScheduleSnapshot>,
        completionRate: Double? = null,
        today: LocalDate = LocalDate.now(),
        reserved: Map<String, Int> = emptyMap(),
        priority: Int = 2
    ): LearningPlanResult {
        require(units.isNotEmpty()) { "课程路线不能为空" }
        val capacities = calendar.map { day ->
            val cap = capacity(day, completionRate)
            val priorityReason = when {
                priority >= 3 -> "本目标优先级较高，确认后优先在多个目标间分配"
                priority <= 1 -> "本目标优先级较低，跨目标调度时为紧急目标让出容量"
                else -> "按目标期限和优先级共同分配日容量"
            }
            cap.copy(effortMinutes = (cap.effortMinutes - reserved.getOrDefault(day.date, 0)).coerceAtLeast(0), reasons = cap.reasons + priorityReason)
        }.filter { !it.date.isBefore(today) }.sortedBy { it.date }
        require(capacities.isNotEmpty()) { "截止日期范围内没有可安排的日期" }

        val totalCapacity = capacities.sumOf { it.effortMinutes }
        val totalWork = units.sumOf { it.estimateMinutes.coerceIn(5, 2_400) }
        // Scale the daily load to the horizon, keeping at least one short lesson per study day.
        val share = (totalWork.toDouble() / totalCapacity.coerceAtLeast(1)).coerceAtMost(1.0)
        val capacityLeft = capacities.associate { day ->
            val pace = kotlin.math.ceil(day.effortMinutes * share).toInt().coerceAtLeast(15)
            day.date to minOf(day.effortMinutes, pace)
        }.toMutableMap()
        val items = mutableListOf<LearningDayItem>()
        val planTime = System.currentTimeMillis()
        var overallRisk = "ON_TRACK"

        for (unit in units.sortedBy { it.sequence }) {
            var remaining = unit.estimateMinutes.coerceIn(5, 2_400)
            var remainingCount = unit.targetCount.coerceAtLeast(0)
            val unitWork = remaining
            for (capacity in capacities) {
                if (remaining <= 0) break
                val free = capacityLeft.getValue(capacity.date)
                if (free <= 0) continue
                val piece = minOf(free, remaining)
                val through = unitWork - remaining + piece
                val cumulative = (unit.targetCount.toDouble() * through / unitWork).roundToInt()
                val assignedCount = (cumulative - (unit.targetCount - remainingCount)).coerceIn(0, remainingCount)
                remainingCount -= assignedCount
                val target = target(unit, assignedCount, piece)
                items += LearningDayItem(
                    goalId = goalId, unitId = unit.id, dateIso = capacity.date.toString(), createdAt = planTime + items.size,
                    durationMinutes = piece, quantifiableTarget = target, targetCount = assignedCount,
                    kind = if (unit.status == UnitStatus.NEEDS_REVIEW.name) "REVIEW" else "NEW",
                    rationale = capacity.reasons.joinToString("；").ifBlank { "按照目标期限和本日已有安排分配" }
                )
                capacityLeft[capacity.date] = free - piece
                remaining -= piece
            }
            if (remaining > 0) overallRisk = "AT_RISK"
        }
        val risk = if (totalWork > totalCapacity || overallRisk == "AT_RISK") "AT_RISK" else "ON_TRACK"
        val explanation = if (risk == "AT_RISK") {
            "按当前课表、待办和近期完成节奏，剩余学习量超过可安排容量。系统没有压缩成不现实的日任务，建议尽早调整目标范围、期限或可投入节奏。"
        } else {
            "日任务按当前课表、待办密度和完成节奏分配，不固定具体完成时刻。该估算会随测验表现和实际完成情况更新，不能保证考试分数。"
        }
        return LearningPlanResult(items, totalWork, totalCapacity, risk, explanation)
    }
}
