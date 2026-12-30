package com.chronos.ai.ui.school

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.chronos.ai.school.LearningGoal
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

@Composable
internal fun GoalPaceEditor(goal: LearningGoal, enabled: Boolean, save: (Int, LocalDate?) -> Unit) {
    val context = LocalContext.current
    val names = listOf("有空再学", "较低", "普通", "重要", "最高")
    var open by rememberSaveable(goal.id) { mutableStateOf(false) }
    var priority by rememberSaveable(goal.id) { mutableIntStateOf(goal.priority) }
    var date by rememberSaveable(goal.id) { mutableStateOf(goal.targetDate) }
    TextButton(onClick = { priority = goal.priority; date = goal.targetDate; open = true }, enabled = enabled) {
        Text("优先级 · ${names[goal.priority]}    调整优先级与期限")
    }
    if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text("调整学习节奏") }, text = {
        Column {
            Text(goal.title, style = MaterialTheme.typography.titleMedium)
            Text("优先级 · ${names[priority]}")
            Slider(priority.toFloat(), { priority = it.roundToInt() }, valueRange = 0f..4f, steps = 3)
            Text("临近期限的任务优先，同期限按优先级安排。复习和已开始的任务会保留。")
            Row(Modifier.fillMaxWidth()) {
                TextButton({
                    val today = LocalDate.now()
                    val chosen = date?.let(LocalDate::parse)?.coerceIn(today, today.plusDays(730)) ?: today.plusDays(60)
                    DatePickerDialog(context, { _, y, m, d -> date = LocalDate.of(y, m + 1, d).toString() },
                        chosen.year, chosen.monthValue - 1, chosen.dayOfMonth).apply {
                        datePicker.minDate = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                        datePicker.maxDate = today.plusDays(730).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    }.show()
                }) { Text(date ?: "选择期限") }
                TextButton({ date = null }) { Text("不设期限") }
            }
            Text("没有期限时，先安排接下来两个月的任务。", style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton(onClick = { open = false; save(priority, date?.let(LocalDate::parse)) }) { Text("保存并核算") } },
        dismissButton = { TextButton({ open = false }) { Text("取消") } })
}
