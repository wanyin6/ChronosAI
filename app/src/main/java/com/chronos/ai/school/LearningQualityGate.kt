package com.chronos.ai.school

/**
 * Deterministic checks for generated lessons. The model can propose content,
 * but it cannot decide that an unsafe or leading question is good enough to
 * save. These checks deliberately stay small and explainable so they work
 * with every provider and can be tested without a network call.
 */
object LearningQualityGate {
    fun validateLesson(lesson: LearningLesson, hasSourceContext: Boolean, previous: LearningGrade? = null): Result<Unit> = runCatching {
        require(lesson.title.isNotBlank()) { "课程缺少标题" }
        require(lesson.coreIdea.isNotBlank()) { "课程缺少核心讲解" }
        require(lesson.rubric.isNotBlank() && lesson.expectedAnswer.isNotBlank()) { "课程缺少评分标准或参考答案" }
        require(lesson.title.length <= 200 && lesson.coreIdea.length <= 4000 && lesson.rubric.length <= 3000 &&
            lesson.expectedAnswer.length <= 4000 && lesson.steps.all { it.isNotBlank() && it.length <= 1200 } &&
            lesson.conceptMap.all { it.isNotBlank() && it.length <= 240 }) { "课程内容过长或含空白步骤" }
        require(lesson.steps.size in 2..8) { "课程步骤数量不合理" }
        require(lesson.conceptMap.size in 2..6) { "概念图节点数量不合理" }
        require(lesson.recallQuestion.isNotBlank() && lesson.transferQuestion.isNotBlank()) { "课程必须同时包含回忆题和迁移题" }
        require(lesson.recallQuestion.length <= 1_200 && lesson.transferQuestion.length <= 1_200) { "题目过长，无法形成小课" }
        require(!containsAnswer(lesson.recallQuestion, lesson.expectedAnswer)) { "回忆题直接泄露了答案" }
        require(!containsAnswer(lesson.transferQuestion, lesson.expectedAnswer)) { "迁移题直接泄露了答案" }
        require(questionShape(lesson.transferQuestion) != questionShape(lesson.recallQuestion)) { "迁移题必须换一个情境" }
        val prior = listOfNotNull(previous?.previousRecall, previous?.previousTransfer).filter { it.isNotBlank() }.map(::questionShape)
        require(questionShape(lesson.recallQuestion) !in prior && questionShape(lesson.transferQuestion) !in prior) { "本次检验与上次题目重复" }
        if (hasSourceContext) require(lesson.sources.isNotEmpty() || lesson.sourceLimit.isNotBlank()) {
            "课件需要给出所用来源或说明资料不足"
        }
    }

    private fun questionShape(text: String) = text.lowercase()
        .replace(Regex("""[0-9]+(?:[.,][0-9]+)?"""), "#").replace(Regex("""[\s\p{P}]+"""), "")

    private fun containsAnswer(question: String, answer: String): Boolean {
        val q = question.trim().lowercase()
        val a = answer.trim().lowercase()
        if (a.length < 6) return q.contains("答案是" + a) || q.contains("答案：" + a)
        return q.contains(a) || a.length >= 24 && q.contains(a.take(24))
    }
}
