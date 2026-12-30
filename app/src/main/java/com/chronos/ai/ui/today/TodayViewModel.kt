package com.chronos.ai.ui.today

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.chronos.ai.data.local.entity.CourseEntity
import com.chronos.ai.data.local.entity.TaskEntity
import com.chronos.ai.data.local.entity.TaskPriority
import com.chronos.ai.data.local.entity.TaskStatus
import com.chronos.ai.data.local.entity.TaskType
import com.chronos.ai.data.repository.ScheduleRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * 今日时间轴融合项（课程 + 待办按时间顺序混排）
 */
sealed interface TimelineItem {
    val sortKey: String

    data class CourseItem(val course: CourseEntity) : TimelineItem {
        override val sortKey: String = course.startTime.trim().padStart(5, '0')
    }

    data class TaskItem(val task: TaskEntity) : TimelineItem {
        override val sortKey: String = task.scheduledTime?.trim()?.takeIf { it.isNotEmpty() }?.padStart(5, '0') ?: "99:99"
    }
}

internal val timelineOrder = compareBy<TimelineItem>(
    { it.sortKey },
    { (it as? TimelineItem.TaskItem)?.task?.status != TaskStatus.TODO },
    { -((it as? TimelineItem.TaskItem)?.task?.priority?.weight ?: 0) },
    { (it as? TimelineItem.TaskItem)?.task?.createdAt ?: 0L }
)

data class ProjectGroupSummary(
    val name: String,
    val total: Int,
    val done: Int,
    val todo: Int,
    val units: String = "",
    val weightedProgress: Float? = null
)

data class WeeklyReportSummary(
    val weekStartIso: String = "",
    val weekEndIso: String = "",
    val totalTasks: Int = 0,
    val completedTasks: Int = 0,
    val completionRate: Float = 0f,
    val topStreaks: List<Pair<String, Int>> = emptyList(),
    val projectGroups: List<ProjectGroupSummary> = emptyList()
)

data class TodayUiState(
    val selectedDate: LocalDate = LocalDate.now(),
    val weekNumber: Int = 1,
    val timelineItems: List<TimelineItem> = emptyList(),
    val totalTasks: Int = 0,
    val completedTasks: Int = 0,
    val upcomingDdlTasks: List<TaskEntity> = emptyList(),
    val habitStreaks: Map<String, Int> = emptyMap(),
    val projectGroups: List<ProjectGroupSummary> = emptyList(),
    val allTasks: List<TaskEntity> = emptyList(),
    val weeklyReport: WeeklyReportSummary = WeeklyReportSummary()
) {
    val progress: Float
        get() = if (totalTasks == 0) 0f else completedTasks.toFloat() / totalTasks.toFloat()
}

