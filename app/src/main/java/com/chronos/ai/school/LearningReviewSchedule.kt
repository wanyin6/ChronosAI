package com.chronos.ai.school

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.exp
import kotlin.math.expm1
import kotlin.math.pow
import kotlin.math.round

/** Retention targets are Chronos policy, independent of the FSRS model parameters. */
enum class ReviewProfile(val label: String, val retention: Double) {
    GENERAL("通用", 0.90), MEMORY("记忆", 0.94), PRACTICE("实操", 0.88), EXAM("备考", 0.95);

    companion object {
        fun select(goal: LearningGoal, unit: LearningUnit): ReviewProfile {
            val subject = goal.title + " " + goal.outcome
            val topic = unit.title + " " + unit.metric
            return when {
                Regex("备考|考试|四级|六级|四[、/和与]?六级|考研|高考|雅思|托福|cet[- ]?[46]|ielts|toefl", RegexOption.IGNORE_CASE).containsMatchIn(subject) -> EXAM
                Regex("记忆|词汇|单词|背诵|生词|术语|默写").containsMatchIn(topic) -> MEMORY
                Regex("实操|实践|编程|代码|实验|项目|实战|演奏").containsMatchIn(topic + subject) -> PRACTICE
                else -> GENERAL
            }
        }
    }
}

enum class RecallRating(val value: Int) { AGAIN(1), HARD(2), GOOD(3), EASY(4) }

data class RecallState(val stability: Double, val difficulty: Double)

/**
 * FSRS-6 memory equations, adapted from Open Spaced Repetition py-fsrs (MIT,
 * assets/licenses/py-fsrs.txt). Calendar days, no fuzz. The learner is tested
 * per unit. Subtasks alone do not increase the estimated stability.
 */
object LearningReviewSchedule {
    private val w = doubleArrayOf(
        0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666,
        0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542
    )
    private val decay = -w[20]
    private val factor = 0.9.pow(1.0 / decay) - 1.0
    private fun initialDifficulty(rating: Int) = w[4] - exp(w[5] * (rating - 1)) + 1

    fun retrievability(stability: Double, elapsedDays: Long): Double {
        require(stability.isFinite() && stability > 0)
        return (1 + factor * elapsedDays.coerceAtLeast(0) / stability).pow(decay)
    }

    fun interval(stability: Double, retention: Double): Int {
        require(retention > 0 && retention < 1 && stability.isFinite() && stability > 0)
        return round(stability / factor * (retention.pow(1.0 / decay) - 1)).toInt().coerceIn(1, 36500)
    }

    fun update(previous: RecallState?, days: Long, rating: RecallRating): RecallState {
        val r = rating.value
        if (previous == null) return RecallState(w[r - 1], initialDifficulty(r).coerceIn(1.0, 10.0))
        val (s, d) = previous
        require(d in 1.0..10.0)
        val recall = retrievability(s, days)
        val nextD = d - w[6] * (r - 3) * (10 - d) / 9
        val difficulty = w[7] * initialDifficulty(4) + (1 - w[7]) * nextD
        val stability = when {
            days <= 0 -> {
                val multiplier = exp(w[17] * (r - 3 + w[18])) * s.pow(-w[19])
                s * if (r == 1) multiplier else maxOf(1.0, multiplier)
            }
            r == 1 -> minOf(
                w[11] * d.pow(-w[12]) * ((s + 1).pow(w[13]) - 1) * exp(w[14] * (1 - recall)),
                s / exp(w[17] * w[18])
            )
            else -> {
                val modifier = when (r) { 2 -> w[15]; 4 -> w[16]; else -> 1.0 }
                s * (1 + exp(w[8]) * (11 - d) * s.pow(-w[9]) * expm1(w[10] * (1 - recall)) * modifier)
            }
        }
        return RecallState(stability.coerceIn(0.001, 1.0e9), difficulty.coerceIn(1.0, 10.0))
    }

    private fun prior(unit: LearningUnit): RecallState? {
        if (unit.stabilityDays != null && unit.difficulty != null) return RecallState(unit.stabilityDays, unit.difficulty)
        if (unit.intervalDays > 0 && unit.lastStudiedDate != null) return RecallState(unit.intervalDays.toDouble(), 5.0)
        return null
    }

    private fun elapsed(unit: LearningUnit, day: LocalDate): Long {
        val last = (unit.lastReviewDate ?: unit.lastStudiedDate)?.let(LocalDate::parse) ?: day
        return ChronoUnit.DAYS.between(last, day).coerceAtLeast(0)
    }

    /** Live probability is recomputed on the local calendar, never frozen at the last test. */
    fun forgetting(unit: LearningUnit, today: LocalDate): Double? =
        prior(unit)?.let { 1.0 - retrievability(it.stability, elapsed(unit, today)) }

    fun record(unit: LearningUnit, goal: LearningGoal, today: LocalDate, rating: RecallRating, at: Long): LearningUnit {
        val profile = ReviewProfile.select(goal, unit)
        val days = elapsed(unit, today)
        val next = update(prior(unit), days, rating)
        val dueIn = interval(next.stability, profile.retention)
        val deadline = goal.targetDate?.let(LocalDate::parse)?.let { ChronoUnit.DAYS.between(today, it) }
        // A failed retrieval goes straight to a repair lesson, not a second pending review.
        val scheduled = when {
            rating == RecallRating.AGAIN -> 0
            unit.status == "NEEDS_REVIEW" || (unit.lapses > 0 && unit.consecutivePasses == 0) -> 1
            profile == ReviewProfile.EXAM && deadline != null && deadline > 0 -> minOf(dueIn, (deadline - 1).coerceAtLeast(1).toInt())
            else -> dueIn
        }
        return unit.copy(
            stabilityDays = next.stability, difficulty = next.difficulty, reviewCount = unit.reviewCount + 1,
            lapses = unit.lapses + if (rating == RecallRating.AGAIN) 1 else 0,
            lastReviewDate = today.toString(), lastReviewAt = at, forgettingAtReview = forgetting(unit, today),
            reviewProfile = profile.name, intervalDays = scheduled,
            nextReviewDate = if (scheduled > 0) today.plusDays(scheduled.toLong()).toString() else null
        )
    }
}
