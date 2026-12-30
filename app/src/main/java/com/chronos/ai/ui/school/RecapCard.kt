package com.chronos.ai.ui.school

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.chronos.ai.school.LearningRecap

@Composable
internal fun RecapCard(goalId: String, report: LearningRecap) {
    var expanded by rememberSaveable(goalId) { mutableStateOf(false) }
    var count by rememberSaveable(goalId) { mutableIntStateOf(3) }
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("近七天回顾", style = MaterialTheme.typography.titleMedium)
            val limit = if (report.checks.size == 30) "最近 30 次" else "共 ${report.checks.size} 次"
            Text("${report.studyDays} 天参加检验 · $limit · 通过 ${report.passes} 次")
            if (report.repairedUnits > 0) Text("${report.repairedUnits} 个单元补练后已通过。")
            if (report.needsPractice.isNotEmpty()) {
                Text("仍需补练 · " + report.needsPractice.joinToString("、", limit = 3), color = MaterialTheme.colorScheme.primary)
            }
            TextButton({ expanded = !expanded; count = 3 }) { Text(if (expanded) "收起检验记录" else "查看检验记录") }
            if (expanded) {
                report.checks.take(count).forEach { check ->
                    HorizontalDivider()
                    val result = if (check.passed) "通过" else "当次未通过"
                    Text("${check.day.monthValue} 月 ${check.day.dayOfMonth} 日 · ${check.title} · ${check.score} 分 · $result",
                        style = MaterialTheme.typography.titleSmall)
                    if (check.recall != null && check.transfer != null) {
                        Text("回忆 ${check.recall} · 迁移 ${check.transfer}" + (check.exercise?.let { " · 建议 $it" } ?: ""),
                            style = MaterialTheme.typography.labelLarge)
                    }
                    SelectionContainer { Text(check.feedback, style = MaterialTheme.typography.bodyMedium) }
                }
                if (count < report.checks.size) TextButton({ count += 3 }) { Text("查看更多记录") }
            }
        }
    }
}
