package com.chronos.ai.system.worker

import kotlinx.coroutines.sync.withLock
import com.chronos.ai.ai.AiOrchestrator
import com.chronos.ai.ai.PromptTemplates
import com.chronos.ai.data.local.dao.ChatMessageDao
import com.chronos.ai.data.local.datastore.AppPreferences
import com.chronos.ai.data.local.entity.ChatCardType
import com.chronos.ai.data.local.entity.ChatMessageEntity
import com.chronos.ai.data.local.entity.TaskEntity
import com.chronos.ai.data.local.entity.TaskPriority
import com.chronos.ai.data.local.entity.TaskStatus
import com.chronos.ai.data.local.entity.TaskType
import com.chronos.ai.data.remote.OpenAiClientFactory
import com.chronos.ai.data.repository.ScheduleRepository
import com.chronos.ai.ui.chat.RolloverSummaryCardPayload
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Serializable
private data class AiReschedulePlanItem(
    val taskId: Long,
    val newScheduledDate: String,
    val newScheduledTime: String? = null,
    val reason: String? = null
)

/**
 * 未完成任务智能流转引擎：
 * 1. HABIT：昨日未打卡直接标记 MISSED 作废，不叠加制造焦虑
 * 2. ONE_OFF：顺延至今天
 * 3. PROJECT：请求 AI 结合未来 5 天空闲课表平滑重排，并在聊天框推送可撤销卡片
 * 4. DDL 红线机制：距离 deadline <= 48h 的未完成任务自动升级为 REDLINE + 强闹钟
 */