@OptIn(ExperimentalCoroutinesApi::class)
class TodayViewModel(
    private val scheduleRepository: ScheduleRepository
) : ViewModel() {

    private val selectedDateFlow = MutableStateFlow(LocalDate.now())

    val uiState: StateFlow<TodayUiState> = selectedDateFlow
        .flatMapLatest { date ->
            combine(
                scheduleRepository.observeDailySchedule(date.toString()),
                scheduleRepository.observeAllTasks()
            ) { snapshot, allTasks ->
                val merged = buildList {
                    snapshot.courses.forEach { add(TimelineItem.CourseItem(it)) }
                    snapshot.tasks.forEach { add(TimelineItem.TaskItem(it)) }
                }.sortedWith(
                    timelineOrder
                )

                val ddlList = allTasks
                    .filter { it.status == TaskStatus.TODO && it.deadline != null }
                    .sortedBy { it.deadline }

                val habitStreaks = computeHabitStreaks(allTasks, date)
                val projectGroups = allTasks
                    .filter { !it.projectGroup.isNullOrBlank() }
                    .groupBy { it.projectGroup!!.trim() }
                    .map { (name, items) ->
                        val summary = com.chronos.ai.data.repository.workSummary(items)
                        ProjectGroupSummary(
                            units = summary.text,
                            weightedProgress = summary.fraction,
                            name = name,
                            total = items.size,
                            done = items.count { it.status == TaskStatus.DONE },
                            todo = items.count { it.status == TaskStatus.TODO }
                        )
                    }
                    .sortedByDescending { it.todo }

                val today = LocalDate.now()
                val weekMonday = today.with(java.time.DayOfWeek.MONDAY)
                val weekSunday = weekMonday.plusDays(6)
                val weekStartIso = weekMonday.toString()
                val weekEndIso = weekSunday.toString()
                val weekTasks = allTasks.filter { it.scheduledDate in weekStartIso..weekEndIso }
                val weekDone = weekTasks.count { it.status == TaskStatus.DONE }
                val weekTotal = weekTasks.size
                val weeklyReport = WeeklyReportSummary(
                    weekStartIso = weekStartIso,
                    weekEndIso = weekEndIso,
                    totalTasks = weekTotal,
                    completedTasks = weekDone,
                    completionRate = if (weekTotal == 0) 0f else weekDone.toFloat() / weekTotal.toFloat(),
                    topStreaks = habitStreaks.entries
                        .sortedByDescending { it.value }
                        .take(5)
                        .map { it.key to it.value },
                    projectGroups = projectGroups
                )

                TodayUiState(
                    selectedDate = date,
                    weekNumber = snapshot.weekNumber,
                    timelineItems = merged,
                    totalTasks = snapshot.tasks.size,
                    completedTasks = snapshot.tasks.count { it.status == TaskStatus.DONE },
                    upcomingDdlTasks = ddlList,
                    habitStreaks = habitStreaks,
                    projectGroups = projectGroups,
                    allTasks = allTasks,
                    weeklyReport = weeklyReport
                )
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = TodayUiState()
        )

    fun shiftDate(days: Long) {
        selectedDateFlow.value = selectedDateFlow.value.plusDays(days)
    }

    fun jumpToToday() {
        selectedDateFlow.value = LocalDate.now()
    }

    fun jumpToDate(dateIso: String) {
        runCatching { LocalDate.parse(dateIso.trim()) }.getOrNull()?.let {
            selectedDateFlow.value = it
        }
    }

    fun createCourseReminder(
        course: CourseEntity,
        minutesBefore: Int,
        isStrong: Boolean
    ) {
        val date = selectedDateFlow.value
        val start = runCatching { LocalTime.parse(course.startTime) }.getOrNull() ?: return
        val triggerTime = start.minusMinutes(minutesBefore.toLong())
        val triggerMillis = date.atTime(triggerTime).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val timeLabel = String.format(java.util.Locale.ROOT, "%02d:%02d", triggerTime.hour, triggerTime.minute)
        viewModelScope.launch {
            scheduleRepository.createTasksWithAutoAlarm(
                listOf(
                    TaskEntity(
                        title = "课前提醒：${course.courseName}",
                        description = "${course.startTime}-${course.endTime} · ${course.location.ifBlank { "地点未填" }}",
                        taskType = TaskType.ONE_OFF,
                        scheduledDate = date.toString(),
                        scheduledTime = timeLabel,
                        priority = TaskPriority.HIGH,
                        alarmTime = triggerMillis,
                        isStrongAlarm = isStrong
                    )
                )
            )
        }
    }

    fun toggleTaskDone(taskId: Long) {
        viewModelScope.launch {
            scheduleRepository.toggleTaskDone(taskId)
        }
    }

    fun deleteTask(taskId: Long) {
        viewModelScope.launch {
            scheduleRepository.deleteTask(taskId)
        }
    }

    fun restoreTask(task: TaskEntity) {
        viewModelScope.launch {
            scheduleRepository.createTasksWithAutoAlarm(listOf(task.copy(id = 0L)))
        }
    }

    fun updateTaskDetails(
        taskId: Long,
        title: String,
        description: String,
        scheduledDate: String,
        scheduledTime: String?, priority: TaskPriority, duration: Int?
    ) {
        val cleanTitle = title.trim()
        if (cleanTitle.isBlank()) return
        val validDate = runCatching { LocalDate.parse(scheduledDate.trim()).toString() }
            .getOrDefault(selectedDateFlow.value.toString())
        val cleanTime = scheduledTime?.trim()?.takeIf { it.isNotBlank() }
        viewModelScope.launch {
            val existing = scheduleRepository.getTaskById(taskId) ?: return@launch
            scheduleRepository.updateTask(
                existing.copy(
                    title = cleanTitle,
                    priority = priority, priorityLocked = true, durationMinutes = duration,
                    description = description.trim(),
                    scheduledDate = validDate,
                    scheduledTime = cleanTime
                )
            )
        }
    }

    fun postponeTaskToTomorrow(taskId: Long) {
        viewModelScope.launch {
            val existing = scheduleRepository.getTaskById(taskId) ?: return@launch
            val currentDate = runCatching { LocalDate.parse(existing.scheduledDate) }
                .getOrElse { selectedDateFlow.value }
            val nextDate = currentDate.plusDays(1).toString()
            val shiftedAlarm = existing.alarmTime?.let { it + 24 * 60 * 60 * 1000L }
            scheduleRepository.updateTask(
                existing.copy(
                    scheduledDate = nextDate,
                    alarmTime = shiftedAlarm
                )
            )
        }
    }

    fun setTaskAlarm(taskId: Long, hour: Int, minute: Int, isStrong: Boolean) {
        viewModelScope.launch {
            val date = selectedDateFlow.value
            val triggerMillis = date.atTime(LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59)))
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()
            scheduleRepository.setTaskAlarm(taskId, triggerMillis, isStrong)
        }
    }

    fun clearTaskAlarm(taskId: Long) {
        viewModelScope.launch {
            val task = scheduleRepository.getTaskById(taskId) ?: return@launch
            scheduleRepository.updateTask(task.copy(alarmTime = null, isStrongAlarm = false))
        }
    }

    fun quickAddTask(title: String, time: String?, type: TaskType, priority: TaskPriority, duration: Int?) {
        if (title.isBlank()) return
        viewModelScope.launch {
            scheduleRepository.createTasksWithAutoAlarm(
                listOf(
                    TaskEntity(
                        title = title.trim(),
                        taskType = type,
                        priority = priority, priorityLocked = true, durationMinutes = duration,
                        scheduledDate = selectedDateFlow.value.toString(),
                        scheduledTime = time?.takeIf { it.isNotBlank() }
                    )
                )
            )
        }
    }

    fun deleteProjectGroup(groupName: String) {
        viewModelScope.launch {
            val targets = uiState.value.projectGroups.find { it.name == groupName } ?: return@launch
            if (targets.total == 0) return@launch
            val all = scheduleRepository.observeAllTasks().firstOrNull().orEmpty()
            all.filter { it.projectGroup?.trim() == groupName }.forEach { task ->
                scheduleRepository.deleteTask(task.id)
            }
        }
    }

    fun postponeProjectGroupByOneDay(groupName: String) {
        viewModelScope.launch {
            val all = scheduleRepository.observeAllTasks().firstOrNull().orEmpty()
            all.filter { it.projectGroup?.trim() == groupName && it.status == TaskStatus.TODO }.forEach { task ->
                val currentDate = runCatching { LocalDate.parse(task.scheduledDate) }.getOrElse { selectedDateFlow.value }
                val nextDate = currentDate.plusDays(1).toString()
                val shiftedAlarm = task.alarmTime?.let { it + 24 * 60 * 60 * 1000L }
                scheduleRepository.updateTask(
                    task.copy(
                        scheduledDate = nextDate,
                        alarmTime = shiftedAlarm
                    )
                )
            }
        }
    }

    private fun computeHabitStreaks(
        allTasks: List<TaskEntity>,
        referenceDate: LocalDate
    ): Map<String, Int> {
        val today = LocalDate.now()
        val anchor = if (referenceDate.isAfter(today)) today else referenceDate
        val doneDatesByTitle = allTasks
            .filter { it.taskType == TaskType.HABIT && it.status == TaskStatus.DONE }
            .groupBy { it.title.trim() }
            .mapValues { (_, tasks) ->
                tasks.mapNotNull { runCatching { LocalDate.parse(it.scheduledDate.trim()) }.getOrNull() }
                    .toSet()
            }
        return doneDatesByTitle.mapValues { (_, doneDates) ->
            var cursor = when {
                anchor in doneDates -> anchor
                anchor.minusDays(1) in doneDates -> anchor.minusDays(1)
                else -> return@mapValues 0
            }
            var streak = 0
            while (cursor in doneDates) {
                streak++
                cursor = cursor.minusDays(1)
            }
            streak
        }.filterValues { it > 0 }
    }

    class Factory(
        private val scheduleRepository: ScheduleRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return TodayViewModel(scheduleRepository) as T
        }
    }
}
