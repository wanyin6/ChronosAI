package com.chronos.ai.ui.school

import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.key
import androidx.compose.material3.Switch
import androidx.compose.material3.Slider
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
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
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LearningSchoolScreen(viewModel: LearningSchoolViewModel, onSetup: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val busySeconds by produceState(0L, state.busy, state.busySinceMillis) {
        if (!state.busy || state.busySinceMillis <= 0L) {
            value = 0L
        } else {
            while (true) {
                value = ((System.currentTimeMillis() - state.busySinceMillis) / 1_000L).coerceAtLeast(0L)
                delay(1_000L)
            }
        }
    }
    var composer by rememberSaveable { mutableStateOf("") }
    val active = state.lesson
    var recall by rememberSaveable(active) { mutableStateOf("") }
    var transfer by rememberSaveable(active) { mutableStateOf("") }
    var confidence by rememberSaveable(active) { mutableIntStateOf(70) }
    var partialItem by remember { mutableStateOf<LearningDayItem?>(null) }
    var partialCount by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        viewModel.addMaterial(chatAttachment(context, uri))
    }
    BackHandler(enabled = active != null && !state.busy) { viewModel.closeLesson() }
    Scaffold(topBar = { TopAppBar(title = { Text("AI 学校", fontWeight = FontWeight.Bold) }, actions = {
        if (active != null) TextButton(onClick = viewModel::closeLesson, enabled = !state.busy) { Text("返回") }
        else IconButton(enabled = !state.busy, onClick = { picker.launch(arrayOf("*/*")) }) { Icon(Icons.Default.AttachFile, "上传资料") }
    }) }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
            if (state.busy) item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp))
                    Text(state.stage + " · 已等待 " + busySeconds + " 秒 · " + state.streamedCharacters + " 字", Modifier.weight(1f).padding(10.dp))
                    TextButton(onClick = viewModel::cancelCurrent) { Text("停止") }
                }
                if (state.streamPreview.isNotBlank()) Text(state.streamPreview)
            }
            state.error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
            state.notice?.let { message -> item { Text(message) } }
            state.lastGrade?.let { grade -> item { GradeCard(grade.nextMessage) } }
            if (active != null) {
                item {
                    LessonCard(active, recall, transfer, confidence, !state.busy, { recall = it }, { transfer = it },
                        { confidence = it }, { viewModel.submitAnswers(recall, transfer, confidence) })
                }
                return@LazyColumn
            }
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
            val goal = state.goals.firstOrNull { it.id == state.selectedGoalId }
            if (state.goals.isNotEmpty()) item {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(viewModel::startAnotherGoal, enabled = !state.busy) { Text("＋ 新目标") }
                    GoalPicker(state.goals, state.selectedGoalId, viewModel::selectGoal)
                }
            }
            if (goal?.status != "ACTIVE") {
                if (state.snapshot.messages.isEmpty()) item {
                    Text("你想学会什么？", style = MaterialTheme.typography.headlineMedium)
                    Text("比如，下一次四级我想考到 550 分，听力最弱。")
                }
                item { ConversationCard(state.snapshot.messages) }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("自动搜索公开资料 · 全局联网", Modifier.weight(1f))
                        Switch(state.config.webSearchEnabled, { viewModel.toggleSearch() }, enabled = !state.busy)
                    }
                    Composer(composer, state.busy, state.stage, state.streamedCharacters, { composer = it },
                        { viewModel.sendMessage(composer); composer = "" }, { picker.launch(arrayOf("*/*")) })
                    if (state.error != null) state.snapshot.messages.lastOrNull { it.role == "user" }?.let { last ->
                        TextButton({ composer = last.content }) { Text("重新编辑上条消息") }
                    }
                }
            }
            if (goal != null) {
                val units = state.snapshot.units
                if (goal.status == "ACTIVE") item {
                    Text(goal.title, style = MaterialTheme.typography.headlineSmall)
                    val passed = units.count { it.status == "MASTERED" }
                    LinearProgressIndicator({ passed.toFloat() / units.size.coerceAtLeast(1) }, Modifier.fillMaxWidth())
                    Text("已掌握 $passed / " + units.size + " 个单元")
                    val rows = state.snapshot.todayItems.sortedByDescending { it.kind == "REVIEW" }
                    if (rows.isEmpty()) Text("今天暂无任务，可在下方查看路线。")
                    else TodayLearningCard(rows, { id -> units.firstOrNull { it.id == id }?.title ?: "学习单元" },
                        viewModel::startLesson, viewModel::markItem, { partialItem = it; partialCount = "" })
                    TextButton(viewModel::adjust, enabled = !state.busy) { Text("按最新课表调整日程") }
                }
                item { GoalStatusCard(goal, units.size, viewModel::confirmPlan) }
                if (units.isNotEmpty()) item {
                    var expanded by rememberSaveable(goal.id) { mutableStateOf(false) }
                    TextButton({ expanded = !expanded }) { Text(if (expanded) "收起路线" else "查看全部单元") }
                    if (expanded) units.forEach { unit ->
                        Text(unit.title, fontWeight = FontWeight.Bold)
                        Text(unit.outcome + " · " + unit.estimateMinutes + " 分钟")
                        unit.nextReviewDate?.let { Text("复习 $it") }
                    }
                }
                item {
                    Text("课程资料 · 本机保存，按需提取相关片段", style = MaterialTheme.typography.titleSmall)
                    state.snapshot.materials.forEach { material ->
                        Text(material.title, fontWeight = FontWeight.Bold)
                        Text(material.note, style = MaterialTheme.typography.bodySmall)
                        if (material.sourceUrl.isNotBlank()) SelectionContainer { Text(material.sourceUrl) }
                        TextButton({ viewModel.removeMaterial(material.id) }, enabled = !state.busy) { Text("移除此资料") }
                    }
                }
            }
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

