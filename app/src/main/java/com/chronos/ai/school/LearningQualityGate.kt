package com.chronos.ai.school

/**
 * Deterministic checks for generated lessons. The model can propose content,
 * but it cannot decide that an unsafe or leading question is good enough to
 * save. These checks deliberately stay small and explainable so they work
 * with every provider and can be tested without a network call.
 */
object LearningQualityGate {
    fun validateLesson(lesson: LearningLesson, hasSourceContext: Boolean): Result<Unit> = runCatching {
        require(lesson.title.isNotBlank()) { "课程缺少标题" }
        require(lesson.coreIdea.isNotBlank()) { "课程缺少核心讲解" }
        require(lesson.steps.size in 2..8) { "课程步骤数量不合理" }
        require(lesson.conceptMap.size in 2..6) { "概念图节点数量不合理" }
        require(lesson.recallQuestion.isNotBlank() && lesson.transferQuestion.isNotBlank()) { "课程必须同时包含回忆题和迁移题" }
        require(lesson.recallQuestion.length <= 1_200 && lesson.transferQuestion.length <= 1_200) { "题目过长，无法形成小课" }
        require(!containsAnswer(lesson.recallQuestion, lesson.expectedAnswer)) { "回忆题直接泄露了答案" }
        require(!containsAnswer(lesson.transferQuestion, lesson.expectedAnswer)) { "迁移题直接泄露了答案" }
        require(!lesson.transferQuestion.trim().equals(lesson.recallQuestion.trim(), ignoreCase = true)) { "迁移题必须换一个情境" }
        if (hasSourceContext) require(lesson.sources.isNotEmpty()) { "课程引用了资料却没有绑定来源" }
    }

    private fun containsAnswer(question: String, answer: String): Boolean {
        val q = question.trim().lowercase()
        val a = answer.trim().lowercase()
        if (a.length < 12) return false
        return q.contains(a) || a.length >= 24 && q.contains(a.take(24))
    }
}
