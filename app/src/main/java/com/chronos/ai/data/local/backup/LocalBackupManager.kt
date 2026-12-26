package com.chronos.ai.data.local.backup

import androidx.room.withTransaction
import kotlinx.serialization.json.jsonObject
import com.chronos.ai.data.local.dao.ChatMessageDao
import com.chronos.ai.data.local.dao.CourseDao
import com.chronos.ai.data.local.dao.TaskDao
import com.chronos.ai.data.local.entity.ChatMessageEntity
import com.chronos.ai.data.local.entity.CourseEntity
import com.chronos.ai.data.local.entity.TaskEntity
import com.chronos.ai.data.remote.OpenAiClientFactory
import com.chronos.ai.data.repository.ScheduleRepository
import com.chronos.ai.system.alarm.AlarmScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.time.LocalDate
import java.time.LocalTime

@Serializable
data class ChronosBackupPayload(
    val version: Int = 1,
    val exportedAt: Long = System.currentTimeMillis(),
    val courses: List<CourseEntity> = emptyList(),
    val tasks: List<TaskEntity> = emptyList(),
    val chatMessages: List<ChatMessageEntity> = emptyList()
)

/**
 * 本地数据 JSON 一键备份与恢复管理器（严格排除 API Key、Cookie、教务账号密码等敏感凭据）
 */
object LocalBackupValidation {
    const val MAX_BACKUP_CHARS = 45_000_000
    const val MAX_COURSES = 20_000
    const val MAX_TASKS = 100_000
    const val MAX_CHATS = 200_000

    fun validate(payload: ChronosBackupPayload) {
        require(payload.courses.size <= MAX_COURSES && payload.tasks.size <= MAX_TASKS && payload.chatMessages.size <= MAX_CHATS) {
            "备份记录数量超出安全上限"
        }
        require(payload.chatMessages.sumOf { (it.content?.length ?: 0) + (it.toolCallsJson?.length ?: 0) } <= 40_000_000) {
            "备份对话内容过大，无法恢复"
        }
        for (ids in listOf(payload.courses.map { it.id }, payload.tasks.map { it.id }, payload.chatMessages.map { it.id })) {
            require(ids.all { it > 0 } && ids.distinct().size == ids.size) { "备份记录编号无效" }
        }
        payload.courses.forEach { course ->
            require(course.courseName.isNotBlank() && course.courseName.length <= 200) { "备份课程数据无效" }
            require(course.dayOfWeek in 1..7 && course.startWeek in 1..80 && course.endWeek in course.startWeek..80) {
                "备份课程周次或星期无效"
            }
            require(runCatching { LocalTime.parse(course.startTime) }.isSuccess &&
                runCatching { LocalTime.parse(course.endTime) }.isSuccess) { "备份课程时间无效" }
            require(course.weekType in 0..2) { "备份课程单双周标记无效" }
        }
        payload.tasks.forEach { task ->
            require(task.title.isNotBlank() && task.title.length <= 500) { "备份任务标题无效" }
            require(runCatching { LocalDate.parse(task.scheduledDate) }.isSuccess) { "备份任务日期无效" }
            task.scheduledTime?.takeIf { it.isNotBlank() }?.let { time ->
                require(runCatching { LocalTime.parse(time) }.isSuccess) { "备份任务时间无效" }
            }
            require((task.durationMinutes ?: 1) in 1..1_440) { "备份任务时长无效" }
        }
        payload.chatMessages.forEach { message ->
            require(message.role in setOf("user", "assistant", "tool", "system")) { "备份对话角色无效" }
            require((message.content?.length ?: 0) <= 2_000_000) { "单条备份对话过长" }
        }
    }
}

class LocalBackupManager(
    private val database: com.chronos.ai.data.local.ChronosDatabase,
    private val courseDao: CourseDao,
    private val taskDao: TaskDao,
    private val chatMessageDao: ChatMessageDao,
    private val scheduleRepository: ScheduleRepository,
    private val alarmScheduler: AlarmScheduler
) {
    private val json = OpenAiClientFactory.json

    suspend fun exportBackupJson(): String = withContext(Dispatchers.IO) {
        val payload = database.withTransaction { ChronosBackupPayload(
            version = 1,
            exportedAt = System.currentTimeMillis(),
            courses = courseDao.getAllCourses(),
            tasks = taskDao.getAllTasks(),
            chatMessages = chatMessageDao.getAllMessages()
        ) }
        json.encodeToString(payload).also { raw ->
            require(raw.length <= LocalBackupValidation.MAX_BACKUP_CHARS) {
                "当前数据超过 45 MB 备份上限，未导出；请先清理过长的聊天记录"
            }
        }
    }

    suspend fun importBackupJson(rawJson: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(rawJson.length <= LocalBackupValidation.MAX_BACKUP_CHARS) { "备份文件超过 45 MB 安全上限" }
            val root = json.parseToJsonElement(rawJson).jsonObject
            require(root.keys.containsAll(listOf("version", "courses", "tasks", "chatMessages"))) {
                "缺少备份字段，未更改本地数据"
            }
            val payload = json.decodeFromJsonElement(ChronosBackupPayload.serializer(), root)
            require(payload.version == 1) { "备份版本不兼容" }
            val normalizedCourses = payload.courses
            val normalizedTasks = payload.tasks
            val normalizedChats = payload.chatMessages
            val validatedPayload = ChronosBackupPayload(
                version = payload.version,
                exportedAt = payload.exportedAt,
                courses = normalizedCourses,
                tasks = normalizedTasks,
                chatMessages = normalizedChats
            )
            LocalBackupValidation.validate(validatedPayload)
            val previousIds = database.withTransaction {
                val ids = taskDao.getAllTasks().map { it.id }
                courseDao.replaceCourses(normalizedCourses)
                taskDao.clearAll()
                taskDao.insertAll(normalizedTasks)
                chatMessageDao.clearAll()
                chatMessageDao.insertAll(normalizedChats)
                ids
            }
            scheduleRepository.notifyRestored()
            previousIds.forEach { alarmScheduler.cancelAlarm(it) }
            alarmScheduler.rescheduleAllPendingAlarms()
            "恢复成功：${normalizedCourses.size} 门课、${normalizedTasks.size} 条待办、${normalizedChats.size} 条对话"
        }
    }
}
