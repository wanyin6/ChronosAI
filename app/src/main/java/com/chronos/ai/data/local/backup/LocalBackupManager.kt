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
        json.encodeToString(payload)
    }

    suspend fun importBackupJson(rawJson: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val root = json.parseToJsonElement(rawJson).jsonObject
            require(root.keys.containsAll(listOf("version", "courses", "tasks", "chatMessages"))) {
                "缺少备份字段，未更改本地数据"
            }
            val payload = json.decodeFromJsonElement(ChronosBackupPayload.serializer(), root)
            require(payload.version == 1) { "备份版本不兼容" }
            val normalizedCourses = payload.courses
            val normalizedTasks = payload.tasks
            val normalizedChats = payload.chatMessages
            for (ids in listOf(normalizedCourses.map { it.id }, normalizedTasks.map { it.id }, normalizedChats.map { it.id })) {
                require(ids.all { it > 0 } && ids.distinct().size == ids.size) { "备份记录编号无效" }
            }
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
