package com.chronos.ai.school

/** Machine-readable categories; model prose cannot alter the passing policy. */
enum class LearningMistake(val label: String, val exercise: String, val instruction: String) {
    CONCEPT_GAP("概念没弄清", "正反例辨析", "换一个类比重讲关键概念，给一个正例和一个易混反例，要求说明判断依据。"),
    PROCEDURE_ERROR("步骤有误", "步骤纠错", "把过程拆成检查点，演示如何定位第一处错误，再给乱序或缺一步的变式题。"),
    FACT_ERROR("事实或公式记错", "对照回忆", "核对来源，区分易混事实或公式及适用条件。缺少证据时明确指出，再换例子闭卷回忆。"),
    TRANSFER_GAP("还不会迁移", "换场景应用", "列出新旧场景的共同规律与关键差异，在不同场景独立选方法，不能只替换数字。"),
    QUESTION_MISREAD("题意理解偏差", "条件辨识", "先区分已知条件、限制和所求，用含干扰信息的新题检验读题。"),
    CARELESS_ERROR("疏漏或计算错误", "短复测", "省去重复讲解，示范一个自检动作，用一题短复测检验单位、符号或计算。"),
    EXPRESSION_GAP("解释不完整", "用自己的话教一遍", "示范如何用结论、理由、例子完整表达，再要求用自己的话教给初学者。")
}

data class TeachingActivity(val title: String, val instruction: String, val reviewFirst: Boolean = false)

data class GradingDecision(val evidence: LearningGrade, val passed: Boolean, val rating: RecallRating)

object LearningRemediation {
    fun parseAssessment(raw: String, json: kotlinx.serialization.json.Json): LearningGrade {
        val problem = "考官没有返回完整的分项评分，本次未计入成绩。请保留草稿重试。"
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        require(start >= 0 && end > start) { problem }
        val obj = runCatching { json.parseToJsonElement(raw.substring(start, end + 1)) }.getOrNull() as? kotlinx.serialization.json.JsonObject
        require(obj != null && obj.keys.containsAll(setOf("recallScore", "transferScore", "confidence", "feedback"))) { problem }
        return runCatching { json.decodeFromJsonElement(LearningGrade.serializer(), obj) }.getOrElse { throw IllegalArgumentException(problem) }
    }

    fun decide(input: LearningGrade, selfConfidence: Int): GradingDecision {
        require(listOf(input.recallScore, input.transferScore, input.score, input.confidence, selfConfidence).all { it in 0..100 }) {
            "评分不完整或超出范围，已保留答案，请重试"
        }
        require(input.feedback.isNotBlank()) { "缺少评分反馈，已保留答案" }
        val mistakes = LearningMistake.entries.filter { it.name in input.mistakeTypes }.take(3)
        // Require both skills. A single inflated total, unsupported by subscores, cannot pass.
        val score = (input.recallScore + input.transferScore) / 2
        val passed = score >= 75 && minOf(input.recallScore, input.transferScore) >= 70 && input.confidence >= 65 &&
            mistakes.none { it in setOf(LearningMistake.CONCEPT_GAP, LearningMistake.PROCEDURE_ERROR, LearningMistake.TRANSFER_GAP, LearningMistake.FACT_ERROR) }
        val rating = when {
            !passed -> RecallRating.AGAIN
            score < 82 || input.confidence < 75 || mistakes.isNotEmpty() || selfConfidence < 40 -> RecallRating.HARD
            minOf(input.recallScore, input.transferScore, input.confidence) >= 90 && selfConfidence >= 75 -> RecallRating.EASY
            else -> RecallRating.GOOD
        }
        val grade = input.copy(
            score = score, feedback = input.feedback.take(4000), missingSkills = input.missingSkills.take(4).map { it.take(160) },
            mistakeTypes = mistakes.map { it.name }, recommendedPractice = input.recommendedPractice.take(600),
            learnerConfidence = selfConfidence, rating = rating.name
        )
        return GradingDecision(grade, passed, rating)
    }

    fun activity(kind: String, failed: LearningGrade?): TeachingActivity {
        if (failed == null) return if (kind == "REVIEW") TeachingActivity(
            "闭卷复习", "先出不依赖上次原题的回忆与应用题。讲解作为答题后的复习材料，使用另一组例子。", true
        ) else TeachingActivity("新课", "一次只讲一个核心难点，示范后立即检验。")
        val error = LearningMistake.entries.firstOrNull { it.name in failed.mistakeTypes }
        if (error != null) return TeachingActivity(error.exercise, error.instruction)
        return when {
            failed.confidence < 65 -> TeachingActivity("补充证据", "上次证据不足，不能断言学生答错。换一道条件更清楚、评分标准明确的短题复核。")
            failed.transferScore < failed.recallScore -> TeachingActivity("换场景应用", LearningMistake.TRANSFER_GAP.instruction)
            else -> TeachingActivity("补强回忆", "换一种解释，设计一个不提示答案的回忆任务，再用新情境检验。")
        }
    }
}
