package com.chronos.ai.school

import com.chronos.ai.data.repository.DailyScheduleSnapshot
import java.time.LocalDate
import java.util.UUID
import kotlin.math.roundToInt

/** Rebalance only confirmed studies. The caller explicitly activates any candidate in memory. */
data class CrossGoalScheduleResult(
    val items: List<LearningDayItem>,
    val movedCount: Int,
    val atRiskGoalIds: Set<String>,
    val explanation: String
)

object CrossGoalLearningScheduler {
    internal data class Projection(
        val joint: List<LearningDayItem>,
        val draft: List<LearningDayItem>,
        val required: Int,
        val feasible: Boolean,
        val explanation: String
    )

    /** Rebuild an unstarted goal from today. Simulating it must never move a confirmed lesson. */
    internal fun project(
        candidate: LearningGoal, candidateUnits: List<LearningUnit>, goals: List<LearningGoal>,
        units: List<LearningUnit>, items: List<LearningDayItem>, calendar: List<DailyScheduleSnapshot>, today: LocalDate
    ): Projection {
        val confirmed = goals.filter { it.id != candidate.id && it.status == "ACTIVE" }
        val ids = confirmed.map { it.id }.toSet()
        val others = items.filter { it.goalId != candidate.id }
        val completion = recentCompletion(others, ids, today)
        val fixed = others.filter { it.goalId in ids }.mapNotNull { row ->
            fixedDate(row, today.toString())?.let { it to row.durationMinutes }
        }.groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }
        val due = candidate.targetDate ?: today.plusDays(60).toString()
        val availableDays = calendar.filter { it.date <= due }
        val required = candidateUnits.sumOf { it.estimateMinutes }
        if (availableDays.isEmpty()) return Projection(items, emptyList(), required, false, "目标日期已过，请重新选择期限。")
        val plan = AdaptiveLearningPlanner.plan(candidate.id, candidateUnits, availableDays, completion, today, fixed, candidate.priority)
        if (plan.risk == "AT_RISK" || plan.items.isEmpty()) {
            return Projection(items, emptyList(), required, false,
                "预计需要 $required 分钟，扣除课表、待办和保留项目后，期限内只剩 ${plan.availableMinutes} 分钟。请延长期限或缩小范围。")
        }
        val jointGoals = confirmed + candidate.copy(status = "ACTIVE")
        val combined = rebalance(jointGoals, units.filter { it.goalId in ids } + candidateUnits,
            others + plan.items, calendar, today, completion)
        if (combined.atRiskGoalIds.isNotEmpty()) {
            val names = jointGoals.filter { it.id in combined.atRiskGoalIds }.joinToString("、") { it.title }
            return Projection(items, emptyList(), required, false, "同时安排后，以下目标可能超期：$names。其他目标未变动，请延长期限或缩小范围。")
        }
        val candidateRows = combined.items.filter { it.goalId == candidate.id }
        val proposed = combined.items.associateBy { it.id }
        val affected = others.filter { old ->
            val next = proposed[old.id]
            old.goalId in ids && next != null && (next.dateIso != old.dateIso || next.durationMinutes != old.durationMinutes)
        }
        val impact = if (affected.isEmpty()) "无需移动已确认课程。" else {
            val changedIds = affected.map { it.goalId }.toSet()
            val names = confirmed.filter { it.id in changedIds }.joinToString("、") { it.title }
            "确认后将调整「$names」的 ${affected.size} 项未开始任务，已开始的内容和复习会保留。"
        }
        return Projection(combined.items, candidateRows, required, true, impact)
    }

    private fun movable(item: LearningDayItem, today: String) = item.kind != "REVIEW" &&
        (item.status == "NEEDS_REPLAN" || item.status == "PLANNED" && item.dateIso >= today)

    fun fixedDate(item: LearningDayItem, today: String): String? = when {
        movable(item, today) || item.status in setOf("CANCELLED", "SKIPPED") -> null
        item.dateIso >= today -> item.dateIso
        item.status in setOf("IN_PROGRESS", "PARTIAL") || (item.kind == "REVIEW" && item.status == "PLANNED") -> today
        // Don't turn an unchecked task into a failure or a reservation without asking.
        else -> null
    }

    fun recentCompletion(items: List<LearningDayItem>, activeIds: Set<String>, today: LocalDate): Double? {
        val since = today.minusDays(14).toString()
        val end = today.toString()
        val known = items.filter { it.goalId in activeIds && it.dateIso >= since && it.dateIso < end &&
            it.kind != "REVIEW" && (it.status in setOf("COMPLETED", "PARTIAL", "SKIPPED") || it.reviewedAt != null) }
        if (known.isEmpty()) return null
        return known.map { row -> when {
            row.status == "COMPLETED" -> 1.0
            row.targetCount > 0 && row.completedCount != null -> row.completedCount.toDouble() / row.targetCount
            row.status == "PARTIAL" -> 0.35
            else -> 0.0
        } }.average().coerceIn(0.0, 1.0)
    }

    /** Two passes preserve the original pace when possible. If a deadline is tight,
     * retry from the first available day and split long, untouched pieces as needed.
     * No partial schedule ever replaces a valid set of rows. */
    fun rebalance(
        goals: List<LearningGoal>, units: List<LearningUnit>, items: List<LearningDayItem>,
        calendar: List<DailyScheduleSnapshot>, today: LocalDate, completionRate: Double? = null
    ): CrossGoalScheduleResult {
        val now = today.toString()
        val active = goals.filter { it.status == "ACTIVE" }.associateBy { it.id }
        val unitById = units.associateBy { it.id }
        val activeItems = items.filter { it.goalId in active }
        val movable = activeItems.filter { movable(it, now) }
        val fixed = activeItems.mapNotNull { item -> fixedDate(item, now)?.let { it to item } }
            .groupBy({ it.first }, { it.second })
        val due = active.mapValues { it.value.targetDate ?: today.plusDays(60).toString() }
        val capacity = calendar.distinctBy { it.date }.filter { it.date >= now }.sortedBy { it.date }
            .associate { it.date to AdaptiveLearningPlanner.capacity(it, completionRate).effortMinutes }
        val free = capacity.mapValues { (day, minutes) -> minutes - fixed[day].orEmpty().sumOf { it.durationMinutes } }
        val fixedRisk = free.filterValues { it < 0 }.keys.flatMap { day ->
            fixed[day].orEmpty().filter { it.status != "COMPLETED" }.map { it.goalId }
        }.toSet()
        val pending = activeItems.count { it.status == "PLANNED" && it.dateIso < now && it.kind != "REVIEW" }
        val pendingHint = if (pending == 0) "" else " 有 $pending 项逾期尚未核实，请补记实际完成量。"
        val prefix = "今天可用 ${capacity[now] ?: 0} 分钟，复习和已保留项目占 ${fixed[now].orEmpty().sumOf { it.durationMinutes }} 分钟。"
        if (movable.isEmpty() && fixedRisk.isEmpty()) {
            return CrossGoalScheduleResult(items, 0, emptySet(), prefix + "没有需要移动的新课。" + pendingHint)
        }
        val order = compareBy<LearningDayItem> { due.getValue(it.goalId) }
            .thenByDescending { active.getValue(it.goalId).priority }
            .thenBy { it.goalId }.thenBy { unitById[it.unitId]?.sequence ?: Int.MAX_VALUE }
            .thenBy { it.dateIso }.thenBy { it.createdAt }.thenBy { it.id }
        val sorted = movable.sortedWith(order)
        val days = free.keys.toList()
        val dayIndex = days.withIndex().associate { it.value to it.index }
        val placed = mutableMapOf<String, List<LearningDayItem>>()
        val failed = mutableSetOf<String>()
        for (preservePace in listOf(true, false)) {
            val slots = free.values.map { it.coerceAtLeast(0) }.toIntArray()
            val earliest = mutableMapOf<String, Int>()
            placed.clear()
            failed.clear()
            for (item in sorted) {
                val id = item.goalId
                val goal = active.getValue(id)
                val pieces = mutableListOf<LearningDayItem>()
                val unit = unitById.getValue(item.unitId)
                var remaining = item.durationMinutes
                var allocated = 0
                val preferred = if (preservePace && item.status != "NEEDS_REPLAN") dayIndex[item.dateIso] ?: 0 else 0
                var index = maxOf(earliest[id] ?: 0, preferred)
                val allowSplit = !preservePace && item.status == "PLANNED" && item.completedCount == null && item.reviewedAt == null
                while (remaining > 0 && index < days.size && days[index] <= due.getValue(id)) {
                    val room = slots[index]
                    val piece = when {
                        room >= remaining -> remaining
                        !allowSplit || room < 5 || remaining < 10 -> 0
                        else -> minOf(room, remaining - 5)
                    }
                    if (piece == 0) { index++; continue }
                    remaining -= piece
                    val cumulative = (item.targetCount * (1.0 - remaining.toDouble() / item.durationMinutes)).roundToInt()
                    val count = cumulative - allocated
                    allocated = cumulative
                    val split = piece != item.durationMinutes
                    val target = if (split) AdaptiveLearningPlanner.target(unit, count, piece) else item.quantifiableTarget
                    val day = days[index]
                    val reason = "优先级 ${goal.priority}/4 · ${goal.targetDate?.let { "截止 $it" } ?: "滚动计划"} · 当天可用 ${capacity[day]} 分钟，已预留 ${capacity.getValue(day) - free.getValue(day)} 分钟。"
                    pieces += item.copy(
                        id = if (pieces.isEmpty()) item.id else UUID.randomUUID().toString(), dateIso = day,
                        durationMinutes = piece, targetCount = count, quantifiableTarget = target,
                        startMinute = null, rationale = reason
                    )
                    slots[index] -= piece
                    earliest[id] = index
                    if (remaining > 0) index++
                }
                if (remaining > 0) failed += id else placed[item.id] = pieces
            }
            if (failed.isEmpty()) break
        }
        if (failed.isNotEmpty() || fixedRisk.isNotEmpty()) {
            val reason = if (fixedRisk.isNotEmpty()) "已保留的复习或进行中项目超出当天容量。" else "有课程无法在期限内排完。"
            return CrossGoalScheduleResult(items, 0, failed + fixedRisk,
                prefix + reason + "原日程已保留，请调整期限或缩小范围。" + pendingHint)
        }
        val result = items.flatMap { placed[it.id] ?: listOf(it) }
        val changed = movable.count { item -> placed.getValue(item.id).let { it.size > 1 || it.first().dateIso != item.dateIso } }
        return CrossGoalScheduleResult(result, changed, emptySet(),
            prefix + "按期限、优先级和单元顺序平衡 ${active.size} 个学习目标，保留已开始的进度。" + pendingHint)
    }
}
