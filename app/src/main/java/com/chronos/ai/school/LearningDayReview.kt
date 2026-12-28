package com.chronos.ai.school

import java.time.LocalDate

/** Pure execution review. It never changes mastery or silently reschedules missed work. */
object LearningDayReview {
    fun overdue(items: List<LearningDayItem>, today: LocalDate): List<LearningDayItem> =
        items.filter { item ->
            item.dateIso < today.toString() && item.status in setOf(
                StudyItemStatus.PLANNED.name, StudyItemStatus.IN_PROGRESS.name,
                StudyItemStatus.PARTIAL.name, StudyItemStatus.NEEDS_REPLAN.name
            )
        }.sortedWith(compareBy({ it.dateIso }, { it.createdAt }))

    fun missing(item: LearningDayItem, today: LocalDate): String {
        if (item.dateIso >= today.toString()) return ""
        val done = item.completedCount ?: if (item.status == StudyItemStatus.COMPLETED.name) item.targetCount else 0
        return if (item.targetCount > 0) "上次安排 ${item.targetCount}，记录完成 $done，还差 ${(item.targetCount - done).coerceAtLeast(0)}"
        else "上次安排 ${item.durationMinutes} 分钟，未完成"
    }
}
