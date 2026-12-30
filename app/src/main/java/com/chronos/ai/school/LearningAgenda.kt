package com.chronos.ai.school

data class LearningLoad(val goalId: String, val unchecked: Int, val minutes: Int, val reviews: Int)

/** Explain the exact slice of work to the teacher without passing other course content. */
internal fun practiceScope(unit: LearningUnit, item: LearningDayItem, exercises: List<LearningDayItem>): String {
    if (item.kind == "REVIEW") return "这是到期复习，只检验掌握和迁移，勿重复布置整单元的量。"
    val index = exercises.indexOfFirst { it.id == item.id }
    if (index < 0) return "只覆盖本次的练习量。"
    val prefix = "本单元第 ${index + 1}/${exercises.size} 段，预计 ${item.durationMinutes} 分钟。"
    if (item.targetCount <= 0) return prefix + "围绕一个可操作的小步骤练习并检验。"
    val completed = item.completedCount ?: 0
    if (completed >= item.targetCount) return prefix + "用户已补记全部练习，直接检验，不重复布置。"
    val offset = exercises.take(index).sumOf { it.targetCount.toLong() }
    return prefix + "本段已完成 $completed，剩余 ${item.targetCount - completed} ${unit.metric}，" +
        "对应单元第 ${offset + completed + 1} 至 ${offset + item.targetCount} 项。给出具体练习内容，不重复之前的量。"
}

/** Match the DAO's stable order so two exercises for one unit cannot race for its draft. */
internal fun lessonBlocks(items: List<LearningDayItem>, units: List<LearningUnit>): Map<String, String> {
    val byUnit = units.associateBy { it.id }
    val seen = mutableSetOf<String>()
    return buildMap {
        items.asSequence().filter { it.status !in setOf("COMPLETED", "CANCELLED", "SKIPPED") }
            .sortedWith(compareBy<LearningDayItem> { it.dateIso }.thenBy { it.createdAt }.thenBy { it.id })
            .forEach { item ->
                when {
                    byUnit[item.unitId]?.status == "LOCKED" -> put(item.id, "通过前一单元后解锁")
                    item.kind != "REVIEW" && !seen.add(item.unitId) -> put(item.id, "先完成本单元前一项")
                }
            }
    }
}
