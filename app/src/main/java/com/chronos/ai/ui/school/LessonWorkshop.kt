package com.chronos.ai.ui.school

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.chronos.ai.school.LearningLesson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.random.Random

internal data class LessonStep(val title: String, val text: String)

internal fun LearningLesson.pages() = buildList {
    add(LessonStep("核心概念", coreIdea))
    if (analogy.isNotBlank()) add(LessonStep("打个比方", analogy))
    steps.filter { it.isNotBlank() }.forEachIndexed { index, text -> add(LessonStep("第 ${index + 1} 步", text)) }
    if (workedExample.isNotBlank()) add(LessonStep("看一个例子", workedExample))
    if (commonMistake.isNotBlank()) add(LessonStep("容易踩的坑", commonMistake))
}

/** Changing the slide disposes the request scope. No answer, key, or examiner rubric is included. */
@Composable
internal fun LessonHelp(slide: LessonStep, explain: suspend (LessonStep, Boolean) -> String) = key(slide) {
    val scope = rememberCoroutineScope()
    var response by remember { mutableStateOf("") }
    var work by remember { mutableStateOf<Job?>(null) }
    fun request(example: Boolean) {
        if (work != null) return
        response = ""
        work = scope.launch {
            try {
                val answer = explain(slide, example)
                ensureActive()
                response = answer
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { response = "暂时没能生成补充讲解。可以重试，也可以继续学习。" }
            finally { work = null }
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (work == null) {
            OutlinedButton({ request(false) }) { Text("再讲简单点") }
            OutlinedButton({ request(true) }) { Text("换个例子") }
        } else {
            TextButton({ work?.cancel() }) { Text("老师在重新讲解 · 停止") }
        }
    }
    if (response.isNotEmpty()) {
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                Text("补充讲解 · 当前模型生成", style = MaterialTheme.typography.labelMedium)
                SelectionContainer { Text(response) }
                TextButton({ response = "" }) { Text("收起补充讲解") }
            }
        }
    }
}

/** A local, low-stakes retrieval exercise. It never changes the grade or passes a unit. */
@Composable
internal fun StepPractice(worksheetId: String, steps: List<String>) {
    val labels = remember(steps) { steps.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(6) }
    if (labels.size < 2) return
    var started by rememberSaveable(worksheetId) { mutableStateOf(false) }
    if (!started) {
        TextButton({ started = true }) { Text("练一下 · 还原讲解顺序") }
        return
    }
    val order = remember(worksheetId, labels) {
        val natural = labels.indices.toList()
        natural.shuffled(Random(worksheetId.hashCode())).let { if (it == natural) it.reversed() else it }
    }
    var chosen by rememberSaveable(worksheetId) { mutableStateOf(listOf<Int>()) }
    var checked by rememberSaveable(worksheetId) { mutableStateOf(false) }
    val incorrect = chosen.indices.firstOrNull { chosen[it] != it }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("还原刚才的顺序 · ${chosen.size}/${labels.size}", fontWeight = FontWeight.Bold)
            Text("按顺序点选步骤，只练习，不计分。", style = MaterialTheme.typography.bodySmall)
            chosen.forEachIndexed { position, index ->
                Text("${position + 1}   ${labels[index]}", color = if (checked && incorrect == position)
                    MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            }
            order.filterNot { it in chosen }.forEach { index ->
                OutlinedButton({ chosen = chosen + index }, Modifier.fillMaxWidth()) { Text(labels[index]) }
            }
            if (checked) Text(if (incorrect == null) "顺序正确。试着解释相邻两步为什么相连。"
                else "从第 ${incorrect + 1} 步开始和讲解不一致。可撤回重试。")
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (chosen.size == labels.size && !checked) Button({ checked = true }) { Text("检查顺序") }
                TextButton({ checked = false; chosen = chosen.dropLast(1) }, enabled = chosen.isNotEmpty()) { Text("撤回一步") }
                TextButton({ checked = false; chosen = emptyList(); started = false }) { Text("结束练习") }
            }
        }
    }
}
