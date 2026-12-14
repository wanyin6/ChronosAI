package com.chronos.ai.data.repository

import com.chronos.ai.data.local.dao.CourseDao
import com.chronos.ai.data.local.dao.TaskDao
import com.chronos.ai.data.local.datastore.AppPreferences
import com.chronos.ai.data.local.entity.CourseEntity
import com.chronos.ai.data.local.entity.TaskEntity
import com.chronos.ai.data.local.entity.TaskPriority
import com.chronos.ai.data.local.entity.TaskStatus
import com.chronos.ai.system.alarm.AlarmScheduler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * 某一天的课程 + 待办聚合视图（供今日待办页与 AI 查询共用）
 */
data class DailyScheduleSnapshot(
    val date: String,
    val dayOfWeek: Int,
    val weekNumber: Int,
    val courses: List<CourseEntity>,
    val tasks: List<TaskEntity>
)

/**
 * 课程表与待办任务统一仓库
 * 封装周次计算、DDL 自动闹钟绑定、任务状态流转与闹钟联动逻辑。
 */
class ScheduleRepository(
    private val courseDao: CourseDao,
    private val taskDao: TaskDao,
    private val appPreferences: AppPreferences,
    private val alarmScheduler: AlarmScheduler,
    private val onDataChanged: (() -> Unit)? = null
) {

    fun observeAllCourses(): Flow<List<CourseEntity>> = courseDao.observeAllCourses()

    fun observeTasksByDate(dateIso: String): Flow<List<TaskEntity>> = taskDao.observeTasksByDate(dateIso)

    fun observeAllTasks(): Flow<List<TaskEntity>> = taskDao.observeAllTasks()

    /**
     * 响应式监听指定日期的“今日课表 + 今日待办”聚合数据
     */
    fun observeDailySchedule(dateIso: String): Flow<DailyScheduleSnapshot> {
        val targetDate = parseDateSafely(dateIso)
        return combine(
            courseDao.observeAllCourses(),
            taskDao.observeTasksByDate(targetDate.toString()),
            appPreferences.configFlow
        ) { allCourses, tasks, config ->
            val weekNumber = calculateTeachingWeek(targetDate, config.semesterStartDate)
            val dayOfWeek = targetDate.dayOfWeek.value
            val dayCourses = allCourses
                .filter { it.dayOfWeek == dayOfWeek && it.isActiveInWeek(weekNumber) }
                .sortedBy { it.startTime }

            DailyScheduleSnapshot(
                date = targetDate.toString(),
                dayOfWeek = dayOfWeek,
                weekNumber = weekNumber,
                courses = dayCourses,
                tasks = tasks
            )
        }
    }

    /**
     * 查询日期区间内的每日课表与已有待办（供 AI 工具 get_schedule_and_tasks 调用）
     */
    suspend fun goalCalendar(goal: GoalSpec): List<DailyScheduleSnapshot> {
        val now = java.time.LocalDateTime.now()
        var date = now.toLocalDate()
        require(ChronoUnit.DAYS.between(date, goal.due) in 1L..366L) { "目标日期请选择明天至一年内" }
        val days = mutableListOf<DailyScheduleSnapshot>()
        while (date < goal.due) {
            val last = minOf(goal.due.minusDays(1), date.plusDays(30))
            days += getScheduleAndTasksInRange(date.toString(), last.toString())
            date = last.plusDays(1)
        }
        return days
    }

    suspend fun previewGoal(goal: GoalSpec): GoalPlan {
        val days = goalCalendar(goal)
        require(days.none { day -> day.tasks.any { it.projectGroup == goal.title && it.status == TaskStatus.TODO } }) {
            "已有同名未完成项目，请先查看项目或更换目标名称"
        }
        return GoalPlanner.plan(goal, days, java.time.LocalDateTime.now())
    }

    suspend fun getScheduleAndTasksInRange(
        startDateIso: String,
        endDateIso: String
    ): List<DailyScheduleSnapshot> {
        val start = parseDateSafely(startDateIso)
        val endRaw = parseDateSafely(endDateIso)
        // 防御性限制最多查 31 天，避免超长上下文撑爆 Token
        val end = if (ChronoUnit.DAYS.between(start, endRaw) > 31) start.plusDays(31) else endRaw
        if (end.isBefore(start)) return emptyList()

        val config = appPreferences.getConfig()
        val allCourses = courseDao.getAllCourses()
        val tasksByDate = taskDao.getTasksInRange(start.toString(), end.toString())
            .groupBy { it.scheduledDate }

        val snapshots = mutableListOf<DailyScheduleSnapshot>()
        var cursor = start
        while (!cursor.isAfter(end)) {
            val weekNumber = calculateTeachingWeek(cursor, config.semesterStartDate)
            val dow = cursor.dayOfWeek.value
            val coursesForDay = allCourses
                .filter { it.dayOfWeek == dow && it.isActiveInWeek(weekNumber) }
                .sortedBy { it.startTime }
            snapshots.add(
                DailyScheduleSnapshot(
                    date = cursor.toString(),
                    dayOfWeek = dow,
                    weekNumber = weekNumber,
                    courses = coursesForDay,
                    tasks = tasksByDate[cursor.toString()].orEmpty()
                )
            )
            cursor = cursor.plusDays(1)
        }
        return snapshots
    }

    /**
     * 批量创建任务，并自动为带有 DDL 的任务计算并挂载系统级闹钟
     */
    suspend fun createTasksWithAutoAlarm(rawTasks: List<TaskEntity>): List<TaskEntity> {
        val now = System.currentTimeMillis()
        val prepared = rawTasks.map { task ->
            val rawAlarm = task.alarmTime ?: task.deadline?.let { computeDefaultDdlAlarm(it, now) }
            val computedAlarm = if (rawAlarm != null) {
                val alarmDate = Instant.ofEpochMilli(rawAlarm).atZone(ZoneId.systemDefault()).toLocalDate()
                val earliestAllowed = getEarliestAllowedAlarmMillis(alarmDate)
                val isUrgentHardExam = task.alarmTime != null && task.deadline != null &&
                    (task.deadline - task.alarmTime) <= 2 * 60 * 60 * 1000L
                if (earliestAllowed != null && rawAlarm < earliestAllowed && !isUrgentHardExam) {
                    earliestAllowed
                } else {
                    rawAlarm
                }
            } else {
                null
            }
            val strongAlarm = task.isStrongAlarm || task.deadline != null || task.priority == TaskPriority.REDLINE
            task.copy(
                alarmTime = computedAlarm,
                isStrongAlarm = strongAlarm,
                createdAt = now,
                updatedAt = now
            )
        }

        val insertedIds = taskDao.insertAll(prepared)
        val savedTasks = prepared.zip(insertedIds).map { (task, id) -> task.copy(id = id) }

        // 挂载未来闹钟
        savedTasks.forEach { task ->
            if (task.status == TaskStatus.TODO && task.alarmTime != null && task.alarmTime > now) {
                alarmScheduler.scheduleAlarm(task)
            }
        }
        onDataChanged?.invoke()
        return savedTasks
    }

    /**
     * 更新任务（联动闹钟：若完成/作废则取消闹钟，若存在未来闹钟则重新挂载）
     */
    suspend fun updateTask(task: TaskEntity) {
        val updated = task.copy(updatedAt = System.currentTimeMillis())
        taskDao.update(updated)
        val now = System.currentTimeMillis()
        if (updated.status != TaskStatus.TODO || updated.alarmTime == null || updated.alarmTime <= now) {
            alarmScheduler.cancelAlarm(updated.id)
        } else {
            alarmScheduler.scheduleAlarm(updated)
        }
        onDataChanged?.invoke()
    }

    /**
     * 一键打卡 / 取消打卡
     */
    suspend fun completeFromAlarm(taskId: Long) {
        if (taskDao.completeIfPending(taskId, System.currentTimeMillis()) > 0) {
            alarmScheduler.cancelAlarm(taskId)
            onDataChanged?.invoke()
        }
    }

    suspend fun toggleTaskDone(taskId: Long) {
        val existing = taskDao.getTaskById(taskId) ?: return
        if (existing.status == TaskStatus.MISSED && existing.planWork != null) return
        val newStatus = if (existing.status == TaskStatus.DONE) TaskStatus.TODO else TaskStatus.DONE
        updateTask(existing.copy(status = newStatus))
    }

    /**
     * 删除任务并取消关联闹钟
     */
    suspend fun deleteTask(taskId: Long): Boolean {
        alarmScheduler.cancelAlarm(taskId)
        val deleted = taskDao.deleteById(taskId) > 0
        if (deleted) onDataChanged?.invoke()
        return deleted
    }

    /**
     * 单独绑定或更新任务闹钟（遵守“第一节课下课前/周末清晨不响闹钟”规则）
     */
    suspend fun setTaskAlarm(taskId: Long, triggerTimestamp: Long, isStrongAlarm: Boolean): TaskEntity? {
        val existing = taskDao.getTaskById(taskId) ?: return null
        val alarmDate = Instant.ofEpochMilli(triggerTimestamp).atZone(ZoneId.systemDefault()).toLocalDate()
        val earliestAllowed = getEarliestAllowedAlarmMillis(alarmDate)
        val isUrgentHardExam = existing.deadline != null && (existing.deadline - triggerTimestamp) <= 3 * 60 * 60 * 1000L
        val finalTrigger = if (earliestAllowed != null && triggerTimestamp < earliestAllowed && !isUrgentHardExam) {
            earliestAllowed
        } else {
            triggerTimestamp
        }
        val updated = existing.copy(
            alarmTime = finalTrigger,
            isStrongAlarm = isStrongAlarm,
            updatedAt = System.currentTimeMillis()
        )
        taskDao.update(updated)
        if (updated.status == TaskStatus.TODO && finalTrigger > System.currentTimeMillis()) {
            alarmScheduler.scheduleAlarm(updated)
        }
        return updated
    }

    /**
     * 计算指定日期允许响铃的最早时间戳：
     * - 有课日：当天第一节课的 endTime（如早八→09:40，早十→11:40）
     * - 无课日/周末：配置的 weekendEarliestAlarmTime（默认 11:00）
     */
    suspend fun getEarliestAllowedAlarmMillis(date: LocalDate): Long? {
        val config = appPreferences.getConfig()
        if (!config.noAlarmBeforeFirstClassEnd) return null
        val weekNumber = calculateTeachingWeek(date, config.semesterStartDate)
        val dayCourses = courseDao.getCoursesForDayAndWeek(date.dayOfWeek.value, weekNumber)
            .filter { it.isActiveInWeek(weekNumber) }
            .sortedBy { it.startTime }

        val timeStr = if (dayCourses.isNotEmpty()) {
            dayCourses.first().endTime
        } else {
            config.weekendEarliestAlarmTime
        }
        val localTime = runCatching { LocalTime.parse(timeStr) }.getOrElse { LocalTime.of(11, 0) }
        return date.atTime(localTime).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    suspend fun getTasksByIds(ids: List<Long>): List<TaskEntity> {
        if (ids.isEmpty()) return emptyList()
        return taskDao.getTasksByIds(ids)
    }

    suspend fun getTaskById(id: Long): TaskEntity? = taskDao.getTaskById(id)

    internal fun notifyRestored() { onDataChanged?.invoke() }

    suspend fun replaceAllCourses(courses: List<CourseEntity>): List<Long> {
        val ids = courseDao.replaceCourses(courses)
        onDataChanged?.invoke()
        return ids
    }

    suspend fun addCourse(course: CourseEntity): Long {
        val id = courseDao.insert(course)
        onDataChanged?.invoke()
        return id
    }

    suspend fun deleteCourse(courseId: Long) {
        courseDao.deleteById(courseId)
        onDataChanged?.invoke()
    }

    suspend fun getOverdueTodoTasks(todayDateIso: String): List<TaskEntity> =
        taskDao.getOverdueTodoTasks(todayDateIso)

    suspend fun getTodoTasksWithDeadline(): List<TaskEntity> =
        taskDao.getTodoTasksWithDeadline()

    /**
     * 计算指定日期所属的教学周次（从第 1 周起算）
     */
    fun calculateTeachingWeek(targetDate: LocalDate, semesterStartIso: String): Int {
        val start = parseDateSafely(semesterStartIso)
        val days = ChronoUnit.DAYS.between(start, targetDate)
        return if (days < 0) 1 else (days / 7).toInt() + 1
    }

    /**
     * 默认 DDL 闹钟计算规则：
     * - 默认在 DDL 当天早上 08:30 响铃；
     * - 若 DDL 时间早于当天 08:30，则改为 DDL 提前 1 小时；
     * - 若算出的时间已过当前时刻且 DDL 尚未过期，则退化为 DDL 前 15 分钟（或 1 分钟后兜底）。
     */
    fun computeDefaultDdlAlarm(deadlineMillis: Long, nowMillis: Long = System.currentTimeMillis()): Long? {
        if (deadlineMillis <= nowMillis) return null
        val zone = ZoneId.systemDefault()
        val ddlDateTime = Instant.ofEpochMilli(deadlineMillis).atZone(zone)
        val morningReminder = ddlDateTime.toLocalDate()
            .atTime(LocalTime.of(8, 30))
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

        val preferred = if (deadlineMillis > morningReminder) {
            morningReminder
        } else {
            deadlineMillis - 60 * 60 * 1000L
        }

        return when {
            preferred > nowMillis -> preferred
            deadlineMillis - 15 * 60 * 1000L > nowMillis -> deadlineMillis - 15 * 60 * 1000L
            else -> nowMillis + 60 * 1000L
        }
    }

    private fun parseDateSafely(dateIso: String): LocalDate {
        return runCatching { LocalDate.parse(dateIso.trim()) }.getOrElse { LocalDate.now() }
    }
}
