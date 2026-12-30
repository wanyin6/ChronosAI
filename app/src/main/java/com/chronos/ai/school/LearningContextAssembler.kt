package com.chronos.ai.school

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A bounded, role-specific context without full documents or general chat history. */
data class LearningPromptContext(
    val goalId: String,
    val role: LearningAgentRole,
    val text: String,
    val sourceHits: List<LearningSourceHit>
)

enum class LearningAgentRole { PLANNER, TEACHER, EXAMINER, REVIEWER }

class LearningContextAssembler(private val workspace: LearningMaterialWorkspace) {
    suspend fun forQuestion(
        goal: LearningGoal,
        materials: List<LearningMaterial>,
        role: LearningAgentRole,
        question: String,
        maxChars: Int = 5_500
    ): LearningPromptContext = withContext(Dispatchers.IO) {
        val budget = maxChars.coerceIn(0, 5_500)
        val hits = materials.filter { it.state == "INDEXED" }.flatMap { material ->
            ensureActive()
            val text = runCatching { workspace.readExtracted(material.extractedPath) }.getOrDefault("")
            ensureActive()
            LearningRetrieval.search(material.id, material.title, text, question, limit = 3, maxChars = budget / 2)
                .map { hit -> hit.copy(sourceTier = material.sourceTier, evidenceState = material.evidenceState, publishedDate = material.publishedDate) }
        }
        val roleRules = when (role) {
            LearningAgentRole.PLANNER -> "只负责拆分目标和估算工作量，不授予学会状态。"
            LearningAgentRole.TEACHER -> "只讲当前小课，先给短讲解，再安排主动回忆和迁移练习。"
            LearningAgentRole.EXAMINER -> "只根据本轮题目和用户答案评分，不读取或改写计划。"
            LearningAgentRole.REVIEWER -> "只根据已保存的测验证据安排复习，指出证据不足。"
        }
        val header = buildString {
            append("目标：").append(goal.title).append('\n')
            append("预期结果：").append(goal.outcome).append('\n')
            append("当前角色：").append(roleRules).append('\n')
        }.take(budget / 3)
        val body = LearningRetrieval.excerpts(hits, budget - header.length)
        LearningPromptContext(goal.id, role, header + body.text, body.hits)
    }
}
