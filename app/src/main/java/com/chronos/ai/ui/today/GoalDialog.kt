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
fun GoalDialog(container: AppContainer, initial: String, close: () -> Unit) {
    val repo = container.scheduleRepository
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val initialHints = remember(initial) { goalHints(initial, LocalDate.now()) }
    var name by rememberSaveable { mutableStateOf(initial.take(180)) }
    var guided by rememberSaveable { mutableStateOf(true) }
    var level by rememberSaveable { mutableStateOf(initialHints.level ?: "一般") }
    var focus by rememberSaveable { mutableStateOf(initialHints.focus ?: "均衡") }
    val exam = name.contains("四级") || name.contains("cet4", true) || name.contains("cet-4", true)
    var unit by rememberSaveable { mutableStateOf("页") }
    var total by rememberSaveable { mutableStateOf("") }
    var done by rememberSaveable { mutableStateOf("0") }
    var minutes by rememberSaveable { mutableStateOf("3") }
    var daily by rememberSaveable { mutableStateOf(initialHints.daily ?: "60") }
    var due by rememberSaveable { mutableStateOf(initialHints.due.orEmpty()) }
    var start by rememberSaveable { mutableStateOf("19:00") }
    var end by rememberSaveable { mutableStateOf("22:00") }
    var weekdays by rememberSaveable { mutableStateOf(false) }
    var priority by rememberSaveable { mutableStateOf(if (exam) TaskPriority.HIGH else TaskPriority.NORMAL) }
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
                    require(due.isNotBlank()) { "还差目标日期。请填写日期或选下方的天数。" }
                    require(name.isNotBlank() && unit.isNotBlank()) { "请填写目标名称和单位" }
                    val strategy = if (!guided) "" else if (exam) "cet" else "guided"
                    val spec = GoalSpec(name.trim(), unit.trim(), if (guided) 1 else total.toInt(),
                        if (guided) 0 else done.toInt(), LocalDate.parse(due), LocalTime.parse(start), LocalTime.parse(end),
                        if (guided) 1 else minutes.toInt(), daily.toInt(), weekdays, priority, strategy, level, focus)
                        .let { if (strategy == "guided") it.copy(tracks = suggestExercises(container,it.title)) else it }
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
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(guided, { guided = true }, { Text("帮我拆解目标") })
                            FilterChip(!guided, { guided = false }, { Text("已有明确总量") })
                        }
                        if (guided) {
                            com.chronos.ai.ui.theme.Horizon("目标规划", "你想做到什么？", "先看建议，满意后再加入日程。")
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("准备英语四级","工作汇报","准备面试").forEach { title ->
                                    AssistChip({ name = title; priority = TaskPriority.HIGH }, { Text(title) })
                                }
                            }
                        }
                        Field("想实现的目标", name) { name = it }
                        val hints = remember(name) { goalHints(name, LocalDate.now()) }
                        if (guided && (hints.due!=null || hints.daily!=null || hints.focus!=null || hints.level!=null)) {
                            TextButton({
                                hints.due?.let { due=it }
                                hints.daily?.let { daily=it }
                                hints.level?.let { level=it }
                                hints.focus?.let { focus=it }
                            }) { Text("按描述填入 · " + listOfNotNull(hints.due,hints.daily?.plus(" 分钟"),hints.level,hints.focus).joinToString(" / ")) }
                        }
                        if (guided && exam) {
                            Text("目前基础 · 不确定可以先按一般安排")
                            Options(listOf("入门","一般","熟练"),level) { level = it }
                            Text("希望重点练什么？")
                            Options(listOf("均衡","词汇","听力","阅读","写译"),focus) { focus = it }
                        } else if (guided) {
                            Text("四级、工作汇报和面试内置练习路径。其他目标需要已下载的本地模型，不会发送到云端。",style=MaterialTheme.typography.bodySmall)
                        }
                        Field("考试或交付日期 YYYY-MM-DD", due) { due = it }
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(7L,30L,90L).forEach { n ->
                                AssistChip({ due = LocalDate.now().plusDays(n).toString() }, { Text(n.toString()+" 天后") })
                            }
                        }
                        if (!guided) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Field("总量", total, Modifier.weight(1f)) { total = it }
                            Field("已完成", done, Modifier.weight(1f)) { done = it }
                            Field("单位", unit, Modifier.weight(1f)) { unit = it }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Field("每单位分钟", minutes, Modifier.weight(1f)) { minutes = it }
                            }
                        } else {
                            Text("目标日留空，忙时减量，留出机动时间。")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Field("可开始时间", start, Modifier.weight(1f)) { start = it }
                            Field("最晚结束", end, Modifier.weight(1f)) { end = it }
                        }
                        Field("每天最多分钟", daily) { daily = it }
                        FilterChip(weekdays, { weekdays = !weekdays }, { Text("仅周一至周五") })
                        PriorityChooser(priority) { priority = it }
                        Text("每天安排一段连续时间，避开课程和定时待办，为未定时待办预留时间。未填时长按 30 分钟估算。优先级用于标记和排序，不挪动原日程。", style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    val (goal, plan) = pair
                    val groups = remember(plan) { plan.days.groupBy { it.date }.toList() }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item {
                            com.chronos.ai.ui.theme.Horizon("计划预览  /  " + groups.size + " 天", goal.title,
                                goal.due.toString() + " 前  ·  共 " + plan.days.sumOf { it.minutes } + " 分钟")
                            if (goal.strategy.isNotBlank()) {
                                val totals = plan.days.groupBy { it.exercise }.entries.joinToString("   ") { (e, rows) ->
                                    e!!.name + " " + rows.sumOf { it.count } + e.unit }
                                Text(totals, Modifier.padding(vertical=12.dp), style=MaterialTheme.typography.bodyMedium)
                                if (groups.size < 3 || (goal.strategy == "cet" && plan.days.none { it.exercise?.name=="限时阅读" }) ||
                                    (goal.strategy=="guided" && plan.days.map { it.phase }.distinct().size<3)) {
                                    Text("当前时间仅够部分练习，建议延长时段或增加可用天数。",color=MaterialTheme.colorScheme.error)
                                }
                            }
                            if (plan.shortage>0) Text("时间不足，还差 " + plan.shortage + goal.unit + "。请扩大可用时段、增加每日上限或调整目标。", color=MaterialTheme.colorScheme.error)
                        }
                        items(groups,key={it.first}) { (date,rows) ->
                            val minutes = rows.sumOf { it.minutes }
                            val day = LocalDate.parse(date)
                            Card(Modifier.fillMaxWidth(),shape=androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
                                colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)) {
                                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(9.dp)) {
                                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                                        Text(day.monthValue.toString()+" 月 "+day.dayOfMonth+" 日  周"+"一二三四五六日"[day.dayOfWeek.value-1],style=MaterialTheme.typography.titleMedium)
                                        Text(minutes.toString()+" / "+goal.dailyLimit+" 分钟",color=MaterialTheme.colorScheme.primary)
                                    }
                                    LinearProgressIndicator(progress={minutes.toFloat()/goal.dailyLimit},modifier=Modifier.fillMaxWidth())
                                    rows.forEach { d ->
                                        Text(d.time + "   " + (d.exercise?.name ?: goal.title) + "  " + d.count + (d.exercise?.unit ?: goal.unit),
                                            style=MaterialTheme.typography.titleSmall)
                                        d.exercise?.let { Text(d.phase+" · "+it.method,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant) }
                                    }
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
