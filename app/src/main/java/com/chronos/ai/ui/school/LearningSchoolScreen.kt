package com.chronos.ai.ui.school

import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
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
import androidx.compose.runtime.mutableLongStateOf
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
import com.chronos.ai.school.LearningSchoolSnapshot
import com.chronos.ai.school.LearningSourceRef
import com.chronos.ai.school.LessonAnswers
import com.chronos.ai.school.LearningLessonResult
import com.chronos.ai.school.LearningReviewSchedule
import com.chronos.ai.school.lessonBlocks
import com.chronos.ai.school.StudyItemStatus
import com.chronos.ai.ui.theme.Horizon
import java.time.LocalDate
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LearningSchoolScreen(viewModel: LearningSchoolViewModel, onSetup: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val desktop by viewModel.desktop.state.collectAsStateWithLifecycle()
    DisposableEffect(lifecycle, viewModel) {
        fun leaving() {
            viewModel.flushDraft()
            if ((context as? android.app.Activity)?.isChangingConfigurations != true) viewModel.desktop.disconnect()
        }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) leaving() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); leaving() }
    }
    var busySeconds by remember(state.busySinceMillis) { mutableLongStateOf(0L) }
    LaunchedEffect(state.busy, state.busySinceMillis) {
        while (state.busy && state.busySinceMillis > 0L) {
            busySeconds = ((SystemClock.elapsedRealtime() - state.busySinceMillis) / 1_000L).coerceAtLeast(0L)
            delay(1_000L)
        }
    }
    var composer by rememberSaveable { mutableStateOf("") }
    val active = state.lesson
    val (recall, transfer) = state.answers
    var confidence by rememberSaveable(active?.dayItemId) { mutableIntStateOf(70) }
    var partialItem by remember { mutableStateOf<LearningDayItem?>(null) }
    var partialCount by rememberSaveable { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<LearningGoal?>(null) }
    var deleteItemTarget by remember { mutableStateOf<LearningDayItem?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        viewModel.addMaterial(chatAttachment(context, uri))
    }
    BackHandler(enabled = active != null || state.busy) {
        if (state.busy) viewModel.cancelCurrent() else viewModel.closeLesson()
    }
    var showConnection by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    LaunchedEffect(active?.worksheetId, state.selectedGoalId, state.lastGrade, state.error, showConnection) {
        listState.scrollToItem(0)
    }
    Scaffold(topBar = {
        Column {
            TopAppBar(title = { Text(if (active == null) "学习" else "课堂", fontWeight = FontWeight.Bold) }, actions = {
                if (active == null) state.goals.firstOrNull { it.id == state.selectedGoalId }?.let { current ->
                    IconButton({ deleteTarget = current }, enabled = !state.busy) {
                        Icon(Icons.Default.DeleteOutline, "删除此学习目标")
                    }
                }
                if (active != null) TextButton(onClick = viewModel::closeLesson, enabled = !state.busy) { Text("返回") }
                if (!state.config.useLocalModel) {
                    TextButton({ showConnection = !showConnection }) {
                        Text(if (state.config.relayCompatibility) "兼容模式" else "云端接口")
                    }
                } else TextButton(onSetup) { Text("本地模型") }
            })
            if (state.busy) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp))
                    Text(state.stage + " · 已等待 " + busySeconds + " 秒" +
                        (if (state.streamedCharacters > 0) " · ${state.streamedCharacters} 字" else ""),
                        Modifier.weight(1f).padding(10.dp), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = viewModel::cancelCurrent) { Text("停止") }
                }
            }
        }
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), state = listState,
            verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
            if (!state.config.useLocalModel && (showConnection || state.error != null)) item {
                Card { Column(Modifier.padding(16.dp)) {
                    Text(state.config.modelName.ifBlank { "未选择模型" }, fontWeight = FontWeight.Bold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("接口兼容模式", Modifier.weight(1f))
                        Switch(state.config.relayCompatibility, { viewModel.setCompatibility(it) }, enabled = !state.busy)
                    }
                    Text("连接重置时可试用。下次请求使用 HTTP/1.1，一次返回完整回答。切换不会发送请求。", style = MaterialTheme.typography.bodySmall)
                    TextButton(onSetup) { Text("检查接口设置") }
                } }
            }
            if (state.busy && state.streamPreview.isNotBlank()) item { Text(state.streamPreview) }
            state.error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
            state.notice?.let { message -> item { Text(message) } }
            state.lastGrade?.let { grade -> item { GradeCard(grade.nextMessage) } }
            if (active != null) {
                item {
                    LessonCard(active, state.answers, confidence, !state.busy && desktop.conflict == null,
                        viewModel.desktop, desktop, state.savingDraft, viewModel::explainSlide, viewModel::inspectSource,
                        viewModel::saveAnswerDraft, { confidence = it }, { viewModel.submitAnswers(recall, transfer, confidence) })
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
                if (state.snapshot.messages.isEmpty() && goal?.status != "READY") item {
                    Card(shape = RoundedCornerShape(26.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                        Column(Modifier.fillMaxWidth().padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("新学习目标", style = MaterialTheme.typography.labelLarge)
                            Text("你想学会什么？", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                            Text("说说你想达到的水平。我会结合课表和待办安排每天的学习量，等你确认后再开课。")
                        }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("备考四级" to "下次四级想考到 550 分，我的听力最弱。", "学编程" to "我想从零开始用 Python 做一个记账工具。", "准备面试" to "我想在三周内准备好第一次求职面试。").forEach { (label, sample) ->
                            OutlinedButton({ composer = sample }, enabled = !state.busy && composer.isBlank()) { Text(label) }
                        }
                    }
                }
                item { ConversationCard(state.snapshot.messages) }
                item {
                    Composer(composer, state.busy, state.stage, state.streamedCharacters, { composer = it },
                        { viewModel.sendMessage(composer); composer = "" }, { picker.launch(arrayOf("*/*")) })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("自动搜索公开资料 · 全局联网", Modifier.weight(1f))
                        Switch(state.config.webSearchEnabled, { viewModel.toggleSearch() }, enabled = !state.busy)
                    }
                    Text(if (state.config.useLocalModel) "上传资料保存在本机。开启搜索后会向外部搜索服务发送经处理的关键词。"
                        else "上传资料保存在本机。云端模型会收到相关摘录，关闭公开搜索仅停止网页检索。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (state.error != null) state.snapshot.messages.lastOrNull { it.role == "user" }?.let { last ->
                        TextButton({ composer = last.content }) { Text("重新编辑上条消息") }
                    }
                }
            }
            if (goal != null) {
                val units = state.snapshot.units
                if (goal.status == "ACTIVE") item {
                    val queue = state.snapshot.todayItems
                    val blocked = lessonBlocks(queue, units)
                    val next = queue.filter { it.id !in blocked && it.status != "COMPLETED" }
                        .minByOrNull { when { it.status == "IN_PROGRESS" -> 0; it.status == "PARTIAL" -> 1; it.kind == "REVIEW" -> 2; else -> 3 } }
                    Card(shape = RoundedCornerShape(26.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(goal.title, style = MaterialTheme.typography.labelLarge)
                            Text(next?.let { row -> units.firstOrNull { it.id == row.unitId }?.title } ?: if (queue.any { it.id in blocked }) "先核对前面的任务" else "今天的学习已安排妥当",
                                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            if (next != null) {
                                Text(next.quantifiableTarget.ifBlank { "完成本节并通过检验" } + " · 约 " + next.durationMinutes + " 分钟")
                                Button({ viewModel.startLesson(next.id) }, Modifier.fillMaxWidth(), enabled = !state.busy) {
                                    Text(when { next.status == "IN_PROGRESS" -> "继续上课"; next.status == "PARTIAL" -> "开始补漏"; next.kind == "REVIEW" -> "闭卷复习"; next.dateIso < LocalDate.now().toString() -> "补上这节课"; else -> "开始今天的学习" })
                                }
                            }
                            val passed = units.count { it.status == "MASTERED" }
                            LinearProgressIndicator({ passed.toFloat() / units.size.coerceAtLeast(1) }, Modifier.fillMaxWidth())
                            Text("已掌握 $passed / " + units.size + " 个单元")
                        }
                    }
                    if (state.goals.count { it.status == "ACTIVE" } > 1) {
                        val loads = state.dailyLoads
                        Text("全部目标今天还需约 ${loads.sumOf { it.minutes }} 分钟 · ${loads.sumOf { it.reviews }} 项复习", style = MaterialTheme.typography.titleSmall)
                        val unchecked = loads.sumOf { it.unchecked }
                        if (unchecked > 0) Text("另有 $unchecked 项待核对，暂未算作缺课。", style = MaterialTheme.typography.bodySmall)
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            state.goals.filter { it.status == "ACTIVE" }.forEach { other ->
                                val load = loads.firstOrNull { it.goalId == other.id }
                                TextButton({ viewModel.selectGoal(other.id) }, enabled = !state.busy && other != goal) {
                                    Text(other.title.take(12) + " · ${load?.minutes ?: 0} 分钟")
                                }
                            }
                        }
                    }
                    val rows = state.snapshot.todayItems.sortedByDescending { it.kind == "REVIEW" }
                    if (rows.isEmpty()) Text("今天暂无任务，可在下方查看路线。")
                    else TodayLearningCard(rows, lessonBlocks(rows, units), { id -> units.firstOrNull { it.id == id }?.title ?: "学习单元" },
                        viewModel::startLesson, viewModel::markItem, { partialItem = it; partialCount = "" },
                        onDelete = { deleteItemTarget = it })
                    state.calendarNote?.let { note ->
                        var details by rememberSaveable { mutableStateOf(false) }
                        TextButton({ details = !details }) { Text(if (details) "收起日程说明" else "查看自动核算结果") }
                        if (details) Text(note, style = MaterialTheme.typography.bodySmall)
                    }
                    if (state.snapshot.removed.isNotEmpty()) {
                        var open by rememberSaveable(goal.id) { mutableStateOf(false) }
                        TextButton({ open = !open }) { Text("已移除的安排 · " + state.snapshot.removed.size) }
                        if (open) state.snapshot.removed.forEach { row ->
                            OutlinedButton({ viewModel.restoreItem(row) }, enabled = !state.busy) {
                                Text("恢复 · " + units.firstOrNull { it.id == row.unitId }?.title.orEmpty() + " · " + row.dateIso + " · " + row.durationMinutes + " 分钟")
                            }
                        }
                    }
                    TextButton(viewModel::adjust, enabled = !state.busy) { Text("按课表重排所有学习目标") }
                }
                if (goal.status == "ACTIVE") state.snapshot.recap?.let { report ->
                    item { RecapCard(goal.id, report) }
                }
                item {
                    GoalStatusCard(goal, state.snapshot, !state.busy, viewModel::confirmPlan, { deleteItemTarget = it })
                    if (goal.status in setOf("ACTIVE", "READY")) GoalPaceEditor(goal, !state.busy, viewModel::reviseGoal)
                }
                if (units.isNotEmpty()) item {
                    var expanded by rememberSaveable(goal.id) { mutableStateOf(false) }
                    TextButton({ expanded = !expanded }) { Text(if (expanded) "收起路线" else "查看全部单元") }
                    if (expanded) units.forEach { unit ->
                        Text(unit.title, fontWeight = FontWeight.Bold)
                        Text(unit.outcome + " · " + unit.estimateMinutes + " 分钟")
                        unit.nextReviewDate?.let { Text("复习 $it") }
                        LearningReviewSchedule.forgetting(unit, LocalDate.now())?.let { probability ->
                            Text("目前估计遗忘概率 " + "%.0f%%".format(java.util.Locale.ROOT, probability * 100) + "。到期日会随新测验调整。", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                item {
                    Text("课程资料 · 本机保存，按需提取相关片段", style = MaterialTheme.typography.titleSmall)
                    if (goal.status == "ACTIVE") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("搜索公开资料 · 全局联网", Modifier.weight(1f))
                            Switch(state.config.webSearchEnabled, { viewModel.toggleSearch() }, enabled = !state.busy)
                        }
                        Text(if (state.config.useLocalModel) "使用本地模型。开启搜索会发送经处理的公开关键词。"
                            else "只控制公开搜索。所选云端模型仍会收到与问题有关的少量摘录。", style = MaterialTheme.typography.bodySmall)
                        OutlinedButton({ picker.launch(arrayOf("*/*")) }, enabled = !state.busy) { Text("给这门课补充资料") }
                        if (state.config.webSearchEnabled) TextButton({ viewModel.refreshResearch() }, enabled = !state.busy) { Text("重新搜索并核对来源") }
                    }
                    state.snapshot.materials.forEach { material ->
                        Text(material.title, fontWeight = FontWeight.Bold)
                        Text("来源等级：" + sourceTierLabel(material.sourceTier) + " · 核验状态：" + evidenceLabel(material.evidenceState) +
                            (material.publishedDate?.let { " · 发布于 $it" } ?: " · 未识别发布日期"),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("永久删除学习目标？") },
            text = {
                Text("“" + target.title.ifBlank { "未命名目标" } + "”及它的学习路线、评估记录、对话和资料都会删除，并重新核算其他学习目标。普通待办和课程表不受影响。此操作无法撤销。")
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteGoal(target.id)
                    deleteTarget = null
                }, enabled = !state.busy) { Text("永久删除") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("保留目标") } }
        )
    }
    deleteItemTarget?.let { item ->
        AlertDialog(
            onDismissRequest = { deleteItemTarget = null },
            title = { Text("从学习计划移除此任务？") },
            text = { Text("将移除“" + (state.snapshot.units.firstOrNull { it.id == item.unitId }?.title ?: "学习单元") + "”的本次安排，并重新核算其他学习目标。学习单元和既往成绩会保留。") },
            confirmButton = {
                TextButton(onClick = { viewModel.removePlannedItem(item.id); deleteItemTarget = null }, enabled = !state.busy) {
                    Text("移除这次安排")
                }
            },
            dismissButton = { TextButton(onClick = { deleteItemTarget = null }) { Text("保留任务") } }
        )
    }
}

@Composable private fun GoalPicker(goals: List<LearningGoal>, selected: String?, onSelect: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) { goals.forEach { goal -> FilterChip(goal.id == selected, { onSelect(goal.id) }, label = { Text(goal.title.ifBlank { "未命名目标" }.take(12), maxLines = 1, overflow = TextOverflow.Ellipsis) }) } }
}

@Composable private fun GoalStatusCard(goal: LearningGoal, snapshot: LearningSchoolSnapshot,
    enabled: Boolean, onConfirm: () -> Unit, onRemove: (LearningDayItem) -> Unit) {
    val unitCount = snapshot.units.size
    val risk = goal.projectedRisk == "AT_RISK"
    val statusText = when (goal.status) {
        GoalStatus.CLARIFYING.name -> "还在确认目标"
        GoalStatus.READY.name -> if (risk) "路线已保存，尚未排课" else "待确认路线"
        GoalStatus.ACTIVE.name -> "课程进行中"
        GoalStatus.COMPLETED.name -> "目标已完成"
        else -> "目标草稿"
    }
    Card { Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(goal.title.ifBlank { "你的学习目标" }, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)

        }
        Text(goal.outcome.ifBlank { "继续和老师聊聊你想达到的结果" }, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(listOfNotNull(statusText, if (unitCount > 0) "$unitCount 个单元" else null,
            goal.targetDate?.let { "截止 $it" }).joinToString(" · "), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
        if (risk) Text("目前的空闲时间可能不够。可以延长期限，或告诉老师先学哪一部分。", color = MaterialTheme.colorScheme.error)
        if (goal.status in setOf("READY", "ACTIVE") && snapshot.weekItems.isNotEmpty()) {
            LearningWeek(goal.id, snapshot, preview = goal.status == "READY", onRemove = onRemove)
        }
        if (goal.sourceNote.isNotBlank()) Text(goal.sourceNote.take(260), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (goal.status == GoalStatus.READY.name) Button(onClick = onConfirm, enabled = enabled) {
            Text(if (risk) "重新核算并尝试开课" else "开始学习")
        }
    } }
}

@Composable private fun TodayLearningCard(items: List<LearningDayItem>, blocks: Map<String, String>, unitTitle: (String) -> String, onStart: (String) -> Unit, onMark: (String, StudyItemStatus) -> Unit, onPartial: (LearningDayItem) -> Unit, onDelete: (LearningDayItem) -> Unit) {
    val today = LocalDate.now().toString()
    val overdue = items.filter { it.dateIso < today }
    val todayItems = items.filter { it.dateIso == today }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) { Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.Lightbulb, null, tint = MaterialTheme.colorScheme.secondary); Spacer(Modifier.size(8.dp)); Text("今天的学习量", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
        Text("不规定你几点完成。把这些量做完，系统会根据结果安排下一次复习。", style = MaterialTheme.typography.bodySmall)
        if (overdue.isNotEmpty()) {
            Text("之前的任务 · 先核对完成情况", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            overdue.forEach { item -> LearningDayRow(item, blocks[item.id], unitTitle, onStart, onMark, onPartial, onDelete) }
        }
        if (todayItems.isNotEmpty()) Text("今天", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        todayItems.forEach { item -> LearningDayRow(item, blocks[item.id], unitTitle, onStart, onMark, onPartial, onDelete) }
    } }
}

@Composable private fun LearningDayRow(item: LearningDayItem, block: String?, unitTitle: (String) -> String, onStart: (String) -> Unit, onMark: (String, StudyItemStatus) -> Unit, onPartial: (LearningDayItem) -> Unit, onDelete: (LearningDayItem) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(unitTitle(item.unitId), fontWeight = FontWeight.Medium); Text(item.quantifiableTarget.ifBlank { "完成本节并通过检验" }, style = MaterialTheme.typography.bodySmall); Text(item.durationMinutes.toString() + " 分钟 · " + (if (item.kind == "REVIEW") "复习" else item.dateIso), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            when {
                block != null -> Text(block, Modifier.weight(0.65f), style = MaterialTheme.typography.bodySmall)
                item.status == StudyItemStatus.COMPLETED.name -> Icon(Icons.Default.CheckCircle, "已通过", tint = MaterialTheme.colorScheme.primary)
                item.status == StudyItemStatus.PARTIAL.name -> TextButton({ onStart(item.id) }) { Text("补漏") }
                else -> IconButton(onClick = { onStart(item.id) }) { Icon(Icons.Default.PlayArrow, "开始") }
            }
        }
        if (item.dateIso < LocalDate.now().toString() && item.status == "PLANNED" && item.kind != "REVIEW") {
            Text("还没记录进度。做过的可以补记，再通过检验即可。", style = MaterialTheme.typography.bodySmall)
        }
        if (item.rationale.isNotBlank()) {
            var showReason by rememberSaveable(item.id) { mutableStateOf(false) }
            TextButton({ showReason = !showReason }) { Text(if (showReason) "收起安排说明" else "为什么这样安排？") }
            if (showReason) Text(item.rationale, style = MaterialTheme.typography.bodySmall)
        }
        if (block == null && item.kind != "REVIEW" && item.status == "PLANNED") {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { onMark(item.id, StudyItemStatus.COMPLETED) }) { Text("已做完") }
                if (item.targetCount > 0) TextButton(onClick = { onPartial(item) }) { Text("做了一部分") }
                TextButton(onClick = { onMark(item.id, StudyItemStatus.NEEDS_REPLAN) }) { Text("还没做") }
            }
        }
        if (item.kind == "NEW" && item.status in setOf("PLANNED", "NEEDS_REPLAN") && (item.completedCount ?: 0) == 0) {
            TextButton(onClick = { onDelete(item) }) { Text("移除这次安排") }
        }
    }
}

