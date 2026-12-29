package com.chronos.ai.school

/**
 * Explainable adaptive spacing policy.
 *
 * The old implementation advanced through a fixed ladder regardless of how
 * the learner answered. This keeps the same compatible interval field while
 * using the evidence already collected by the examiner. A weak or uncertain
 * answer comes back sooner, a strong answer with repeated passes earns a
 * longer interval, and an identified misconception always gets a short
 * remedial review.
 */
object LearningReviewSchedule {
    val intervalsDays: List<Int> = listOf(1, 3, 7, 14, 30, 90)

    /** Return the next supported interval after [previousDays]. */
    fun nextInterval(previousDays: Int): Int =
        intervalsDays.firstOrNull { it > previousDays.coerceAtLeast(0) } ?: intervalsDays.last()

    fun nextInterval(
        previousDays: Int,
        score: Int,
        confidence: Int,
        consecutivePasses: Int,
        mistakeCount: Int = 0
    ): Int {
        val safeScore = score.coerceIn(0, 100)
        val safeConfidence = confidence.coerceIn(0, 100)
        val prior = previousDays.coerceAtLeast(0)
        if (mistakeCount >= 2 || safeScore < 60 || safeConfidence < 45) return 1
        if (safeScore < 75 || safeConfidence < 65) {
            return when { prior >= 7 -> 3; prior >= 3 -> 2; else -> 1 }
        }
        val base = nextInterval(prior)
        val bonus = if (safeScore >= 90 && safeConfidence >= 85 && consecutivePasses >= 2) 1 else 0
        return intervalsDays.firstOrNull { it >= base + bonus } ?: intervalsDays.last()
    }
}
