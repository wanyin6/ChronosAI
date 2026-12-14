package com.chronos.ai.ui.today

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.chronos.ai.di.AppContainer
import com.chronos.ai.data.repository.Exercise
import kotlinx.serialization.json.Json
import kotlinx.serialization.decodeFromString

@Composable
internal fun Options(choices: List<String>, selected: String, choose: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        choices.forEach { item -> FilterChip(selected == item, { choose(item) }, { Text(item) }) }
    }
}

internal suspend fun suggestExercises(container: AppContainer, text: String): List<Exercise> {
    if ("汇报" in text || "演讲" in text || "答辩" in text) return listOf(
        Exercise("整理论据","条",15,"写下一个需要回答的问题，为它找一条可核查的数据，并标明出处。"),
        Exercise("制作讲稿","页",25,"围绕一个结论写一页讲稿，补上图表或案例。完成初稿后逐页精简。"),
        Exercise("演练","轮",20,"计时试讲并录音，找一处不清晰的表达，改写并重讲。"))
    if ("面试" in text) return listOf(
        Exercise("匹配岗位","项",15,"对照岗位要求，选一条经历并写下可验证的成果。"),
        Exercise("回答演练","题",12,"按背景、任务、行动、结果组织答案，限时口述并回听。"),
        Exercise("模拟面试","轮",25,"练自我介绍和三道追问，录音并修正一个薄弱点。"))
    val config = container.appPreferences.getConfig()
    val manager = container.localModelManager
    val model = config.selectedLocalModelId
    require(manager.isModelDownloaded(model)) { "这个目标需要本地助手拆解。请先在设置下载模型，或切换到已有明确总量。" }
    val output = container.localLlmEngine.generate(manager.getModelFile(model),
        """你为目标设计准备、推进、验收三阶段各一项可重复的具体练习，每项有可检查成果。
只输出恰好三项的 JSON 数组。每项示例 {"name":"整理案例","unit":"个","cost":15,"method":"按背景行动结果写一个案例"}。
cost是单个单位需要的分钟整数，范围5到60。不要估计用户已完成的量。""",
        text.take(300) + "\n/no_think", 500).getOrNull().orEmpty().substringAfterLast("</think>")
    val suggestions = runCatching {
        Json.decodeFromString<List<Exercise>>(output.substring(output.indexOf('['),output.lastIndexOf(']')+1))
    }.getOrNull()
    require(suggestions != null && suggestions.size == 3 && suggestions.all {
        it.name.length in 1..24 && it.unit.length in 1..6 && it.cost in 5..60 && it.method.length in 3..200
    }) { "没有得到完整的三阶段练习。请补充具体想完成的成果，再试一次。" }
    return suggestions
}
