package com.chronos.ai.ui.school

import android.net.Uri
import android.content.Context
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import com.chronos.ai.ai.ChatAttachment
import com.chronos.ai.school.GoalStatus
import com.chronos.ai.school.LearningDayItem
import com.chronos.ai.school.LearningGoal
import com.chronos.ai.school.LearningLessonResult
import com.chronos.ai.school.StudyItemStatus
import com.chronos.ai.ui.theme.Horizon
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LearningSchoolScreen(viewModel: LearningSchoolViewModel, onSetup: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var composer by rememberSaveable { mutableStateOf("") }
    var recall by rememberSaveable { mutableStateOf("") }
    var transfer by rememberSaveable { mutableStateOf("") }
    var confidence by rememberSaveable { mutableIntStateOf(70) }
    var partialItem by remember { mutableStateOf<LearningDayItem?>(null) }
    var partialCount by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        viewModel.addMaterial(chatAttachment(context, uri))
    }
    Scaffold(topBar = { TopAppBar(title = { Text("AI 学校", fontWeight = FontWeight.Bold) }, actions = {
        IconButton(onClick = { picker.launch(arrayOf("*/*")) }) { Icon(Icons.Default.AttachFile, "上传资料") }
    }) }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
            item { Horizon("LEARN WITH CHRONOS", if (state.goals.isEmpty()) "把想学的事，变成今天能完成的一小步" else "今天只需要完成下一步", "目标由你描述，路线、课程、检验和复习由系统一起维护。任务不固定到某个钟点，完成当天的量就算前进。") }
            state.setupGuidance?.let { hint ->
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(hint, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = onSetup) { Text("配置模型") }
                        }
                    }
                }
            }
            if (state.goals.isEmpty()) item { EmptyGoalCard({ composer = "我想学会一项技能，帮我从目标开始规划" }, onSetup) }
            else {
                item { GoalPicker(state.goals, state.selectedGoalId, viewModel::selectGoal) }
                val goal = state.goals.firstOrNull { it.id == state.selectedGoalId }
                if (goal != null) {
                    item { GoalStatusCard(goal, state.snapshot.units.size, viewModel::confirmPlan) }
                    if (state.snapshot.todayItems.isNotEmpty()) item {
                        TodayLearningCard(
                            state.snapshot.todayItems,
                            { id -> state.snapshot.units.firstOrNull { it.id == id }?.title ?: "学习单元" },
                            viewModel::startLesson,
                            viewModel::markItem,
                            { item -> partialItem = item; partialCount = "" }
                        )
                    }
                    item { MaterialCard(state.snapshot.materials.size, state.snapshot.materials.map { it.title }) }
                    item { ConversationCard(state.snapshot.messages) }
                }
            }
            state.lastGrade?.let { grade -> item { GradeCard(grade.nextMessage) } }
            state.lesson?.let { lesson -> item {
                LessonCard(lesson, recall, transfer, confidence, !state.busy, { recall = it }, { transfer = it }, { confidence = it }, { viewModel.submitAnswers(recall, transfer, confidence) })
            } }
            if (state.busy && state.streamPreview.isNotBlank()) item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("课堂正在生成", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(state.streamPreview, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            item { Composer(composer, state.busy, state.stage, state.streamedCharacters, { composer = it }, { viewModel.sendMessage(composer); composer = "" }, { picker.launch(arrayOf("*/*")) }) }
            state.error?.let { error -> item { Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) { Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) { Text(error, Modifier.weight(1f), color = MaterialTheme.colorScheme.onErrorContainer); TextButton(viewModel::clearError) { Text("知道了") } } } } }
        }
    }
    partialItem?.let { item ->
        AlertDialog(
            onDismissRequest = { partialItem = null },
            title = { Text("记录今天完成的量") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("今天安排 ${item.targetCount} 项。这里只修正执行记录，不代表已经掌握。")
                    OutlinedTextField(
                        value = partialCount,
                        onValueChange = { value -> partialCount = value.filter(Char::isDigit).take(6) },
                        label = { Text("实际完成数量") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    partialCount.toIntOrNull()?.takeIf { it in 0 until item.targetCount }?.let { count ->
                        viewModel.reviewItem(item.id, StudyItemStatus.PARTIAL, count)
                        partialItem = null
                    }
                }, enabled = partialCount.toIntOrNull()?.let { it in 0 until item.targetCount } == true) { Text("保存并安排补漏") }
            },
            dismissButton = { TextButton(onClick = { partialItem = null }) { Text("返回") } }
        )
    }
}