@Composable private fun ConversationCard(messages: List<com.chronos.ai.school.LearningMessage>) {
    if (messages.isEmpty()) return
    Card { Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { Text("目标对话", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold); messages.takeLast(4).forEach { Text((if (it.role == "user") "你：" else "老师：") + it.content, style = MaterialTheme.typography.bodySmall) } } }
}

@Composable private fun LessonCard(
    lesson: LearningLessonResult, answers: LessonAnswers, confidence: Int, enabled: Boolean,
    controller: ComputerClassController, desktop: ComputerClassStatus, savingDraft: Boolean,
    explain: suspend (LessonStep, Boolean) -> String, inspect: suspend (LearningSourceRef) -> String,
    onAnswers: (LessonAnswers) -> Unit,
    onConfidence: (Int) -> Unit, onSubmit: () -> Unit
) {
    val (recall, transfer) = answers
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) { Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.AutoStories, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.size(8.dp)); Text(lesson.lesson.title.ifBlank { lesson.unit.title }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
        val content = lesson.lesson
        Text(content.activityTitle, style = MaterialTheme.typography.labelLarge)
        if (!content.closedBook && content.sources.isEmpty()) {
            Text("模型讲解 · " + content.sourceLimit.ifBlank { "本节没有可核对的材料引用" },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ComputerClassPanel(lesson, enabled, controller, desktop)
        val slides = remember(content) { content.pages() }
        var page by rememberSaveable(lesson.worksheetId) {
            val resume = lesson.unit.draftRecall.isNotEmpty() || lesson.unit.draftTransfer.isNotEmpty()
            mutableIntStateOf(if (content.closedBook || resume) slides.size else 0)
        }
        LinearProgressIndicator({ (page + 1f) / (slides.size + 1) }, Modifier.fillMaxWidth())
        if (page < slides.size) {
            val step = slides[page]
            Text(step.title + " · " + (page + 1) + " / " + slides.size, style = MaterialTheme.typography.labelLarge)
            SelectionContainer { Text(step.text, style = MaterialTheme.typography.titleLarge) }
            LessonHelp(step, explain)
            if (!content.closedBook && content.sources.isNotEmpty()) SourceExcerpts(content.sources, inspect)
            if (page == slides.lastIndex) StepPractice(lesson.worksheetId, content.steps)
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
        if (!content.closedBook) TextButton({ page = 0 }) { Text("回看讲义") }
        if (!desktop.active) {
            var offline by rememberSaveable { mutableStateOf(false) }
            TextButton({ offline = !offline }) { Text(if (offline) "收起离线工具" else "无法连接？使用离线答题页") }
            if (offline) ComputerWorksheet(lesson, enabled, answers, onAnswers)
        }
        HorizontalDivider(); Text("先不要回看上面的内容，试着用自己的话回答。", fontWeight = FontWeight.Bold); Text(lesson.lesson.recallQuestion)
        OutlinedTextField(recall, { if (it.length <= 4_000) onAnswers(answers.copy(recall = it)) }, Modifier.fillMaxWidth(), enabled = enabled, label = { Text("主动回忆") }, minLines = 2)
        Text(lesson.lesson.transferQuestion)
        OutlinedTextField(transfer, { if (it.length <= 4_000) onAnswers(answers.copy(transfer = it)) }, Modifier.fillMaxWidth(), enabled = enabled, label = { Text("迁移应用") }, minLines = 2)
        Text(if (savingDraft) "正在保存到本机…" else "草稿自动保存在本机 · 每题最多 4000 字", style = MaterialTheme.typography.bodySmall)
        Text("你对这次掌握程度的自评：" + confidence + "%"); LinearProgressIndicator({ confidence / 100f }, Modifier.fillMaxWidth())
        Slider(confidence.toFloat(), { onConfidence(it.toInt()) }, valueRange = 0f..100f, enabled = enabled)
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

@Composable
private fun SourceExcerpts(sources: List<LearningSourceRef>, inspect: suspend (LearningSourceRef) -> String) {
    var selected by remember(sources) { mutableIntStateOf(-1) }
    TextButton({ selected = if (selected < 0) 0 else -1 }) {
        Text(if (selected < 0) "核对引用 · ${sources.size} 段" else "收起引用")
    }
    val source = sources.getOrNull(selected) ?: return
    if (sources.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        sources.indices.forEach { index ->
            FilterChip(index == selected, { selected = index }, label = { Text("摘录 ${index + 1}") })
        }
    }
    var excerpt by remember(source) { mutableStateOf("正在读取本机资料…") }
    LaunchedEffect(source) {
        excerpt = try { inspect(source) }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (invalid: IllegalStateException) { invalid.message ?: "无法还原本次摘录。" }
        catch (_: Exception) { "原文不可用，请检查本机资料是否仍在。" }
    }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(listOf(source.title, source.locator).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.titleSmall)
            Text(listOfNotNull(sourceTierLabel(source.sourceTier), evidenceLabel(source.evidenceState), source.publishedDate)
                .joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
            SelectionContainer { Text(excerpt) }
        }
    }
}

private fun sourceTierLabel(value: String) = when (value) {
    "GOVERNMENT_DOMAIN_CLUE" -> "政府域名线索"
    "EDUCATION_DOMAIN_CLUE" -> "教育域名线索"
    "KNOWN_PROVIDER_DOMAIN_CLUE" -> "考试机构域名线索"
    "INDEPENDENT_DOMAIN" -> "其他公开来源"
    "SEARCH_SNIPPET" -> "搜索摘要，未抓取"
    else -> "来源类型未判定"
}

private fun evidenceLabel(value: String) = when (value) {
    "INDEPENDENTLY_CORROBORATED" -> "多站点摘录一致，仍需原始公告"
    "CONFLICT" -> "来源存在说法差异"
    "OUTDATED" -> "资料可能过期"
    "SINGLE_SOURCE" -> "单站点，未交叉核验"
    "INSUFFICIENT" -> "证据不足"
    else -> "尚未核验"
}
