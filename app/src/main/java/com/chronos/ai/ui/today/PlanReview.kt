package com.chronos.ai.ui.today

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.room.withTransaction
import com.chronos.ai.data.local.entity.*
import com.chronos.ai.data.repository.*
import com.chronos.ai.di.AppContainer
import java.time.*
import kotlinx.coroutines.launch

private suspend fun ScheduleRepository.proposal(task: TaskEntity, completed: Int): CatchUp {
    val work = requireNotNull(task.work())
    val goal = work.remaining(task,completed)
    val now = LocalDateTime.now()
    val days = if (goal.due <= now.toLocalDate()) emptyList() else goalCalendar(goal)
    return catchUp(task, completed, days, now)
}

@Composable
fun PlanReview(container: AppContainer, all: List<TaskEntity>, date: LocalDate) {
    val pending = remember(all,date) { all.filter {
        it.planWork != null && it.status == TaskStatus.TODO && it.scheduledDate < date.toString()
    }.sortedByDescending { it.scheduledDate } }
    if (pending.isEmpty()) return
    var opened by remember { mutableStateOf(false) }
    TextButton({ opened = true }, Modifier.fillMaxWidth()) {
        Text("有 " + pending.size + " 项计划待核实  ·  做过但忘勾了？")
    }
    if (opened) ReviewDialog(container,pending) { opened=false }
}

@Composable
private fun ReviewDialog(container: AppContainer, pending: List<TaskEntity>, close: () -> Unit) {
    val repo = container.scheduleRepository
    val scope = rememberCoroutineScope()
    val group = pending.takeWhile { it.scheduledDate == pending.first().scheduledDate }
    var selected by remember { mutableStateOf<TaskEntity?>(null) }
    var amount by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<CatchUp?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun runOp(operation: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try { operation() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: IllegalArgumentException) { error = e.message.orEmpty() }
            catch (_: Exception) { error = "未保存，请关闭后重新查看当前计划。" }
            finally { busy = false }
        }
    }
    fun save(targets: List<TaskEntity>, decision: CatchUp? = null, reallocate: Boolean = false) = runOp {
        container.database.withTransaction {
            for (task in targets) {
                require(repo.getTaskById(task.id) == task) { "任务已经变化，请重新打开回顾。" }
                if (decision == null) {
                    repo.updateTask(task.copy(status = TaskStatus.DONE))
                } else {
                    if (reallocate) {
                        val latest = repo.proposal(task,decision.completed)
                        fun CatchUp.slots() = tasks.map { Triple(it.scheduledDate,it.scheduledTime,it.durationMinutes) }
                        require(latest.slots() == decision.slots()) { "空档已变化，请重新预览。" }
                        repo.createTasksWithAutoAlarm(latest.tasks)
                    }
                    val w = decision.work
                    val missed = if (reallocate) decision.shortage else w.amount-decision.completed
                    val note = "实际完成 " + decision.completed + "/" + w.amount + w.exercise.unit +
                        " · 已补排 " + (w.amount-decision.completed-missed) + " · 不再补 " + missed
                    repo.updateTask(task.copy(status=TaskStatus.MISSED, planWork=w.copy(completed=decision.completed,reviewedAt=System.currentTimeMillis()).encode(), description=note+"\n"+task.description))
                }
            }
        }
        close()
    }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("回顾 " + group.first().scheduledDate) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                val item = selected
                val result = preview
                if (item == null) {
                    Text("没有勾选也没关系。只核实这一天，其他日期和已完成的任务不会改变。")
                    group.forEach { t ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text(t.title, style=MaterialTheme.typography.titleMedium)
                                Text(t.projectGroup.orEmpty(),style=MaterialTheme.typography.labelSmall)
                                Row(Modifier.horizontalScroll(rememberScrollState())) {
                                    TextButton({ save(listOf(t)) },enabled=!busy) { Text("已做完") }
                                    TextButton({ selected=t; amount=""; error="" },enabled=!busy) { Text("只做了部分") }
                                    TextButton({ selected=t; amount="0"; error="" },enabled=!busy) { Text("没做") }
                                }
                            }
                        }
                    }
                } else {
                    Text(item.title)
                    val work = item.work()
                    if (work == null) Text("缺少原计划数据，请在今日手动编辑。")
                    else if (result == null) {
                        OutlinedTextField(amount,{ amount=it },singleLine=true, label={ Text("实际完成数量，没做填 0") })
                        val completed = amount.toIntOrNull()
                        if (completed == work.amount) {
                            Button({ save(listOf(item)) },enabled=!busy) { Text("补记完成") }
                        } else {
                            Button({ runOp { preview = repo.proposal(item,amount.toInt()) } },
                                enabled=!busy && completed != null && completed in 0 until work.amount) { Text("查看剩余安排") }
                        }
                    } else {
                        val w = result.work
                        Text("已完成 " + result.completed + w.exercise.unit + "，只处理余下 " + (w.amount-result.completed) + w.exercise.unit)
                        result.tasks.forEach { Text(it.scheduledDate+"  "+it.scheduledTime+"  "+it.title) }
                        if (result.shortage > 0) Text("截止前还有 " + result.shortage + w.exercise.unit + " 排不下。可暂缓决定，或放弃这部分。",color=MaterialTheme.colorScheme.error)
                        if (result.tasks.isNotEmpty()) Button({ save(listOf(item),result,true) },enabled=!busy) {
                            Text(if (result.shortage>0) "补排可用部分，放弃缺口" else "确认补排")
                        }
                        TextButton({ save(listOf(item),result) },enabled=!busy) { Text("只记实际进度，余量不补") }
                    }
                    TextButton({ if (preview!=null) preview=null else selected=null; error="" },enabled=!busy) { Text("返回") }
                }
                if (error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { if (selected==null) TextButton({ save(group) },enabled=!busy) { Text("这天都做完了") } },
        dismissButton = { TextButton(close,enabled=!busy) { Text("稍后再说") } }
    )
}