@Composable private fun GoalPicker(goals: List<LearningGoal>, selected: String?, onSelect: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) { goals.forEach { goal -> FilterChip(goal.id == selected, { onSelect(goal.id) }, label = { Text(goal.title.ifBlank { "未命名目标" }.take(12), maxLines = 1, overflow = TextOverflow.Ellipsis) }) } }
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
            Column(Modifier.weight(1f)) { Text(unitTitle(item.unitId), fontWeight = FontWeight.Medium); Text(item.quantifiableTarget.ifBlank { "完成本节并通过检验" }, style = MaterialTheme.typography.bodySmall); Text(item.durationMinutes.toString() + " 分钟 · " + (if (item.kind == "REVIEW") "复习" else item.dateIso), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            when (item.status) { StudyItemStatus.COMPLETED.name -> Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary); StudyItemStatus.PARTIAL.name -> TextButton({ onStart(item.id) }) { Text("补漏") }; else -> IconButton(onClick = { onStart(item.id) }) { Icon(Icons.Default.PlayArrow, "开始") } }
        }
        if (item.kind != "REVIEW" && item.status == "PLANNED") {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { onMark(item.id, StudyItemStatus.COMPLETED) }) { Text("我已做完") }
                if (item.targetCount > 0) TextButton(onClick = { onPartial(item) }) { Text("只做了一部分") }
                TextButton(onClick = { onMark(item.id, StudyItemStatus.NEEDS_REPLAN) }) { Text("还没做") }
            }
        }
    }
}

@Composable private fun ConversationCard(messages: List<com.chronos.ai.school.LearningMessage>) {
    if (messages.isEmpty()) return
    Card { Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { Text("目标对话", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold); messages.takeLast(4).forEach { Text((if (it.role == "user") "你：" else "老师：") + it.content, style = MaterialTheme.typography.bodySmall) } } }
}

@Composable private fun LessonCard(lesson: LearningLessonResult, recall: String, transfer: String, confidence: Int, enabled: Boolean, onRecall: (String) -> Unit, onTransfer: (String) -> Unit, onConfidence: (Int) -> Unit, onSubmit: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) { Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.AutoStories, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.size(8.dp)); Text(lesson.lesson.title.ifBlank { lesson.unit.title }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
        var page by rememberSaveable(lesson.dayItemId) { mutableIntStateOf(0) }
        val content = lesson.lesson
        val pages = listOf(content.coreIdea, content.analogy) + content.steps + listOf(content.workedExample, content.commonMistake)
        val slides = pages.filter(String::isNotBlank)
        LinearProgressIndicator({ (page + 1f) / (slides.size + 1) }, Modifier.fillMaxWidth())
        if (page < slides.size) {
            Text("讲解 " + (page + 1) + " / " + slides.size)
            SelectionContainer { Text(slides[page], style = MaterialTheme.typography.titleLarge) }
            content.conceptMap.take(5).forEachIndexed { index, node ->
                if (index > 0) Text("↓", Modifier.align(Alignment.CenterHorizontally))
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
                    color = if (index == page) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surface) {
                    Text(node, Modifier.padding(12.dp))
                }
            }
            Row {
                TextButton({ page-- }, enabled = page > 0) { Text("上一步") }
                Button({ page++ }) { Text(if (page == slides.lastIndex) "合上讲义，开始检验" else "下一步") }
            }
            return@Column
        }
        TextButton({ page = 0 }) { Text("回看讲义") }
        ComputerWorksheet(lesson, enabled, onRecall, onTransfer)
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
        Slider(confidence.toFloat(), { onConfidence(it.toInt()) }, valueRange = 0f..100f)
        Button(enabled = enabled && recall.isNotBlank() && transfer.isNotBlank(), onClick = onSubmit) { Text("提交检验") }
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