class RolloverEngine(
    private val scheduleRepository: ScheduleRepository,
    private val chatMessageDao: ChatMessageDao,
    private val appPreferences: AppPreferences,
    private val aiOrchestrator: AiOrchestrator
) {
    private val json = OpenAiClientFactory.json
    private val dateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    private val rolloverLock = kotlinx.coroutines.sync.Mutex()

    suspend fun runDailyRolloverIfNeeded(force: Boolean = false): String =
        rolloverLock.withLock { runRollover(force) }

    private suspend fun runRollover(force: Boolean): String {
        val today = LocalDate.now()
        val todayIso = today.toString()
        val config = appPreferences.getConfig()

        if (!force && config.lastRolloverDate == todayIso) {
            return "今日已完成过流转扫描"
        }

        val overdueTasks = scheduleRepository.getOverdueTodoTasks(todayIso)
        var habitMissedCount = 0
        var oneOffDeferredCount = 0
        val projectTasks = mutableListOf<TaskEntity>()

        for (task in overdueTasks) {
            // A missing checkmark is not evidence that the work was skipped.
            if (task.planWork != null) continue
            when (task.taskType) {
                TaskType.HABIT -> {
                    scheduleRepository.updateTask(task.copy(status = TaskStatus.MISSED))
                    habitMissedCount++
                }
                TaskType.ONE_OFF -> {
                    scheduleRepository.updateTask(task.copy(scheduledDate = todayIso))
                    oneOffDeferredCount++
                }
                TaskType.PROJECT -> {
                    projectTasks.add(task)
                }
            }
        }

        var projectRescheduledCount = 0
        if (projectTasks.isNotEmpty()) {
            projectRescheduledCount = rescheduleProjectsAndNotify(projectTasks, today)
        }

        // DDL 红线检测（距离截止时间 <= 48 小时）
        val now = System.currentTimeMillis()
        val redlineThreshold = now + 48L * 60 * 60 * 1000L
        var redlineUpgradedCount = 0
        val ddlTasks = scheduleRepository.getTodoTasksWithDeadline()
        for (task in ddlTasks) {
            val ddl = task.deadline ?: continue
            if (!task.priorityLocked && ddl <= redlineThreshold && (task.priority != TaskPriority.REDLINE || !task.isStrongAlarm)) {
                val targetDate = if (task.scheduledDate > todayIso) todayIso else task.scheduledDate
                val alarm = task.alarmTime ?: scheduleRepository.computeDefaultDdlAlarm(ddl, now)
                scheduleRepository.updateTask(
                    task.copy(
                        priority = TaskPriority.REDLINE,
                        isStrongAlarm = true,
                        scheduledDate = targetDate,
                        alarmTime = alarm
                    )
                )
                redlineUpgradedCount++
            }
        }

        appPreferences.setLastRolloverDate(todayIso)

        return buildString {
            append("流转完成：")
            append("打卡作废 $habitMissedCount 项，")
            append("一次性顺延 $oneOffDeferredCount 项，")
            append("项目重排 $projectRescheduledCount 项，")
            append("DDL 红线升级 $redlineUpgradedCount 项。")
        }
    }

    private suspend fun rescheduleProjectsAndNotify(
        projectTasks: List<TaskEntity>,
        today: LocalDate
    ): Int {
        val todayIso = today.toString()
        val futureSnapshots = scheduleRepository.getScheduleAndTasksInRange(
            todayIso,
            today.plusDays(4).toString()
        )

        val userPrompt = buildJsonObject {
            put("today", todayIso)
            put("overdue_project_tasks", buildJsonArray {
                projectTasks.forEach { t ->
                    add(buildJsonObject {
                        put("taskId", t.id)
                        put("title", t.title)
                        put("projectGroup", t.projectGroup ?: "")
                        put("deadline", t.deadline?.let {
                            Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(dateTimeFormatter)
                        } ?: "")
                    })
                }
            })
            put("future_5_days", buildJsonArray {
                futureSnapshots.forEach { day ->
                    add(buildJsonObject {
                        put("date", day.date)
                        put("courses_count", day.courses.size)
                        put("courses", buildJsonArray {
                            day.courses.forEach { c ->
                                add(buildJsonObject {
                                    put("name", c.courseName)
                                    put("time", "${c.startTime}-${c.endTime}")
                                })
                            }
                        })
                        put("existing_tasks_count", day.tasks.size)
                    })
                }
            })
        }.toString()

        val aiPlans: List<AiReschedulePlanItem>? = aiOrchestrator
            .requestRawJsonCompletion(PromptTemplates.PROJECT_ROLLOVER_SYSTEM_PROMPT, userPrompt)
            .getOrNull()
            ?.let { rawJson ->
                runCatching { json.decodeFromString<List<AiReschedulePlanItem>>(rawJson) }.getOrNull()
            }

        val planById = aiPlans.orEmpty().associateBy { it.taskId }
        val sortedTasks = if (aiPlans == null) {
            projectTasks.sortedWith(
                compareBy<TaskEntity>(
                    { it.deadline ?: Long.MAX_VALUE },
                    { when (it.priority) { TaskPriority.REDLINE -> 0; TaskPriority.HIGH -> 1; TaskPriority.NORMAL -> 2; TaskPriority.LOW -> 3 } }
                )
            )
        } else {
            projectTasks
        }
        val updatedIds = mutableListOf<Long>()

        sortedTasks.forEachIndexed { index, task ->
            val plan = planById[task.id]
            val newDate = if (aiPlans != null) {
                plan?.newScheduledDate?.takeIf { it.length >= 10 } ?: todayIso
            } else {
                // 离线降级：每日最多顺延 2 项，其余平滑分配到未来几天，避免当天堆爆
                today.plusDays((index / 2).toLong()).toString()
            }
            val newTime = plan?.newScheduledTime?.takeIf { it.isNotBlank() } ?: task.scheduledTime
            scheduleRepository.updateTask(
                task.copy(
                    scheduledDate = newDate,
                    scheduledTime = newTime
                )
            )
            updatedIds.add(task.id)
        }

        val summaryText = if (aiPlans != null) {
            "检测到昨日有 ${projectTasks.size} 项未完成项目任务，AI 已结合未来 5 天课表空档为你平滑微调排期。"
        } else {
            "检测到昨日有 ${projectTasks.size} 项未完成项目任务，已按每天最多 2 项平滑顺延至今日及后续空档（未配置 AI 或网络不可用）。"
        }

        val payload = RolloverSummaryCardPayload(
            summaryText = summaryText,
            previousSnapshots = projectTasks,
            affectedTaskIds = updatedIds
        )
        chatMessageDao.insert(
            ChatMessageEntity(
                role = "assistant",
                content = summaryText,
                cardType = ChatCardType.ROLLOVER_SUMMARY,
                cardPayloadJson = json.encodeToString(payload)
            )
        )
        return updatedIds.size
    }
}