@Composable private fun EmptyGoalCard(onStart: () -> Unit, onSetup: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) { Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Default.AutoStories, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
        Text("先说清楚你想学会什么", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("例如“我想在下一次四级考试前考得不错”或“我想学会用 Python 做数据分析”。系统会继续追问关键条件，不会先让你填复杂表格。")
        Button(onClick = onStart) { Icon(Icons.Default.Add, null); Spacer(Modifier.size(6.dp)); Text("开始描述目标") }
        TextButton(onClick = onSetup) { Text("配置模型") }
    } }
}

@Composable private fun GoalPicker(goals: List<LearningGoal>, selected: String?, onSelect: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) { goals.take(4).forEach { goal -> FilterChip(goal.id == selected, { onSelect(goal.id) }, label = { Text(goal.title.ifBlank { "未命名目标" }.take(12), maxLines = 1, overflow = TextOverflow.Ellipsis) }) } }
}

@Composable private fun GoalStatusCard(goal: LearningGoal, unitCount: Int, onConfirm: () -> Unit) {
    val statusText = when (goal.status) { GoalStatus.CLARIFYING.name -> "还在和老师确认目标"; GoalStatus.READY.name -> "路线已经准备好，确认后开始"; GoalStatus.ACTIVE.name -> "课程进行中"; GoalStatus.COMPLETED.name -> "目标已完成"; else -> "目标草稿" }
    Card { Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(goal.title.ifBlank { "你的学习目标" }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(goal.outcome.ifBlank { "继续和老师聊聊你想达到的结果" }, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Text(statusText, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium); if (unitCount > 0) Text(unitCount.toString() + " 个课程单元"); goal.targetDate?.let { Text("截止 " + it) } }
        if (goal.projectedRisk == "AT_RISK") Text("按当前课表和完成节奏，期限存在风险。系统会保持诚实，不用不现实的每日量掩盖问题。", color = MaterialTheme.colorScheme.error)
        if (goal.sourceNote.isNotBlank()) Text(goal.sourceNote.take(260), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (goal.status == GoalStatus.READY.name) Button(onClick = onConfirm) { Text("开始学习") }
    } }
}

@Composable private fun TodayLearningCard(items: List<LearningDayItem>, unitTitle: (String) -> String, onStart: (String) -> Unit, onMark: (String, StudyItemStatus) -> Unit, onPartial: (LearningDayItem) -> Unit) {
    val today = LocalDate.now().toString()
    val overdue = items.filter { it.dateIso < today }
    val todayItems = items.filter { it.dateIso == today }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) { Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.Lightbulb, null, tint = MaterialTheme.colorScheme.secondary); Spacer(Modifier.size(8.dp)); Text("今天的学习量", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
        Text("不规定你几点完成。把这些量做完，系统会根据结果安排下一次复习。", style = MaterialTheme.typography.bodySmall)
        if (overdue.isNotEmpty()) {
            Text("之前没完成的学习量", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            overdue.forEach { item -> LearningDayRow(item, unitTitle, onStart, onMark, onPartial) }
        }
        if (todayItems.isNotEmpty()) Text("今天", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        todayItems.forEach { item -> LearningDayRow(item, unitTitle, onStart, onMark, onPartial) }
    } }
}

@Composable private fun LearningDayRow(item: LearningDayItem, unitTitle: (String) -> String, onStart: (String) -> Unit, onMark: (String, StudyItemStatus) -> Unit, onPartial: (LearningDayItem) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(unitTitle(item.unitId), fontWeight = FontWeight.Medium); Text(item.quantifiableTarget.ifBlank { "完成本节并通过检验" }, style = MaterialTheme.typography.bodySmall); Text(item.durationMinutes.toString() + " 分钟 · " + item.kind, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            when (item.status) { StudyItemStatus.COMPLETED.name -> Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary); StudyItemStatus.PARTIAL.name -> Text("补漏", color = MaterialTheme.colorScheme.error); else -> IconButton(onClick = { onStart(item.id) }) { Icon(Icons.Default.PlayArrow, "开始") } }
        }
        if (item.status in setOf(StudyItemStatus.PLANNED.name, StudyItemStatus.IN_PROGRESS.name)) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { onMark(item.id, StudyItemStatus.COMPLETED) }) { Text("我已做完") }
                if (item.targetCount > 0) TextButton(onClick = { onPartial(item) }) { Text("只做了一部分") }
                TextButton(onClick = { onMark(item.id, StudyItemStatus.NEEDS_REPLAN) }) { Text("还没做") }
            }
        }
    }
}

