package com.chronos.ai.ui.today

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NextPlan
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chronos.ai.data.local.entity.CourseEntity
import com.chronos.ai.data.local.entity.TaskEntity
import com.chronos.ai.data.local.entity.TaskPriority
import com.chronos.ai.data.local.entity.TaskStatus
import com.chronos.ai.data.local.entity.TaskType
import com.chronos.ai.ui.theme.AmberHigh
import com.chronos.ai.ui.theme.CourseCardBgDark
import com.chronos.ai.ui.theme.CourseCardBgLight
import com.chronos.ai.ui.theme.RedlineColor
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodayScreen(viewModel: TodayViewModel, onPlan: () -> Unit) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showAddDialog by remember { mutableStateOf(false) }
    var showDdlDialog by remember { mutableStateOf(false) }
    var showProjectsDialog by remember { mutableStateOf(false) }
    var showSearchDialog by remember { mutableStateOf(false) }
    var showWeeklyReportDialog by remember { mutableStateOf(false) }
    var hideCompleted by remember { mutableStateOf(false) }
    var alarmTargetTask by remember { mutableStateOf<TaskEntity?>(null) }
    var editTargetTask by remember { mutableStateOf<TaskEntity?>(null) }
    var reminderTargetCourse by remember { mutableStateOf<CourseEntity?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val isSelectedToday = uiState.selectedDate == LocalDate.now()
    var nowTime by remember { mutableStateOf(LocalTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            nowTime = LocalTime.now()
        }
    }
    val nextUpcomingCourseId = remember(uiState.timelineItems, isSelectedToday, nowTime) {
        if (!isSelectedToday) null
        else uiState.timelineItems
            .filterIsInstance<TimelineItem.CourseItem>()
            .map { it.course }
            .firstOrNull { course ->
                val start = runCatching { LocalTime.parse(course.startTime) }.getOrNull()
                start != null && start.isAfter(nowTime)
            }?.id
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val isToday = uiState.selectedDate == LocalDate.now()
                    val dow = when (uiState.selectedDate.dayOfWeek) {
                        DayOfWeek.MONDAY -> "周一"
                        DayOfWeek.TUESDAY -> "周二"
                        DayOfWeek.WEDNESDAY -> "周三"
                        DayOfWeek.THURSDAY -> "周四"
                        DayOfWeek.FRIDAY -> "周五"
                        DayOfWeek.SATURDAY -> "周六"
                        DayOfWeek.SUNDAY -> "周日"
                    }
                    Column {
                        Text(
                            text = if (isToday) "今天 · $dow" else "${uiState.selectedDate.monthValue}/${uiState.selectedDate.dayOfMonth} $dow",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "第 ${uiState.weekNumber} 教学周（左右滑动切日期）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showSearchDialog = true }) {
                        Icon(Icons.Default.Search, contentDescription = "搜索待办")
                    }
                    if (uiState.projectGroups.isNotEmpty()) {
                        TextButton(
                            onClick = { showProjectsDialog = true },
                            contentPadding = PaddingValues(horizontal = 6.dp)
                        ) {
                            Text(
                                text = "项目(${uiState.projectGroups.size})",
                                color = MaterialTheme.colorScheme.secondary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    TextButton(
                        onClick = { showDdlDialog = true },
                        contentPadding = PaddingValues(horizontal = 6.dp)
                    ) {
                        val ddlCount = uiState.upcomingDdlTasks.size
                        Text(
                            text = if (ddlCount > 0) "截止($ddlCount)" else "截止",
                            color = if (ddlCount > 0) RedlineColor else MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    IconButton(onClick = { viewModel.shiftDate(-1) }) {
                        Icon(Icons.Default.ChevronLeft, contentDescription = "前一天")
                    }
                    if (uiState.selectedDate != LocalDate.now()) {
                        TextButton(onClick = { viewModel.jumpToToday() }) {
                            Text("回今天")
                        }
                    }
                    IconButton(onClick = { viewModel.shiftDate(1) }) {
                        Icon(Icons.Default.ChevronRight, contentDescription = "后一天")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            FloatingActionButton(onClick = { showAddDialog = true }) {
                Icon(Icons.Default.Add, contentDescription = "快速添加待办")
            }
        }
    ) { innerPadding ->
        var swipeAccum by remember { mutableFloatStateOf(0f) }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { swipeAccum = 0f },
                        onHorizontalDrag = { _, dragAmount -> swipeAccum += dragAmount },
                        onDragEnd = {
                            if (swipeAccum > 110f) {
                                viewModel.shiftDate(-1)
                            } else if (swipeAccum < -110f) {
                                viewModel.shiftDate(1)
                            }
                            swipeAccum = 0f
                        },
                        onDragCancel = { swipeAccum = 0f }
                    )
                }
        ) {
            androidx.compose.material3.FilledTonalButton(
                onClick = onPlan, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("＋  制定目标计划", fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                Text("按空闲时间分配  →", style = MaterialTheme.typography.labelMedium)
            }
            TodayProgressHeader(
                completed = uiState.completedTasks,
                total = uiState.totalTasks,
                progress = uiState.progress,
                hideCompleted = hideCompleted,
                onToggleHideCompleted = { hideCompleted = !hideCompleted },
                onOpenWeeklyReport = { showWeeklyReportDialog = true }
            )

            val visibleItems = remember(uiState.timelineItems, hideCompleted) {
                if (!hideCompleted) uiState.timelineItems
                else uiState.timelineItems.filterNot {
                    it is TimelineItem.TaskItem && it.task.status == TaskStatus.DONE
                }
            }

            if (visibleItems.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = if (hideCompleted && uiState.completedTasks > 0) "待办已完成，享受空闲时间吧" else "这一天还没有安排",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "点右下角 ＋ 记一件小事，或用「制定目标计划」把备考、阅读和工作分到每天。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 88.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(
                        items = visibleItems,
                        key = { item ->
                            when (item) {
                                is TimelineItem.CourseItem -> "course_${item.course.id}"
                                is TimelineItem.TaskItem -> "task_${item.task.id}"
                            }
                        }
                    ) { item ->
                        when (item) {
                            is TimelineItem.CourseItem -> CourseTimelineCard(
                                course = item.course,
                                isToday = isSelectedToday,
                                isNextUpcoming = item.course.id == nextUpcomingCourseId,
                                now = nowTime,
                                onClick = { reminderTargetCourse = item.course }
                            )
                            is TimelineItem.TaskItem -> TaskTimelineCard(
                                task = item.task,
                                habitStreakDays = if (item.task.taskType == TaskType.HABIT) {
                                    uiState.habitStreaks[item.task.title.trim()] ?: 0
                                } else 0,
                                onToggleDone = { viewModel.toggleTaskDone(item.task.id) },
                                onEditAlarm = { alarmTargetTask = item.task },
                                onEditTask = { editTargetTask = item.task },
                                onPostponeTomorrow = {
                                    viewModel.postponeTaskToTomorrow(item.task.id)
                                    scope.launch {
                                        snackbarHostState.showSnackbar("已将「${item.task.title}」顺延到明天")
                                    }
                                },
                                onDelete = {
                                    val snapshot = item.task
                                    viewModel.deleteTask(snapshot.id)
                                    scope.launch {
                                        snackbarHostState.currentSnackbarData?.dismiss()
                                        val res = snackbarHostState.showSnackbar(
                                            message = "已删除「${snapshot.title}」",
                                            actionLabel = "撤销",
                                            duration = SnackbarDuration.Short
                                        )
                                        if (res == SnackbarResult.ActionPerformed) {
                                            viewModel.restoreTask(snapshot)
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        QuickAddTaskDialog(
            onDismiss = { showAddDialog = false },
            onConfirm = { title, time, type, priority, duration ->
                viewModel.quickAddTask(title, time, type, priority, duration)
                showAddDialog = false
            }
        )
    }

    editTargetTask?.let { target ->
        EditTaskDialog(
            task = target,
            onDismiss = { editTargetTask = null },
            onSave = { title, desc, date, time, priority, duration ->
                viewModel.updateTaskDetails(target.id, title, desc, date, time, priority, duration)
                editTargetTask = null
            }
        )
    }

    alarmTargetTask?.let { target ->
        TaskAlarmDialog(
            task = target,
            onDismiss = { alarmTargetTask = null },
            onSave = { hour, minute, isStrong ->
                viewModel.setTaskAlarm(target.id, hour, minute, isStrong)
                alarmTargetTask = null
            },
            onClearAlarm = {
                viewModel.clearTaskAlarm(target.id)
                alarmTargetTask = null
            }
        )
    }

    reminderTargetCourse?.let { course ->
        CourseReminderDialog(
            course = course,
            onDismiss = { reminderTargetCourse = null },
            onConfirm = { minsBefore, isStrong ->
                viewModel.createCourseReminder(course, minsBefore, isStrong)
                reminderTargetCourse = null
                scope.launch {
                    snackbarHostState.showSnackbar("已为「${course.courseName}」设置课前 ${minsBefore} 分钟提醒")
                }
            }
        )
    }

    if (showDdlDialog) {
        AllDdlOverviewDialog(
            ddlTasks = uiState.upcomingDdlTasks,
            onDismiss = { showDdlDialog = false },
            onToggleDone = { viewModel.toggleTaskDone(it) },
            onJumpToDate = { dateIso ->
                viewModel.jumpToDate(dateIso)
                showDdlDialog = false
            }
        )
    }

    if (showProjectsDialog) {
        ProjectGroupsOverviewDialog(
            groups = uiState.projectGroups,
            onDismiss = { showProjectsDialog = false },
            onPostponeGroup = { groupName ->
                viewModel.postponeProjectGroupByOneDay(groupName)
                scope.launch {
                    snackbarHostState.showSnackbar("已将「$groupName」未完成任务整体顺延 1 天")
                }
            },
            onDeleteGroup = { groupName ->
                viewModel.deleteProjectGroup(groupName)
                scope.launch {
                    snackbarHostState.showSnackbar("已删除项目组「$groupName」全部任务")
                }
            }
        )
    }

    if (showSearchDialog) {
        GlobalTaskSearchDialog(
            allTasks = uiState.allTasks,
            onDismiss = { showSearchDialog = false },
            onSelectTask = { task ->
                viewModel.jumpToDate(task.scheduledDate)
                showSearchDialog = false
            }
        )
    }

    if (showWeeklyReportDialog) {
        WeeklyReportDialog(
            report = uiState.weeklyReport,
            onDismiss = { showWeeklyReportDialog = false }
        )
    }
}

@Composable
private fun TodayProgressHeader(
    completed: Int,
    total: Int,
    progress: Float,
    hideCompleted: Boolean,
    onToggleHideCompleted: () -> Unit,
    onOpenWeeklyReport: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (total == 0) "每日进度" else "还有 ${total - completed} 项",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = onOpenWeeklyReport,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(26.dp)
                    ) {
                        Text("周报", style = MaterialTheme.typography.labelSmall)
                    }
                    TextButton(
                        onClick = onToggleHideCompleted,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(26.dp)
                    ) {
                        Text(
                            text = if (hideCompleted) "显示全部" else "隐藏已完成",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "$completed / $total",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp),
                trackColor = MaterialTheme.colorScheme.surface
            )
        }
    }
}

@Composable
private fun CourseTimelineCard(
    course: CourseEntity,
    isToday: Boolean,
    isNextUpcoming: Boolean,
    now: LocalTime,
    onClick: () -> Unit
) {
    val bgColor = if (isSystemInDarkTheme()) CourseCardBgDark else CourseCardBgLight
    val start = runCatching { LocalTime.parse(course.startTime) }.getOrNull()
    val end = runCatching { LocalTime.parse(course.endTime) }.getOrNull()
    val isOngoing = isToday && start != null && end != null && !now.isBefore(start) && now.isBefore(end)
    val isFinished = isToday && end != null && !now.isBefore(end)
    val countdownText = if (isToday && isNextUpcoming && start != null) {
        val mins = Duration.between(now, start).toMinutes().coerceAtLeast(1)
        if (mins < 60) "距上课 ${mins}分钟" else "距上课 ${mins / 60}小时${mins % 60}分"
    } else null

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (isFinished) 0.65f else 1f)
            .clickable { onClick() },
        colors = CardDefaults.cardColors(containerColor = bgColor),
        border = if (isOngoing) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(56.dp)) {
                Text(
                    text = course.startTime,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = course.endTime,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.School,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = course.courseName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isOngoing) {
                        TagBadge(text = "上课中", color = MaterialTheme.colorScheme.primary)
                    } else if (countdownText != null) {
                        TagBadge(text = countdownText, color = MaterialTheme.colorScheme.secondary)
                    }
                }
                if (course.location.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.LocationOn,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = course.location,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskTimelineCard(
    task: TaskEntity,
    habitStreakDays: Int = 0,
    onToggleDone: () -> Unit,
    onEditAlarm: () -> Unit,
    onEditTask: () -> Unit,
    onPostponeTomorrow: () -> Unit,
    onDelete: () -> Unit
) {
    val isDone = task.status == TaskStatus.DONE
    val isMissed = task.status == TaskStatus.MISSED
    val isRedline = task.priority == TaskPriority.REDLINE && !isDone
    var expanded by remember(task.id) { mutableStateOf(false) }
    var hasOverflow by remember(task.id, task.description) { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded },
        colors = CardDefaults.cardColors(
            containerColor = if (isRedline) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
            else MaterialTheme.colorScheme.surface
        ),
        border = if (isRedline) BorderStroke(1.2.dp, RedlineColor) else null,
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onToggleDone,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = if (isDone) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                    contentDescription = "完成打卡",
                    tint = when {
                        isDone -> MaterialTheme.colorScheme.secondary
                        isRedline -> RedlineColor
                        task.priority == TaskPriority.HIGH -> AmberHigh
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(24.dp)
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isRedline) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = "DDL红线",
                            tint = RedlineColor,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        text = task.title,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        textDecoration = if (isDone || isMissed) TextDecoration.LineThrough else TextDecoration.None,
                        color = if (isDone || isMissed) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onSurface
                    )
                }

                if (task.description.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = task.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (expanded) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { layoutResult ->
                            if (!expanded) {
                                hasOverflow = layoutResult.hasVisualOverflow
                            }
                        }
                    )
                    if (hasOverflow || expanded) {
                        Text(
                            text = if (expanded) "收起" else "展开全文",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    TagBadge(task.priority.label(), when (task.priority) {
                        TaskPriority.REDLINE -> RedlineColor
                        TaskPriority.HIGH -> AmberHigh
                        else -> MaterialTheme.colorScheme.secondary
                    })
                    task.durationMinutes?.let { TagBadge("$it 分钟", MaterialTheme.colorScheme.secondary) }
                    TagBadge(
                        text = when (task.taskType) {
                            TaskType.HABIT -> "打卡"
                            TaskType.PROJECT -> task.projectGroup?.take(8) ?: "项目"
                            TaskType.ONE_OFF -> "待办"
                        },
                        color = MaterialTheme.colorScheme.primary
                    )

                    if (task.taskType == TaskType.HABIT && habitStreakDays > 0) {
                        TagBadge(
                            text = "🔥 连签 ${habitStreakDays} 天",
                            color = AmberHigh
                        )
                    }

                    if (!task.scheduledTime.isNullOrBlank()) {
                        TagBadge(text = task.scheduledTime, color = MaterialTheme.colorScheme.secondary)
                    } else {
                        TagBadge(text = "今日随时", color = MaterialTheme.colorScheme.secondary)
                    }

                    if (isMissed) {
                        TagBadge(text = "已作废", color = Color.Gray)
                    }

                    task.deadline?.let { ddl ->
                        TagBadge(
                            text = formatDdlCountdown(ddl),
                            color = if (isRedline) RedlineColor else AmberHigh
                        )
                    }

                    task.alarmTime?.let { alarm ->
                        val fmt = DateTimeFormatter.ofPattern("HH:mm")
                        val timeText = Instant.ofEpochMilli(alarm).atZone(ZoneId.systemDefault()).format(fmt)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Alarm,
                                contentDescription = "闹钟",
                                tint = if (task.isStrongAlarm) RedlineColor else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(2.dp))
                            Text(
                                text = timeText,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (task.isStrongAlarm) RedlineColor else MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                if (expanded) {
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = onEditTask,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("编辑", style = MaterialTheme.typography.labelSmall)
                        }
                        if (task.status == TaskStatus.TODO) {
                            TextButton(
                                onClick = onPostponeTomorrow,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.NextPlan, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("移到明天", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
            IconButton(onClick = onEditAlarm, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Default.Alarm,
                    contentDescription = "设置闹钟",
                    tint = if (task.alarmTime != null) {
                        if (task.isStrongAlarm) RedlineColor else MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    },
                    modifier = Modifier.size(18.dp)
                )
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = "删除",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun TagBadge(text: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.12f),
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = text,
            color = color,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

private fun formatDdlCountdown(deadlineMillis: Long): String {
    val diffHours = (deadlineMillis - System.currentTimeMillis()) / (1000 * 60 * 60)
    return when {
        diffHours < 0 -> "已超期 ${abs(diffHours)}h"
        diffHours < 24 -> "DDL 剩 ${diffHours}h"
        else -> "DDL 剩 ${diffHours / 24}天"
    }
}

@Composable
private fun QuickAddTaskDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, String?, TaskType, TaskPriority, Int?) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var time by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf(TaskType.ONE_OFF) }

    var priority by remember { mutableStateOf(TaskPriority.NORMAL) }
    var duration by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("快速添加待办") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("任务标题") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = time,
                    onValueChange = { time = it },
                    label = { Text("计划时间（可选，如 19:30）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        TaskType.ONE_OFF to "一次性",
                        TaskType.HABIT to "打卡",
                        TaskType.PROJECT to "项目"
                    ).forEach { (type, label) ->
                        FilterChip(
                            selected = selectedType == type,
                            onClick = { selectedType = type },
                            label = { Text(label) }
                        )
                    }
                }
                PriorityChooser(priority) { priority = it }
                OutlinedTextField(duration, { duration = it }, label = { Text("预计分钟数（留空按 30 分钟排期）") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(title, time, selectedType, priority, duration.toIntOrNull()) },
                enabled = title.isNotBlank() && (duration.isBlank() || (duration.toIntOrNull() ?: 0) in 1..1440) && (time.isBlank() || runCatching { java.time.LocalTime.parse(time) }.isSuccess)
            ) {
                Text("添加")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun EditTaskDialog(
    task: TaskEntity,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String?, TaskPriority, Int?) -> Unit
) {
    var title by remember(task.id) { mutableStateOf(task.title) }
    var description by remember(task.id) { mutableStateOf(task.description) }
    var date by remember(task.id) { mutableStateOf(task.scheduledDate) }
    var time by remember(task.id) { mutableStateOf(task.scheduledTime.orEmpty()) }

    var priority by remember { mutableStateOf(task.priority) }
    var duration by remember { mutableStateOf(task.durationMinutes?.toString().orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑待办") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("标题") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("完成标准 / 备注") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = date,
                        onValueChange = { date = it },
                        label = { Text("日期 YYYY-MM-DD") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = time,
                        onValueChange = { time = it },
                        label = { Text("时间 HH:mm(可空)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                PriorityChooser(priority) { priority = it }
                OutlinedTextField(duration, { duration = it }, label = { Text("预计分钟数（留空按 30 分钟排期）") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(title, description, date, time.takeIf { it.isNotBlank() }, priority, duration.toIntOrNull()) },
                enabled = title.isNotBlank() && (duration.isBlank() || (duration.toIntOrNull() ?: 0) in 1..1440) && (time.isBlank() || runCatching { java.time.LocalTime.parse(time) }.isSuccess)
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun TaskAlarmDialog(
    task: TaskEntity,
    onDismiss: () -> Unit,
    onSave: (Int, Int, Boolean) -> Unit,
    onClearAlarm: () -> Unit
) {
    val initialTime = task.alarmTime?.let {
        Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalTime()
    }
    var timeText by remember(task.id) {
        mutableStateOf(
            if (initialTime != null) String.format("%02d:%02d", initialTime.hour, initialTime.minute)
            else "14:30"
        )
    }
    var isStrong by remember(task.id) { mutableStateOf(task.isStrongAlarm) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("设置任务闹钟") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(task.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = timeText,
                    onValueChange = { timeText = it },
                    label = { Text("提醒时间 (HH:mm，如 14:30)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("锁屏全屏强提醒", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = isStrong, onCheckedChange = { isStrong = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val parts = timeText.trim().split(":")
                val h = parts.getOrNull(0)?.toIntOrNull() ?: 14
                val m = parts.getOrNull(1)?.toIntOrNull() ?: 30
                onSave(h, m, isStrong)
            }) { Text("保存闹钟") }
        },
        dismissButton = {
            Row {
                if (task.alarmTime != null) {
                    TextButton(onClick = onClearAlarm) {
                        Text("取消闹钟", color = RedlineColor)
                    }
                }
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
        }
    )
}

@Composable
private fun CourseReminderDialog(
    course: CourseEntity,
    onDismiss: () -> Unit,
    onConfirm: (Int, Boolean) -> Unit
) {
    var selectedMins by remember { mutableStateOf(15) }
    var isStrong by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("设置课前提醒") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "${course.courseName} (${course.startTime}-${course.endTime})",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                if (course.location.isNotBlank()) {
                    Text(
                        text = "地点：${course.location}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(15, 30, 45).forEach { mins ->
                        FilterChip(
                            selected = selectedMins == mins,
                            onClick = { selectedMins = mins },
                            label = { Text("提前 ${mins} 分钟") }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("锁屏全屏强提醒", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = isStrong, onCheckedChange = { isStrong = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(selectedMins, isStrong) }) {
                Text("生成提醒闹钟")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun AllDdlOverviewDialog(
    ddlTasks: List<TaskEntity>,
    onDismiss: () -> Unit,
    onToggleDone: (Long) -> Unit,
    onJumpToDate: (String) -> Unit
) {
    val fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("全部未完成 DDL (${ddlTasks.size})") },
        text = {
            if (ddlTasks.isEmpty()) {
                Text(
                    text = "当前没有任何待提交的 DDL，轻松一下~",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(
                    modifier = Modifier.height(300.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(ddlTasks, key = { it.id }) { task ->
                        val ddlStr = task.deadline?.let {
                            Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(fmt)
                        }.orEmpty()
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onJumpToDate(task.scheduledDate) },
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            ),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = { onToggleDone(task.id) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.RadioButtonUnchecked,
                                        contentDescription = "完成",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Spacer(Modifier.width(6.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = task.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "截止 $ddlStr · 排期 ${task.scheduledDate}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                task.deadline?.let { d ->
                                    TagBadge(
                                        text = formatDdlCountdown(d),
                                        color = if (task.priority == TaskPriority.REDLINE) RedlineColor else AmberHigh
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@Composable
private fun ProjectGroupsOverviewDialog(
    groups: List<ProjectGroupSummary>,
    onDismiss: () -> Unit,
    onPostponeGroup: (String) -> Unit,
    onDeleteGroup: (String) -> Unit
) {
    var pendingDeleteGroup by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("项目组批量管理 (${groups.size})") },
        text = {
            if (groups.isEmpty()) {
                Text(
                    text = "当前没有归属项目组的任务",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(
                    modifier = Modifier.height(320.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(groups, key = { it.name }) { group ->
                        val progress = if (group.total == 0) 0f else group.done.toFloat() / group.total.toFloat()
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = group.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${group.done}/${group.total} 完成",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    if (group.todo > 0) {
                                        TextButton(
                                            onClick = { onPostponeGroup(group.name) },
                                            contentPadding = PaddingValues(horizontal = 8.dp)
                                        ) {
                                            Text("未完成顺延1天", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                    TextButton(
                                        onClick = { pendingDeleteGroup = group.name },
                                        contentPadding = PaddingValues(horizontal = 8.dp)
                                    ) {
                                        Text(
                                            text = "删除整组",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )

    pendingDeleteGroup?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteGroup = null },
            title = { Text("确认删除整组任务？") },
            text = { Text("将删除「$target」下的全部待办并取消关联闹钟，此操作不可撤销。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteGroup(target)
                        pendingDeleteGroup = null
                    }
                ) {
                    Text("确认删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteGroup = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun GlobalTaskSearchDialog(
    allTasks: List<TaskEntity>,
    onDismiss: () -> Unit,
    onSelectTask: (TaskEntity) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val matched = remember(allTasks, query) {
        val q = query.trim()
        val list = if (q.isBlank()) {
            allTasks.filter { it.status == TaskStatus.TODO }
        } else {
            allTasks.filter {
                it.title.contains(q, ignoreCase = true) ||
                    it.description.contains(q, ignoreCase = true) ||
                    (it.projectGroup?.contains(q, ignoreCase = true) == true)
            }
        }
        list.sortedBy { it.scheduledDate }.take(40)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("全局搜索待办 (${matched.size})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("搜索标题、备注或项目组") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (matched.isEmpty()) {
                    Text(
                        text = "未找到匹配的任务",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.height(280.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(matched, key = { it.id }) { task ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectTask(task) },
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                ),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(
                                        text = task.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textDecoration = if (task.status == TaskStatus.DONE) TextDecoration.LineThrough else TextDecoration.None
                                    )
                                    val timeStr = task.scheduledTime?.takeIf { it.isNotBlank() }?.let { " $it" } ?: ""
                                    val groupStr = task.projectGroup?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
                                    Text(
                                        text = "${task.scheduledDate}$timeStr$groupStr · ${task.status.name}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@Composable
private fun WeeklyReportDialog(
    report: WeeklyReportSummary,
    onDismiss: () -> Unit
) {
    val pct = (report.completionRate * 100).toInt()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("本周总结与习惯周报") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "统计周期：${report.weekStartIso} ~ ${report.weekEndIso}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("本周任务完成率", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = "$pct% (${report.completedTasks}/${report.totalTasks})",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        LinearProgressIndicator(
                            progress = { report.completionRate },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                        )
                    }
                }

                if (report.topStreaks.isNotEmpty()) {
                    Text("🔥 连续打卡习惯榜", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                    report.topStreaks.forEach { (title, days) ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "连签 $days 天",
                                style = MaterialTheme.typography.labelSmall,
                                color = AmberHigh,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                if (report.projectGroups.isNotEmpty()) {
                    Text("📁 项目组进度", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                    report.projectGroups.take(4).forEach { g ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = g.name,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${g.done}/${g.total}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}
