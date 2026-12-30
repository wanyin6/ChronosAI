package com.chronos.ai.school

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** Room projection for a local seven-day recap. Never fetches answer bodies or lesson content. */
data class LearningCheckRow(
    val unitId: String, val title: String, val createdAt: Long, val score: Int,
    val passed: Boolean, val feedback: String, val evidenceJson: String
)

data class RecentCheck(
    val day: LocalDate, val title: String, val score: Int, val passed: Boolean,
    val feedback: String, val recall: Int?, val transfer: Int?, val exercise: String?
)

data class LearningRecap(
    val checks: List<RecentCheck>, val studyDays: Int, val passes: Int,
    val repairedUnits: Int, val needsPractice: List<String>
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** A later pass clears the outstanding gap. Older attempts still count in the history. */
        fun summarize(rows: List<LearningCheckRow>, zone: ZoneId): LearningRecap? {
            if (rows.isEmpty()) return null
            val byUnit = rows.groupBy { it.unitId }
            val repaired = byUnit.values.count { it.first().passed && it.any { attempt -> !attempt.passed } }
            val open = byUnit.values.filterNot { it.first().passed }.map { it.first().title }
            val checks = rows.map { row ->
                val grade = runCatching {
                    val obj = json.parseToJsonElement(row.evidenceJson).jsonObject
                    if ("recallScore" !in obj || "transferScore" !in obj) null
                    else json.decodeFromJsonElement(LearningGrade.serializer(), obj)
                }.getOrNull()?.takeIf { it.recallScore in 0..100 && it.transferScore in 0..100 }
                RecentCheck(Instant.ofEpochMilli(row.createdAt).atZone(zone).toLocalDate(), row.title,
                    row.score, row.passed, row.feedback, grade?.recallScore, grade?.transferScore,
                    grade?.takeUnless { row.passed }?.let { LearningRemediation.activity("NEW", it).title })
            }
            return LearningRecap(checks, checks.map { it.day }.distinct().size, checks.count { it.passed }, repaired, open)
        }
    }
}
