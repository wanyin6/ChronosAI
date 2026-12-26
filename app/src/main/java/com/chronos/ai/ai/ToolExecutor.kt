package com.chronos.ai.ai

import com.chronos.ai.data.local.entity.TaskEntity
import com.chronos.ai.data.local.entity.TaskPriority
import com.chronos.ai.data.local.entity.TaskStatus
import com.chronos.ai.data.local.entity.TaskType
import com.chronos.ai.data.remote.OpenAiClientFactory
import com.chronos.ai.data.repository.ScheduleRepository
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 单次工具调用执行结果
 */
data class ToolExecutionResult(
    val toolCallId: String,
    val toolName: String,
    val resultJson: String,
    val affectedTaskIds: List<Long> = emptyList()
)

/**
 * 本地工具执行器
 * 将大模型返回的 Function Call 参数解析并安全地落地到 Room 数据库与 AlarmScheduler。
 * 所有异常均捕获并封装为标准 JSON 错误回传给模型，防止 App 崩溃并允许模型自我修正。
 */
class ToolExecutor(
    private val scheduleRepository: ScheduleRepository,
    private val webSearchClient: WebSearchClient? = null,
    private val workspace: AgentWorkspace? = null
) {
    private val json = OpenAiClientFactory.json
    private val zoneId = ZoneId.systemDefault()
    private val dateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    suspend fun execute(
        toolCallId: String,
        toolName: String,
        argumentsJson: String
    ): ToolExecutionResult {
        return try {
            val argsObj = parseArgsObject(argumentsJson)
            when (toolName) {
                "list_workspace_files", "read_workspace_file", "search_workspace_file" ->
                    ToolExecutionResult(toolCallId, toolName, requireNotNull(workspace).execute(toolName, argsObj))
                ToolRegistry.TOOL_GET_SCHEDULE_AND_TASKS -> handleGetScheduleAndTasks(toolCallId, argsObj)
                ToolRegistry.TOOL_CREATE_TASKS -> handleCreateTasks(toolCallId, argsObj)
                ToolRegistry.TOOL_UPDATE_TASK -> handleUpdateTask(toolCallId, argsObj)
                ToolRegistry.TOOL_SET_TASK_ALARM -> handleSetTaskAlarm(toolCallId, argsObj)
                ToolRegistry.TOOL_WEB_SEARCH -> handleWebSearch(toolCallId, argsObj)
                else -> errorResult(toolCallId, toolName, "未知工具名称: $toolName")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            errorResult(toolCallId, toolName, "工具执行失败: ${e.message ?: e::class.java.simpleName}")
        }
    }

    private suspend fun handleGetScheduleAndTasks(
        toolCallId: String,
        args: JsonObject
    ): ToolExecutionResult {
        val today = LocalDate.now()
        val start = parseStrictDate(args.str("start_date"))
            ?: return errorResult(toolCallId, ToolRegistry.TOOL_GET_SCHEDULE_AND_TASKS, "start_date 必须是有效的 YYYY-MM-DD 日期")
        val end = parseStrictDate(args.str("end_date"))
            ?: return errorResult(toolCallId, ToolRegistry.TOOL_GET_SCHEDULE_AND_TASKS, "end_date 必须是有效的 YYYY-MM-DD 日期")
        if (end.isBefore(start)) {
            return errorResult(toolCallId, ToolRegistry.TOOL_GET_SCHEDULE_AND_TASKS, "end_date 不能早于 start_date")
        }
        if (end.isAfter(start.plusDays(30))) {
            return errorResult(toolCallId, ToolRegistry.TOOL_GET_SCHEDULE_AND_TASKS, "一次最多查询 31 天，请缩小日期范围")
        }
        if (start.isBefore(today.minusYears(2)) || start.isAfter(today.plusYears(2))) {
            return errorResult(toolCallId, ToolRegistry.TOOL_GET_SCHEDULE_AND_TASKS, "日期范围超出允许的日程窗口")
        }
        val startDate = start.toString()
        val endDate = end.toString()

        val snapshots = scheduleRepository.getScheduleAndTasksInRange(startDate, endDate)
        val payload = buildJsonObject {
            put("start_date", startDate)
            put("end_date", endDate)
            put("days", buildJsonArray {
                snapshots.forEach { day ->
                    add(buildJsonObject {
                        put("date", day.date)
                        put("day_of_week", day.dayOfWeek)
                        put("week_number", day.weekNumber)
                        put("courses", buildJsonArray {
                            day.courses.forEach { c ->
                                add(buildJsonObject {
                                    put("course_name", c.courseName)
                                    put("start_time", c.startTime)
                                    put("end_time", c.endTime)
                                    put("location", c.location)
                                })
                            }
                        })
                        put("tasks", buildJsonArray {
                            day.tasks.forEach { t ->
                                add(buildJsonObject {
                                    put("id", t.id)
                                    put("title", t.title)
                                    put("task_type", t.taskType.name)
                                    put("scheduled_time", t.scheduledTime ?: "")
                                    put("status", t.status.name)
                                    put("priority", t.priority.name)
                                    put("deadline", t.deadline?.let { formatMillis(it) } ?: "")
                                    put("project_group", t.projectGroup ?: "")
                                })
                            }
                        })
                    })
                }
            })
        }
        return ToolExecutionResult(
            toolCallId = toolCallId,
            toolName = ToolRegistry.TOOL_GET_SCHEDULE_AND_TASKS,
            resultJson = payload.toString()
        )
    }

    private suspend fun handleCreateTasks(
        toolCallId: String,
        args: JsonObject
    ): ToolExecutionResult {
        val listElement = args["tasks_list"] ?: args["tasks"]
            ?: return errorResult(toolCallId, ToolRegistry.TOOL_CREATE_TASKS, "缺少 tasks_list 数组参数")

        val tasksArray: JsonArray = runCatching { listElement.jsonArray }.getOrElse {
            return errorResult(toolCallId, ToolRegistry.TOOL_CREATE_TASKS, "tasks_list 必须是 JSON 数组")
        }
        if (tasksArray.isEmpty()) {
            return errorResult(toolCallId, ToolRegistry.TOOL_CREATE_TASKS, "tasks_list 不能为空")
        }
        if (tasksArray.size > 60) {
            return errorResult(toolCallId, ToolRegistry.TOOL_CREATE_TASKS, "单次最多创建 60 个任务，请拆分成更小批次")
        }
        val today = LocalDate.now()
        val minDate = today.minusYears(2)
        val maxDate = today.plusYears(2)

        val entities = tasksArray.mapNotNull { item ->
            val obj = runCatching { item.jsonObject }.getOrNull() ?: return@mapNotNull null
            val title = obj.str("title")?.trim()?.takeIf { it.isNotBlank() && it.length <= 500 }
                ?: return@mapNotNull null
            val scheduledDate = parseStrictDate(obj.str("scheduled_date"))?.toString()
                ?: return@mapNotNull null
            if (scheduledDate < minDate.toString() || scheduledDate > maxDate.toString()) return@mapNotNull null
            val deadlineMillis = obj["deadline"]?.let { parseFlexibleTimestamp(it) }
            val alarmMillis = obj["alarm_time"]?.let { parseFlexibleTimestamp(it) }
            if (!obj.isNullOrMissing("deadline") && deadlineMillis == null) return@mapNotNull null
            if (!obj.isNullOrMissing("alarm_time") && alarmMillis == null) return@mapNotNull null
            if (deadlineMillis != null && scheduledDate > Instant.ofEpochMilli(deadlineMillis)
                    .atZone(zoneId).toLocalDate().toString()) return@mapNotNull null
            if (deadlineMillis != null &&
                Instant.ofEpochMilli(deadlineMillis).atZone(zoneId).toLocalDate() > maxDate) return@mapNotNull null
            val scheduledTime = obj.str("scheduled_time")?.takeIf { it.isNotBlank() }
            if (scheduledTime != null && parseStrictTime(scheduledTime) == null) return@mapNotNull null
            if (alarmMillis != null && alarmMillis <= System.currentTimeMillis()) return@mapNotNull null
            val priority = parsePriority(obj.str("priority"))
            val taskType = parseTaskType(obj.str("task_type"))

            TaskEntity(
                title = title,
                description = (obj.str("description") ?: "").take(20_000),
                taskType = taskType,
                scheduledDate = scheduledDate,
                scheduledTime = scheduledTime,
                deadline = deadlineMillis,
                status = TaskStatus.TODO,
                priority = priority,
                alarmTime = alarmMillis,
                isStrongAlarm = obj.bool("is_strong_alarm") ?: (deadlineMillis != null || priority == TaskPriority.REDLINE),
                projectGroup = obj.str("project_group")?.takeIf { it.isNotBlank() }
            )
        }

        if (entities.size != tasksArray.size) {
            return errorResult(
                toolCallId,
                ToolRegistry.TOOL_CREATE_TASKS,
                "有 ${tasksArray.size - entities.size} 项任务参数无效（日期、时间、标题或截止时间）。未写入任何任务，请修正后重试"
            )
        }

        val saved = scheduleRepository.createTasksWithAutoAlarm(entities)
        val payload = buildJsonObject {
            put("status", "success")
            put("created_count", saved.size)
            put("created_tasks", buildJsonArray {
                saved.forEach { t ->
                    add(buildJsonObject {
                        put("id", t.id)
                        put("title", t.title)
                        put("scheduled_date", t.scheduledDate)
                        put("scheduled_time", t.scheduledTime ?: "")
                        put("priority", t.priority.name)
                        put("alarm_time", t.alarmTime?.let { formatMillis(it) } ?: "")
                    })
                }
            })
        }

        return ToolExecutionResult(
            toolCallId = toolCallId,
            toolName = ToolRegistry.TOOL_CREATE_TASKS,
            resultJson = payload.toString(),
            affectedTaskIds = saved.map { it.id }
        )
    }

    private suspend fun handleUpdateTask(
        toolCallId: String,
        args: JsonObject
    ): ToolExecutionResult {
        val taskId = args.long("task_id")
            ?: return errorResult(toolCallId, ToolRegistry.TOOL_UPDATE_TASK, "缺少合法的 task_id")
        val fields = args["fields"]?.let { runCatching { it.jsonObject }.getOrNull() }
            ?: return errorResult(toolCallId, ToolRegistry.TOOL_UPDATE_TASK, "缺少 fields 对象")

        val existing = scheduleRepository.getTaskById(taskId)
            ?: return errorResult(toolCallId, ToolRegistry.TOOL_UPDATE_TASK, "未找到 ID=$taskId 的任务")
        val nextTitle = fields.str("title")?.let { raw ->
            raw.trim().takeIf { it.isNotBlank() && it.length <= 500 }
                ?: return errorResult(toolCallId, ToolRegistry.TOOL_UPDATE_TASK, "title 不能为空且不能超过 500 字")
        } ?: existing.title
        val nextDate = if (fields.containsKey("scheduled_date")) {
            parseStrictDate(fields.str("scheduled_date"))?.takeIf {
                it >= LocalDate.now().minusYears(2) && it <= LocalDate.now().plusYears(2)
            }
                ?: return errorResult(toolCallId, ToolRegistry.TOOL_UPDATE_TASK, "scheduled_date 必须是有效的 YYYY-MM-DD 日期")
        } else parseStrictDate(existing.scheduledDate)
            ?: return errorResult(toolCallId, ToolRegistry.TOOL_UPDATE_TASK, "现有任务日期无效，请先手动修正")
        val nextTime: String? = if (fields.containsKey("scheduled_time")) {
            val raw = fields.str("scheduled_time")?.trim()
            if (raw.isNullOrEmpty()) null else {
                parseStrictTime(raw)?.toString()
                    ?: return errorResult(toolCallId, ToolRegistry.TOOL_UPDATE_TASK, "scheduled_time 必须是 HH:mm 格式")
            }
        } else existing.scheduledTime
        val nextDeadline = if (fields.containsKey("deadline")) {
            fields["deadline"]?.let { parseFlexibleTimestamp(it) }
                ?: if (fields["deadline"] != null && fields["deadline"]?.toString() != "null") {
                    return errorResult(toolCallId, ToolRegistry.TOOL_UPDATE_TASK, "deadline 格式无效")
                } else null
        } else existing.deadline
        if (nextDeadline != null && nextDate.toString() > Instant.ofEpochMilli(nextDeadline)
                .atZone(zoneId).toLocalDate().toString()) {
            return errorResult(toolCallId, ToolRegistry.TOOL_UPDATE_TASK, "任务计划日期不能晚于截止日期")
        }
        val fieldsStatus = fields.str("status")?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
        val nextStatus = if (fieldsStatus != null) {
            enumOrNull<TaskStatus>(fieldsStatus)
                ?: return errorResult(toolCallId, ToolRegistry.TOOL_UPDATE_TASK, "status 必须是 TODO / DONE / MISSED")
        } else existing.status
        val fieldsType = fields.str("task_type")?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
        val nextType = if (fieldsType != null) {
            enumOrNull<TaskType>(fieldsType)
                ?: return errorResult(toolCallId, ToolRegistry.TOOL_UPDATE_TASK, "task_type 必须是 HABIT / PROJECT / ONE_OFF")
        } else existing.taskType
        val fieldsPriority = fields.str("priority")?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
        val nextPriority = if (existing.priorityLocked) existing.priority else if (fieldsPriority != null) {
            enumOrNull<TaskPriority>(fieldsPriority)
                ?: return errorResult(toolCallId, ToolRegistry.TOOL_UPDATE_TASK, "priority 必须是 LOW / NORMAL / HIGH / REDLINE")
        } else existing.priority
        val nextDescription = fields.str("description")?.take(20_000) ?: existing.description
        val nextGroup = if (fields.containsKey("project_group")) {
            fields.str("project_group")?.take(200)
        } else existing.projectGroup

        val updated = existing.copy(
            title = nextTitle,
            description = nextDescription,
            taskType = nextType,
            scheduledDate = nextDate.toString(),
            scheduledTime = nextTime,
            deadline = nextDeadline,
            status = nextStatus,
            priority = nextPriority,
            projectGroup = nextGroup
        )

        scheduleRepository.updateTask(updated)
        val payload = buildJsonObject {
            put("status", "success")
            put("task_id", updated.id)
            put("title", updated.title)
            put("scheduled_date", updated.scheduledDate)
            put("task_status", updated.status.name)
        }
        return ToolExecutionResult(
            toolCallId = toolCallId,
            toolName = ToolRegistry.TOOL_UPDATE_TASK,
            resultJson = payload.toString(),
            affectedTaskIds = listOf(updated.id)
        )
    }

    private suspend fun handleDeleteTask(
        toolCallId: String,
        args: JsonObject
    ): ToolExecutionResult {
        val taskId = args.long("task_id")
            ?: return errorResult(toolCallId, ToolRegistry.TOOL_DELETE_TASK, "缺少合法的 task_id")
        val deleted = scheduleRepository.deleteTask(taskId)
        val payload = buildJsonObject {
            put("status", if (deleted) "success" else "not_found")
            put("task_id", taskId)
        }
        return ToolExecutionResult(
            toolCallId = toolCallId,
            toolName = ToolRegistry.TOOL_DELETE_TASK,
            resultJson = payload.toString()
        )
    }

    private suspend fun handleSetTaskAlarm(
        toolCallId: String,
        args: JsonObject
    ): ToolExecutionResult {
        val taskId = args.long("task_id")
            ?: return errorResult(toolCallId, ToolRegistry.TOOL_SET_TASK_ALARM, "缺少合法的 task_id")
        val triggerMillis = args["trigger_timestamp"]?.let { parseFlexibleTimestamp(it) }
            ?: return errorResult(toolCallId, ToolRegistry.TOOL_SET_TASK_ALARM, "trigger_timestamp 格式无效")
        val now = System.currentTimeMillis()
        if (triggerMillis <= now) {
            return errorResult(toolCallId, ToolRegistry.TOOL_SET_TASK_ALARM, "闹钟时间必须晚于当前时间")
        }
        if (triggerMillis > now + 366L * 24 * 60 * 60 * 1000L) {
            return errorResult(toolCallId, ToolRegistry.TOOL_SET_TASK_ALARM, "闹钟时间不能超过一年以后")
        }
        val isStrong = args.bool("is_strong_alarm") ?: true

        val updated = scheduleRepository.setTaskAlarm(taskId, triggerMillis, isStrong)
            ?: return errorResult(toolCallId, ToolRegistry.TOOL_SET_TASK_ALARM, "未找到 ID=$taskId 的任务")

        val actualTrigger = updated.alarmTime ?: triggerMillis
        val adjustedByQuietRule = actualTrigger != triggerMillis
        val payload = buildJsonObject {
            put("status", "success")
            put("task_id", updated.id)
            put("alarm_time_formatted", formatMillis(actualTrigger))
            put("is_strong_alarm", updated.isStrongAlarm)
            if (adjustedByQuietRule) {
                put("adjusted_by_quiet_rule", true)
                put("quiet_rule_note", "已按防打扰规则自动延后至允许响铃的最早时间")
            }
        }
        return ToolExecutionResult(
            toolCallId = toolCallId,
            toolName = ToolRegistry.TOOL_SET_TASK_ALARM,
            resultJson = payload.toString(),
            affectedTaskIds = listOf(updated.id)
        )
    }

    private suspend fun handleWebSearch(
        toolCallId: String,
        args: JsonObject
    ): ToolExecutionResult {
        val query = args.str("query")?.takeIf { it.isNotBlank() }
            ?: return errorResult(toolCallId, ToolRegistry.TOOL_WEB_SEARCH, "缺少 query 搜索关键词")
        val client = webSearchClient
            ?: return errorResult(toolCallId, ToolRegistry.TOOL_WEB_SEARCH, "联网搜索服务未初始化")

        val items = client.search(query).getOrElse { err ->
            return errorResult(toolCallId, ToolRegistry.TOOL_WEB_SEARCH, "联网搜索失败: ${err.message}")
        }
        val payload = buildJsonObject {
            put("status", "success")
            put("query", query)
            put("results", buildJsonArray {
                items.forEach { item ->
                    add(buildJsonObject {
                        put("title", item.title)
                        put("url", item.url)
                        put("snippet", item.snippet)
                    })
                }
            })
        }
        return ToolExecutionResult(
            toolCallId = toolCallId,
            toolName = ToolRegistry.TOOL_WEB_SEARCH,
            resultJson = payload.toString()
        )
    }

    // ==================== 容错解析辅助方法 ====================

    private fun parseArgsObject(raw: String): JsonObject {
        val cleaned = raw.trim().ifBlank { "{}" }
        return json.parseToJsonElement(cleaned).jsonObject
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()

    private fun JsonObject.long(key: String): Long? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        return primitive.longOrNull ?: primitive.contentOrNull?.trim()?.toLongOrNull()
    }

    private fun JsonObject.bool(key: String): Boolean? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        return primitive.booleanOrNull ?: primitive.contentOrNull?.trim()?.toBooleanStrictOrNull()
    }

    private fun JsonObject.isNullOrMissing(key: String): Boolean {
        val element = this[key] ?: return true
        return element is JsonNull || (element as? JsonPrimitive)?.contentOrNull?.trim()?.isEmpty() == true
    }

    private fun parseStrictDate(raw: String?): LocalDate? {
        val value = raw?.trim().orEmpty()
        if (!Regex("\\d{4}-\\d{2}-\\d{2}").matches(value)) return null
        return runCatching { LocalDate.parse(value) }.getOrNull()
    }

    private fun parseStrictTime(raw: String): LocalTime? {
        val value = raw.trim()
        if (!Regex("\\d{2}:\\d{2}").matches(value)) return null
        return runCatching { LocalTime.parse(value) }.getOrNull()
    }

    private inline fun <reified T : Enum<T>> enumOrNull(name: String): T? =
        enumValues<T>().firstOrNull { it.name == name }

    private fun normalizeDate(raw: String?): String {
        if (raw.isNullOrBlank()) return LocalDate.now().toString()
        return runCatching { LocalDate.parse(raw.take(10)).toString() }
            .getOrElse { LocalDate.now().toString() }
    }

    /**
     * 容错解析时间戳：
     * 1. 13位毫秒时间戳 (Long)
     * 2. 10位秒级时间戳 (Long -> *1000)
     * 3. ISO-8601 或 "YYYY-MM-DD HH:mm" / "YYYY-MM-DD" 字符串
     */
    private fun parseFlexibleTimestamp(element: JsonElement?): Long? {
        val primitive = element as? JsonPrimitive ?: return null
        val asLong = primitive.longOrNull ?: primitive.contentOrNull?.trim()?.toLongOrNull()
        if (asLong != null && asLong > 0) {
            return if (asLong < 10_000_000_000L) asLong * 1000L else asLong
        }

        val text = primitive.contentOrNull?.trim()?.takeIf { it.isNotBlank() } ?: return null
        // 尝试标准 Instant (带 Z 或时区偏移)
        runCatching { return Instant.parse(text).toEpochMilli() }
        // 尝试 "yyyy-MM-dd HH:mm" / "yyyy-MM-ddTHH:mm" / "yyyy-MM-dd HH:mm:ss"
        val normalized = text.replace('T', ' ')
        val patterns = listOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm")
        for (p in patterns) {
            runCatching {
                val ldt = LocalDateTime.parse(normalized, DateTimeFormatter.ofPattern(p))
                return ldt.atZone(zoneId).toInstant().toEpochMilli()
            }
        }
        // 仅传日期 "yyyy-MM-dd" 时默认当天 23:59
        runCatching {
            val ld = LocalDate.parse(normalized.take(10))
            return ld.atTime(23, 59).atZone(zoneId).toInstant().toEpochMilli()
        }
        return null
    }

    private fun parseTaskType(raw: String?): TaskType =
        runCatching { TaskType.valueOf(raw?.uppercase() ?: "") }.getOrDefault(TaskType.ONE_OFF)

    private fun parseTaskStatus(raw: String?): TaskStatus =
        runCatching { TaskStatus.valueOf(raw?.uppercase() ?: "") }.getOrDefault(TaskStatus.TODO)

    private fun parsePriority(raw: String?): TaskPriority =
        runCatching { TaskPriority.valueOf(raw?.uppercase() ?: "") }.getOrDefault(TaskPriority.NORMAL)

    private fun formatMillis(millis: Long): String =
        Instant.ofEpochMilli(millis).atZone(zoneId).format(dateTimeFormatter)

    private fun errorResult(toolCallId: String, toolName: String, message: String): ToolExecutionResult {
        val jsonStr = buildJsonObject {
            put("status", "error")
            put("message", message)
        }.toString()
        return ToolExecutionResult(
            toolCallId = toolCallId,
            toolName = toolName,
            resultJson = jsonStr
        )
    }
}
