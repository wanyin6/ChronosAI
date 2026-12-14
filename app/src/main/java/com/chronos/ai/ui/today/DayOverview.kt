package com.chronos.ai.ui.today

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.chronos.ai.data.local.entity.TaskStatus
import com.chronos.ai.ui.theme.Horizon
import java.time.*

@Composable
internal fun WeekRail(state: TodayUiState, choose: (String) -> Unit) {
    val d = state.selectedDate
    val monday = d.minusDays(d.dayOfWeek.value - 1L)
    val dates = remember(state.allTasks) { state.allTasks.filter { it.status==TaskStatus.TODO }.map { it.scheduledDate }.toSet() }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
        repeat(7) { i ->
            val day = monday.plusDays(i.toLong())
            val active = d==day
            val fg = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
            Column(Modifier.weight(1f).clip(RoundedCornerShape(18.dp))
                .background(if(active) MaterialTheme.colorScheme.primary else if(day==LocalDate.now()) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                .clickable { choose(day.toString()) }.padding(vertical=8.dp), horizontalAlignment=Alignment.CenterHorizontally) {
                Text("一二三四五六日"[i].toString(),color=fg.copy(alpha=.8f),style=MaterialTheme.typography.labelSmall)
                Text(day.dayOfMonth.toString(),color=fg,fontSize=17.sp,fontWeight=FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Box(Modifier.size(5.dp).background(if(day.toString() in dates) fg else Color.Transparent,CircleShape))
            }
        }
    }
}

@Composable
internal fun DayOverview(state: TodayUiState, now: LocalTime, plan: () -> Unit, projects: () -> Unit) {
    val day = state.selectedDate
    val today = day == LocalDate.now()
    val tasks = state.timelineItems.filterIsInstance<TimelineItem.TaskItem>().map { it.task }.filter { it.status == TaskStatus.TODO }
    val key = tasks.maxByOrNull { it.priority.weight }
    val next = state.timelineItems.firstOrNull {
        it.sortKey != "99:99" && (!today || it.sortKey >= now.toString().take(5)) &&
            (it !is TimelineItem.TaskItem || it.task.status == TaskStatus.TODO)
    }
    val nextTitle = when(next) {
        is TimelineItem.CourseItem -> next.course.courseName
        is TimelineItem.TaskItem -> next.task.title
        else -> null
    }
    val focus = if (key!=null && key.priority.weight>=3) key.title else nextTitle ?: key?.title
    val subtitle = if (next!=null && nextTitle!=focus) "接下来  " + next.sortKey + "  " + nextTitle
        else if (tasks.isNotEmpty()) "还有 " + tasks.size + " 项待办  ·  已完成 " + state.completedTasks + " 项"
        else if (state.totalTasks > 0) "已完成全部 " + state.completedTasks + " 项待办"
        else "留点时间给自己，也可以安排一个新目标。"
    val tag = when {
        focus == null -> if (today) "今天" else day.monthValue.toString()+" 月 "+day.dayOfMonth+" 日"
        nextTitle == focus -> "下一项  /  " + next?.sortKey.orEmpty()
        else -> "优先处理" + (key?.scheduledTime?.let { "  /  "+it } ?: "")
    }
    Horizon(tag, focus ?: if(state.totalTasks>0) "待办都完成了" else "这一天，慢慢来", subtitle, today && (now.hour>=18 || now.hour<6))
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Surface(onClick=plan, modifier=Modifier.weight(1f),shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.primaryContainer) {
            Column(Modifier.padding(16.dp)) {
                Text("制定目标   ↗",fontWeight=FontWeight.Bold)
                Text("从想法到每天的计划",style=MaterialTheme.typography.bodySmall)
            }
        }
        Surface(onClick=projects,modifier=Modifier.weight(1f),shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.secondaryContainer) {
            Column(Modifier.padding(16.dp)) {
                Text("我的项目   ↗",fontWeight=FontWeight.Bold)
                Text(state.projectGroups.count { it.todo > 0 }.toString()+" 个进行中",style=MaterialTheme.typography.bodySmall)
            }
        }
    }
}
