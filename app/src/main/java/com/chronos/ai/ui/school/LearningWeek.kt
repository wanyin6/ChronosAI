package com.chronos.ai.ui.school

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.chronos.ai.school.LearningSchoolSnapshot

/** Selecting a later date shows its workload without starting that lesson. */
@Composable
internal fun LearningWeek(goalId: String, snapshot: LearningSchoolSnapshot, preview: Boolean, onRemove: (com.chronos.ai.school.LearningDayItem) -> Unit) {
    val start = snapshot.weekStart
    val days = remember(start, snapshot.weekItems) {
        val grouped = snapshot.weekItems.groupBy { it.dateIso }
        List(7) { start.plusDays(it.toLong()).let { day -> day to grouped[day.toString()].orEmpty() } }
    }
    var selected by rememberSaveable(goalId, start.toString(), preview) {
        mutableIntStateOf(days.indexOfFirst { it.second.isNotEmpty() }.coerceAtLeast(0))
    }
    val (date, tasks) = days[selected]
    val totals = days.map { (_, rows) -> rows.sumOf { it.durationMinutes } }
    val peak = totals.max().coerceAtLeast(1)
    val palette = MaterialTheme.colorScheme
    val label = if (preview) "七天预览" else "本课未来七天"
    Text("$label · ${totals.sum()} 分钟", style = MaterialTheme.typography.titleSmall)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cell = ((maxWidth - 18.dp) / 7).coerceAtLeast(48.dp)
        Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            days.forEachIndexed { index, (day, _) ->
                val highlight = selected == index
                val minutes = totals[index]
                val name = if (index == 0) "今天" else "周" + "一二三四五六日"[day.dayOfWeek.value - 1]
                val ink = if (highlight) palette.onPrimaryContainer else palette.onSurfaceVariant
                Column(Modifier.widthIn(min = cell).clip(RoundedCornerShape(12.dp))
                    .background(if (highlight) palette.primaryContainer else palette.surface)
                    .selectable(highlight, role = Role.Tab) { selected = index }
                    .semantics { contentDescription = "${day.monthValue}月${day.dayOfMonth}日，$minutes 分钟" }
                    .padding(vertical = 7.dp, horizontal = 3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(name, color = ink, style = MaterialTheme.typography.labelMedium)
                    Box(Modifier.height(30.dp), contentAlignment = Alignment.BottomCenter) {
                        Box(Modifier.width(12.dp).height((2 + 24 * minutes / peak).dp)
                            .background(if (minutes > 0) palette.primary else palette.outlineVariant, RoundedCornerShape(4.dp)))
                    }
                    Text(if (minutes == 0) "休" else minutes.toString(), style = MaterialTheme.typography.labelLarge, color = ink)
                }
            }
        }
    }
    val summary = if (tasks.isEmpty()) "本课没有安排" else "${tasks.size} 项 · 约 ${totals[selected]} 分钟"
    Text("${date.monthValue} 月 ${date.dayOfMonth} 日 · $summary", style = MaterialTheme.typography.bodyMedium)
    var expanded by rememberSaveable(goalId, date.toString()) { mutableStateOf(false) }
    val names = remember(snapshot.units) { snapshot.units.associate { it.id to it.title } }
    tasks.take(if (expanded) tasks.size else 2).forEach { row ->
        val prefix = when {
            row.status == "COMPLETED" -> "已完成"
            row.kind == "REVIEW" -> "复习"
            row.status == "PARTIAL" -> "补漏"
            else -> "练习"
        }
        Text("$prefix · " + names[row.unitId].orEmpty() + "  " + row.quantifiableTarget,
            style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant)
        if (!preview && row.dateIso > snapshot.weekStart.toString() && row.kind == "NEW" && row.status == "PLANNED" && (row.completedCount ?: 0) == 0) {
            TextButton({ onRemove(row) }) { Text("移除这次安排") }
        }
    }
    if (tasks.size > 2) TextButton({ expanded = !expanded }) {
        Text(if (expanded) "收起" else "再看 ${tasks.size - 2} 项")
    }
    if (preview) Text("确认前不会占用学习时间。开课时将按当天的课表和待办再核算一次。",
        style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant)
}