@Composable private fun MaterialCard(count: Int, titles: List<String>) {
    Card { Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.AutoMirrored.Filled.MenuBook, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.size(8.dp)); Text("本地课程工作区", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold); Spacer(Modifier.weight(1f)); Text(count.toString() + " 份") }
        Text("资料保存在手机应用目录，课堂按问题检索少量摘录。整份文件不会进入聊天历史。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        titles.take(4).forEach { Text("· " + it, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    } }
}

@Composable private fun ConversationCard(messages: List<com.chronos.ai.school.LearningMessage>) {
    if (messages.isEmpty()) return
    Card { Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { Text("目标对话", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold); messages.takeLast(4).forEach { Text((if (it.role == "user") "你：" else "老师：") + it.content, style = MaterialTheme.typography.bodySmall) } } }
}

@Composable private fun LessonCard(lesson: LearningLessonResult, recall: String, transfer: String, confidence: Int, enabled: Boolean, onRecall: (String) -> Unit, onTransfer: (String) -> Unit, onConfidence: (Int) -> Unit, onSubmit: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) { Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.AutoStories, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.size(8.dp)); Text(lesson.lesson.title.ifBlank { lesson.unit.title }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
        Text(lesson.lesson.coreIdea, style = MaterialTheme.typography.bodyLarge)
        if (lesson.lesson.analogy.isNotBlank()) Text("打个比方：" + lesson.lesson.analogy)
        if (lesson.lesson.conceptMap.isNotEmpty()) { Text("概念地图", fontWeight = FontWeight.Bold); Text(lesson.lesson.conceptMap.joinToString("  →  ")) }
        lesson.lesson.steps.forEachIndexed { index, step -> Text((index + 1).toString() + ". " + step) }
        if (lesson.lesson.workedExample.isNotBlank()) Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = .8f)) { Text(lesson.lesson.workedExample, Modifier.padding(12.dp)) }
        if (lesson.lesson.commonMistake.isNotBlank()) Text("容易错在：" + lesson.lesson.commonMistake, color = MaterialTheme.colorScheme.error)
        if (lesson.lesson.sources.isNotEmpty()) {
            HorizontalDivider()
            Text("这节课参考了", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            lesson.lesson.sources.forEach { source ->
                Text(source.title + if (source.locator.isBlank()) "" else " · " + source.locator, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        HorizontalDivider(); Text("先不要回看上面的内容，试着用自己的话回答。", fontWeight = FontWeight.Bold); Text(lesson.lesson.recallQuestion)
        OutlinedTextField(recall, onRecall, Modifier.fillMaxWidth(), enabled = enabled, label = { Text("主动回忆") }, minLines = 2)
        Text(lesson.lesson.transferQuestion); OutlinedTextField(transfer, onTransfer, Modifier.fillMaxWidth(), enabled = enabled, label = { Text("迁移应用") }, minLines = 2)
        Text("你对这次掌握程度的自评：" + confidence + "%"); LinearProgressIndicator({ confidence / 100f }, Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { OutlinedButton(enabled = enabled && confidence > 10, onClick = { onConfidence((confidence - 10).coerceAtLeast(0)) }) { Text("低一些") }; OutlinedButton(enabled = enabled && confidence < 100, onClick = { onConfidence((confidence + 10).coerceAtMost(100)) }) { Text("高一些") }; Button(enabled = enabled && recall.isNotBlank() && transfer.isNotBlank(), onClick = onSubmit) { Text("提交检验") } }
    } }
}

@Composable private fun GradeCard(message: String) { Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) { Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { Text("这次检验的结果", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold); Text(message) } } }

@Composable private fun Composer(value: String, busy: Boolean, stage: String, streamedCharacters: Int, onValueChange: (String) -> Unit, onSend: () -> Unit, onAttach: () -> Unit) {
    Card { Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { OutlinedTextField(value, onValueChange, Modifier.fillMaxWidth(), enabled = !busy, placeholder = { Text("告诉老师你想学什么，或回答它的问题") }, minLines = 2, maxLines = 5); Row(verticalAlignment = Alignment.CenterVertically) { IconButton(onClick = onAttach, enabled = !busy) { Icon(Icons.Default.AttachFile, "上传资料") }; if (busy) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.size(8.dp)); Text(stage.ifBlank { "处理中" } + if (streamedCharacters > 0) " · 已接收 $streamedCharacters 字" else "", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f)) } else Spacer(Modifier.weight(1f)); Button(onClick = onSend, enabled = value.isNotBlank() && !busy) { Text("发给老师") } } } }
}

private fun chatAttachment(context: Context, uri: Uri): ChatAttachment {
    val name = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "学习资料"
    val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
    return ChatAttachment(uri.toString(), name, mime, mime.startsWith("image/"))
}
