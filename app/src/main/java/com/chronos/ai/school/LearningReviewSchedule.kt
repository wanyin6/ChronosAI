package com.chronos.ai.school

/**
 * Fixed, explainable spacing policy for successful learning checks.
 *
 * The first review is scheduled for tomorrow. Later reviews move through a
 * small set of human-readable intervals so the plan remains understandable
 * and can be shown in the UI without pretending to know more than the saved
 * assessment evidence supports.
 */
object LearningReviewSchedule {
    val intervalsDays: List<Int> = listOf(1, 3, 7, 14, 30, 90)

    /** Return the next supported interval after [previousDays]. */
    fun nextInterval(previousDays: Int): Int =
        intervalsDays.firstOrNull { it > previousDays.coerceAtLeast(0) } ?: intervalsDays.last()
}
