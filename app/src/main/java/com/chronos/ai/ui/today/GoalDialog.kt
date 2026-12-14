package com.chronos.ai.ui.today

import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.room.withTransaction
import com.chronos.ai.data.local.entity.TaskPriority
import com.chronos.ai.data.repository.*
import com.chronos.ai.di.AppContainer
import java.time.*
import kotlinx.coroutines.launch

internal fun TaskPriority.label() = when (this) {
    TaskPriority.LOW -> "次要"
    TaskPriority.NORMAL -> "普通"
    TaskPriority.HIGH -> "重要"
    TaskPriority.REDLINE -> "紧急"
}

@Composable
internal fun PriorityChooser(value: TaskPriority, choose: (TaskPriority) -> Unit) {
    Text("优先级", style = MaterialTheme.typography.labelLarge)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TaskPriority.values().forEach { p ->
            FilterChip(value == p, { choose(p) }, { Text(p.label()) })
        }
    }
}

@Composable
private fun Field(label: String, value: String, modifier: Modifier = Modifier, set: (String) -> Unit) {
    OutlinedTextField(value, set, modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true)
}

@Composable
fun GoalDialog(container: AppContainer, close: () -> Unit) {
    val repo = container.scheduleRepository
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var unit by rememberSaveable { mutableStateOf("页") }
    var total by rememberSaveable { mutableStateOf("") }
    var done by rememberSaveable { mutableStateOf("0") }
    var minutes by rememberSaveable { mutableStateOf("3") }
    var daily by rememberSaveable { mutableStateOf("60") }
    var due by rememberSaveable { mutableStateOf(LocalDate.now().plusDays(30).toString()) }
    var start by rememberSaveable { mutableStateOf("19:00") }
    var end by rememberSaveable { mutableStateOf("22:00") }
    var weekdays by rememberSaveable { mutableStateOf(false) }
    var priority by rememberSaveable { mutableStateOf(TaskPriority.NORMAL) }
    var preview by remember { mutableStateOf<Pair<GoalSpec, GoalPlan>?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun back() {
        if (busy) return
        if (preview == null) close() else { preview = null; error = "" }
    }
    fun proceed() {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                val pair = preview
                if (pair == null) {
                    require(name.isNotBlank() && unit.isNotBlank()) { "请填写目标名称和单位" }
                    val spec = GoalSpec(name.trim(), unit.trim(), total.toInt(), done.toInt(), LocalDate.parse(due),
                        LocalTime.parse(start), LocalTime.parse(end), minutes.toInt(), daily.toInt(), weekdays, priority)
                    preview = spec to repo.previewGoal(spec)
                } else {
                    val (goal, plan) = pair
                    container.database.withTransaction {
                        require(repo.previewGoal(goal) == plan) { "日程已变化，请返回重新预览" }
                        repo.createTasksWithAutoAlarm(plan.tasks(goal))
                    }
                    Toast.makeText(context, "已加入今日时间轴，可在项目中查看", Toast.LENGTH_LONG).show()
                    close()
                }
            } catch (_: java.time.format.DateTimeParseException) {
                error = "日期格式示例 2027-06-12，时间格式示例 09:00"
            } catch (_: NumberFormatException) {
                error = "数量和分钟数请填写整数"
            } catch (e: IllegalArgumentException) {
                error = e.message.orEmpty()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "未能完成排期，请检查日程后重试"
            } finally { busy = false }
        }
    }
    Dialog(::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val pair = preview
                Text(if (pair == null) "制定目标" else "每日安排", style = MaterialTheme.typography.headlineSmall)
                if (pair == null) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("按实际进度和速度修改示例，目标日留空。备考可分词汇、听力和真题分别制定，已加入的计划会占用时间。")
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("四级词汇", "四级听力", "真题训练", "阅读", "工作报告").forEachIndexed { i, title ->
                                AssistChip(onClick = {
                                    name = title; unit = listOf("词","段","套","页","节")[i]; total = listOf("900","30","6","300","12")[i]
                                    minutes = listOf("1","20","120","3","45")[i]; done = "0"
                                    daily = if (i == 2) "120" else "60"
                                    priority = if (i <= 2) TaskPriority.HIGH else TaskPriority.NORMAL
                                }, label = { Text(title) })
                            }
                        }
                        Field("目标名称", name) { name = it }
                        Field("考试或交付日期 YYYY-MM-DD", due) { due = it }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Field("总量", total, Modifier.weight(1f)) { total = it }
                            Field("已完成", done, Modifier.weight(1f)) { done = it }
                            Field("单位", unit, Modifier.weight(1f)) { unit = it }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Field("每单位分钟", minutes, Modifier.weight(1f)) { minutes = it }
                            Field("每天最多分钟", daily, Modifier.weight(1f)) { daily = it }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Field("可开始时间", start, Modifier.weight(1f)) { start = it }
                            Field("最晚结束", end, Modifier.weight(1f)) { end = it }
                        }
                        FilterChip(weekdays, { weekdays = !weekdays }, { Text("仅周一至周五") })
                        PriorityChooser(priority) { priority = it }
                        Text("每天安排一段连续时间，避开课程和定时待办，为未定时待办预留时间。未填时长按 30 分钟估算。优先级用于标记和排序，不挪动原日程。", style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    val (goal, plan) = pair
                    Text(goal.title + " · 剩余 " + (goal.total-goal.done) + goal.unit + " · " + plan.days.size + " 天")
                    if (plan.shortage > 0) Text("时间不足，还差 " + plan.shortage + goal.unit + "。请扩大可用时段、增加每日上限或调整目标。", color = MaterialTheme.colorScheme.error)
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(plan.days) { d ->
                            Card(Modifier.fillMaxWidth()) {
                                Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(d.date + "  " + d.time)
                                    Text(d.count.toString() + goal.unit + " · " + d.minutes + " 分钟", color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(::back, enabled = !busy) { Text(if (pair == null) "取消" else "调整") }
                    Button(::proceed, enabled = !busy && (pair == null || pair.second.shortage == 0)) {
                        Text(if (busy) "处理中…" else if (pair == null) "预览每日计划" else "确认加入日程")
                    }
                }
            }
        }
    }
}
