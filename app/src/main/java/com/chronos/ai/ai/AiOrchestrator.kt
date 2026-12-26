package com.chronos.ai.ai

import com.chronos.ai.ai.local.LocalScheduleAgent
import com.chronos.ai.data.local.dao.ChatMessageDao
import com.chronos.ai.data.local.datastore.AppConfig
import com.chronos.ai.data.local.datastore.AppPreferences
import com.chronos.ai.data.local.entity.ChatCardType
import com.chronos.ai.data.local.entity.ChatMessageEntity
import com.chronos.ai.data.local.entity.CourseEntity
import com.chronos.ai.data.local.entity.TaskStatus
import com.chronos.ai.data.remote.OpenAiApiService
import com.chronos.ai.data.remote.OpenAiClientFactory
import com.chronos.ai.data.remote.dto.ChatCompletionRequest
import com.chronos.ai.data.remote.dto.FunctionCallDto
import com.chronos.ai.data.remote.dto.OpenAiMessage
import com.chronos.ai.data.remote.dto.StreamOptionsDto
import com.chronos.ai.data.remote.dto.TokenUsageDto
import com.chronos.ai.data.remote.dto.ToolCallDto
import com.chronos.ai.data.repository.ScheduleRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.delay
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.LocalDate
import java.time.LocalTime

/**
 * 聊天气泡下方“已生成待办卡片”的数据载荷
 */
@Serializable
data class GeneratedTasksCardPayload(
    val taskIds: List<Long>
)

data class ContextUsageInfo(
    val usedTokens: Int = 0,
    val maxTokens: Int = 128_000,
    val percent: Int = 0,
    val activeMessageCount: Int = 0
)

/**
 * AI 对话与多轮 Tool Calling 编排引擎 (Agent Loop)
 */
internal fun isRetryableCloudFailure(error: Throwable): Boolean {
    val text = (error.message ?: "").lowercase()
    return text.contains("http 429") || text.contains("http 500") || text.contains("http 502") ||
        text.contains("http 503") || text.contains("http 504") || text.contains("timeout") ||
        text.contains("超时") || text.contains("connect") || text.contains("连接失败") ||
        text.contains("网络")
}

internal fun cloudErrorText(code: Int, body: String): String {
    val clean = body.replace(Regex("\\s+"), " ").trim().take(180)
    val hint = when (code) {
        400 -> "请求参数不被模型接受，请检查模型是否支持图片或工具调用 (HTTP 400)"
        401, 403 -> "API Key 无效、已过期或没有该模型权限 (HTTP $code)"
        404 -> "接口地址或模型名不存在，请检查 Base URL 与 Model Name (HTTP 404)"
        429 -> "请求过于频繁或额度不足，请稍后重试 (HTTP 429)"
        500, 502, 503, 504 -> "服务商暂时不可用，请稍后重试 (HTTP $code)"
        else -> "服务商返回错误 HTTP $code"
    }
    return if (clean.isBlank()) hint else "$hint · $clean"
}

class AiOrchestrator(
    private val apiService: OpenAiApiService,
    private val appPreferences: AppPreferences,
    private val chatMessageDao: ChatMessageDao,
    private val scheduleRepository: ScheduleRepository,
    private val toolExecutor: ToolExecutor,
    private val localScheduleAgent: LocalScheduleAgent? = null,
    private val attachmentProcessor: AttachmentProcessor? = null,
    private val cloudUsageTracker: CloudUsageTracker? = null,
    private val okHttpClient: OkHttpClient = OpenAiClientFactory.createOkHttpClient()
) {
    private val json = OpenAiClientFactory.json

    private val _streamingContent = MutableStateFlow("")
    val streamingContent: StateFlow<String> = _streamingContent.asStateFlow()

    private data class LlmCallOutcome(
        val message: OpenAiMessage,
        val usage: TokenUsageDto?
    )

    companion object {
        private const val MAX_TOOL_ROUNDS = 5
        private const val MAX_CLOUD_ATTEMPTS = 3
        private const val INITIAL_BACKOFF_MS = 800L
        private const val CONTEXT_HISTORY_LIMIT = 40
        const val CONTEXT_BUDGET_CHARS = 36_000
        const val AUTO_HANDOFF_THRESHOLD_PERCENT = 75
        private const val MAX_CONTEXT_CHARS = CONTEXT_BUDGET_CHARS
        private const val OLD_TOOL_RESULT_MAX_CHARS = 500
    }

    fun observeChatMessages(): Flow<List<ChatMessageEntity>> = chatMessageDao.observeAllMessages()

    suspend fun clearHistory() {
        chatMessageDao.clearAll()
    }

    suspend fun deleteMessageById(messageId: Long) {
        chatMessageDao.deleteById(messageId)
    }

    /**
     * 根据模型名称推断其真实上下文窗口大小 (Tokens)
     */
    fun resolveModelContextWindowTokens(modelName: String): Int {
        val lower = modelName.lowercase()
        return when {
            lower.contains("gemini") -> 1_000_000
            lower.contains("claude") -> 200_000
            lower.contains("deepseek") ||
                lower.contains("gpt-4o") ||
                lower.contains("gpt-5") ||
                lower.contains("o1") ||
                lower.contains("o3") ||
                lower.contains("qwen") ||
                lower.contains("kimi") ||
                lower.contains("glm") -> 128_000
            else -> 128_000
        }
    }

    /**
     * 统计当前活跃会话（最后一个 SESSION_HANDOFF 锚点及之后，最多最近 40 条）的真实上下文占用情况
     */
    fun estimateContextUsage(
        allMessages: List<ChatMessageEntity>,
        modelName: String,
        lastPromptTokens: Int = 0,
        lastCompletionTokens: Int = 0,
        lastTurnTimestamp: Long = 0L
    ): ContextUsageInfo {
        val windowRecent = if (allMessages.size > CONTEXT_HISTORY_LIMIT) {
            allMessages.takeLast(CONTEXT_HISTORY_LIMIT)
        } else {
            allMessages
        }
        val lastHandoffIdx = windowRecent.indexOfLast { it.cardType == ChatCardType.SESSION_HANDOFF }
        val activeMessages = if (lastHandoffIdx >= 0) {
            windowRecent.subList(lastHandoffIdx, windowRecent.size)
        } else {
            windowRecent
        }
        val handoffTs = if (lastHandoffIdx >= 0) windowRecent[lastHandoffIdx].timestamp else 0L
        val maxTokens = resolveModelContextWindowTokens(modelName)

        val usedTokens = if (lastPromptTokens > 0 && lastTurnTimestamp >= handoffTs) {
            lastPromptTokens + lastCompletionTokens
        } else {
            val lastAssistantToolIdx = activeMessages.indexOfLast {
                it.role == "assistant" && !it.toolCallsJson.isNullOrBlank()
            }
            val foldedChars = activeMessages.mapIndexed { idx, msg ->
                val rawLen = (msg.content?.length ?: 0) + (msg.toolCallsJson?.length ?: 0) + 32
                if (msg.role == "tool" && idx < lastAssistantToolIdx && rawLen > OLD_TOOL_RESULT_MAX_CHARS) {
                    OLD_TOOL_RESULT_MAX_CHARS
                } else {
                    rawLen
                }
            }.sum()
            ((foldedChars + 2_400) / 2.2).toInt()
        }

        val percent = ((usedTokens * 100.0) / maxTokens).toInt().coerceIn(0, 100)
        return ContextUsageInfo(
            usedTokens = usedTokens,
            maxTokens = maxTokens,
            percent = percent,
            activeMessageCount = activeMessages.size
        )
    }

    /**
     * 生成结构化会话交接摘要并写入 SESSION_HANDOFF 锚点，后续对话仅从此锚点往后发送（KV Cache 友好）
     */
    suspend fun performSessionHandoff(isAuto: Boolean = false): Result<ChatMessageEntity> {
        val recentAsc = chatMessageDao.getRecentMessagesDesc(CONTEXT_HISTORY_LIMIT).reversed()
        val lastHandoffIdx = recentAsc.indexOfLast { it.cardType == ChatCardType.SESSION_HANDOFF }
        val activeSlice = if (lastHandoffIdx >= 0) {
            recentAsc.subList(lastHandoffIdx + 1, recentAsc.size)
        } else {
            recentAsc
        }

        val todoTasks = runCatching {
            scheduleRepository.observeAllTasks().first().filter { it.status == TaskStatus.TODO }
        }.getOrDefault(emptyList())

        val recentNotes = activeSlice
            .filter { (it.role == "user" || it.role == "assistant") && !it.content.isNullOrBlank() }
            .takeLast(4)
            .map { msg ->
                val who = if (msg.role == "user") "用户" else "助手"
                val snippet = msg.content!!.replace("\n", " ").trim().take(80)
                "- $who：$snippet"
            }

        val groupedCounts = todoTasks
            .filter { !it.projectGroup.isNullOrBlank() }
            .groupBy { it.projectGroup!!.trim() }
            .map { (name, list) -> "$name(${list.size}项)" }

        val topTodos = todoTasks.take(10).map { t ->
            val timePart = t.scheduledTime?.takeIf { it.isNotBlank() }?.let { " $it" } ?: ""
            val groupPart = t.projectGroup?.takeIf { it.isNotBlank() }?.let { " [$it]" } ?: ""
            "- ${t.scheduledDate}$timePart · ${t.title}$groupPart"
        }

        val header = if (isAuto) {
            "【会话已自动交接】当前活跃上下文已达到 $AUTO_HANDOFF_THRESHOLD_PERCENT% 阈值，以下为当前未完成事项与近期要点，后续对话将以此为新起点（历史记录已归档保留）："
        } else {
            "【会话已交接】以下为当前未完成事项与近期要点，后续对话将以此为新起点（历史记录已归档保留）："
        }

        val summary = buildString {
            appendLine(header)
            appendLine()
            appendLine("**未完成待办总数**：${todoTasks.size} 项")
            if (groupedCounts.isNotEmpty()) {
                appendLine("**活跃项目组**：${groupedCounts.joinToString("、")}")
            }
            if (topTodos.isNotEmpty()) {
                appendLine("**近期待办摘录**：")
                topTodos.forEach { appendLine(it) }
                if (todoTasks.size > topTodos.size) {
                    appendLine("- ...其余 ${todoTasks.size - topTodos.size} 项可随时调用工具查询")
                }
            }
            if (recentNotes.isNotEmpty()) {
                appendLine()
                appendLine("**交接前近期对话要点**：")
                recentNotes.forEach { appendLine(it) }
            }
        }.trim()

        val handoffEntity = ChatMessageEntity(
            role = "assistant",
            content = summary,
            cardType = ChatCardType.SESSION_HANDOFF
        )
        val insertedId = chatMessageDao.insert(handoffEntity)
        return Result.success(handoffEntity.copy(id = insertedId))
    }

    /**
     * 发送用户消息（支持图片与文件附件），自动路由到云端或本地引擎
     */
    /** Immediately clears partial output when the user stops generation. */
    fun cancelStreaming() {
        _streamingContent.value = ""
    }

    suspend fun sendUserMessage(
        userText: String,
        attachments: List<ChatAttachment> = emptyList(),
        mode: ChatMode = ChatMode.SCHEDULE,
        preProcessedAttachments: Map<String, ProcessedAttachment> = emptyMap(),
        onLocalOutput: (String) -> Unit = {},
        onLocalStage: (String) -> Unit = {}
    ): Result<ChatMessageEntity> {
        val isActivityCheck = mode == ChatMode.ACTIVITY_CHECK
        val rawTrimmed = userText.trim()
        if (rawTrimmed.isBlank() && attachments.isEmpty()) {
            return Result.failure(IllegalArgumentException("消息内容不能为空"))
        }
        val effectiveText = rawTrimmed.ifBlank {
            if (isActivityCheck) {
                "请分析我上传的活动通知图片/文件内容，结合我的课表和固定日程判断是否可以参加（仅判断，不要添加任务）。"
            } else {
                "请分析我上传的图片/文件内容，提取其中的关键待办、时间或 DDL，结合我的课表合理排期。"
            }
        }

        val config = appPreferences.getConfig()
        val processed = try {
            attachments.mapNotNull { att ->
                if (!config.useLocalModel && !isActivityCheck && !att.isImage) {
                    requireNotNull(attachmentProcessor).workspace.importFile(att)
                } else preProcessedAttachments[att.uriString] ?: attachmentProcessor?.process(att)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = "附件读取失败，请检查文件大小和访问权限后重试。"
            chatMessageDao.insert(ChatMessageEntity(role = "assistant", content = error))
            return Result.failure(e)
        }
        val modePrefix = if (isActivityCheck) "[活动评估] " else ""
        val displayContent = if (processed.isEmpty()) {
            "$modePrefix$effectiveText"
        } else {
            val tags = processed.joinToString(" ") { "[附件: ${it.displayName}]" }
            "$modePrefix$tags\n$effectiveText"
        }

        if (config.useLocalModel && localScheduleAgent != null) {
            val combinedForLocal = buildCombinedTextWithAttachments(effectiveText, processed)
            return localScheduleAgent.sendUserMessage(
                userText = combinedForLocal,
                mode = mode,
                displayContent = displayContent,
                allowQuickReply = attachments.isEmpty(), onOutput = onLocalOutput, onStage = onLocalStage
            )
        }
        if (config.apiKey.isBlank()) {
            val errMsg = "尚未配置 API Key，请先前往「设置」完成 BYOK 模型配置，或切换为「本地离线 AI」模式。"
            chatMessageDao.insert(ChatMessageEntity(role = "user", content = displayContent))
            chatMessageDao.insert(ChatMessageEntity(role = "assistant", content = errMsg))
            return Result.failure(IllegalStateException(errMsg))
        }

        // 1. 持久化展示给用户的精简消息（含模式标签与附件名标签）
        val userMsgId = chatMessageDao.insert(
            ChatMessageEntity(
                role = "user",
                content = displayContent
            )
        )

        val imageUrls = processed.mapNotNull { it.imageBase64DataUrl }
        val textWithExtractedDocs = buildCombinedTextWithAttachments(effectiveText, processed)
        val affectedTaskIds = linkedSetOf<Long>()
        val tools = ToolRegistry.getToolDefinitions(
            enableWebSearch = config.webSearchEnabled,
            readOnly = isActivityCheck
        )
        val systemPrompt = when (mode) {
            ChatMode.SCHEDULE -> PromptTemplates.buildMainSystemPrompt(
                today = LocalDate.now(),
                nowTime = LocalTime.now(),
                teachingWeek = scheduleRepository.calculateTeachingWeek(LocalDate.now(), config.semesterStartDate),
                customPersona = config.customSystemPrompt
            )
            ChatMode.ACTIVITY_CHECK -> PromptTemplates.buildActivityCheckSystemPrompt(
                today = LocalDate.now(),
                nowTime = LocalTime.now(),
                teachingWeek = scheduleRepository.calculateTeachingWeek(LocalDate.now(), config.semesterStartDate)
            )
        }
        val readOnlyAllowedTools = setOf(
            ToolRegistry.TOOL_GET_SCHEDULE_AND_TASKS,
            ToolRegistry.TOOL_WEB_SEARCH
        )
        val balanceBefore = cloudUsageTracker?.state?.value?.totalBalance
        var turnPromptTokens = 0
        var turnCompletionTokens = 0
        var turnCacheHitTokens = 0

        // 2. 多轮 Agent Loop（最多 5 轮工具调用，防止死循环）
        try {
            var visionFallbackToTextOnly = false
            for (round in 1..MAX_TOOL_ROUNDS) {
                _streamingContent.value = ""
                val requestMessages = buildConversationContext(config, mode, systemPrompt).toMutableList()
                // 每轮保留文件索引和图片识别信息
                if (processed.isNotEmpty()) {
                    val lastIdx = requestMessages.indexOfLast { it.role == "user" }
                    if (lastIdx >= 0) {
                        requestMessages[lastIdx] = if (round == 1 && imageUrls.isNotEmpty() && !visionFallbackToTextOnly) {
                            OpenAiMessage.multimodal(textWithExtractedDocs, imageUrls)
                        } else {
                            OpenAiMessage.text("user", textWithExtractedDocs)
                        }
                    }
                }
                val allowTools = round < MAX_TOOL_ROUNDS

                var responseResult = callCloudWithRetry(
                    config = config,
                    messages = requestMessages,
                    useTools = allowTools,
                    tools = if (allowTools) tools else null
                )
                // 若云端模型不支持 Vision 图片输入（常见 HTTP 400），自动降级为纯文本 + OCR 识别结果重试
                if (responseResult.isFailure && round == 1 && imageUrls.isNotEmpty() && !visionFallbackToTextOnly) {
                    visionFallbackToTextOnly = true
                    _streamingContent.value = ""
                    val lastIdx = requestMessages.indexOfLast { it.role == "user" }
                    if (lastIdx >= 0) {
                        requestMessages[lastIdx] = OpenAiMessage.text("user", textWithExtractedDocs)
                        responseResult = callCloudWithRetry(
                            config = config,
                            messages = requestMessages,
                            useTools = allowTools,
                            tools = if (allowTools) tools else null
                        )
                    }
                }

                // 三层防爆盾兜底：若仍因上下文/Token 超限失败，精简为仅 system + 最新 user（截断至 12,000 字）无感重试一次
                if (responseResult.isFailure) {
                    val errMsg = responseResult.exceptionOrNull()?.message.orEmpty().lowercase()
                    val isContextOverflow = errMsg.contains("context") ||
                        errMsg.contains("token") ||
                        errMsg.contains("too long") ||
                        errMsg.contains("maximum")
                    if (isContextOverflow) {
                        _streamingContent.value = ""
                        val sysMsg = requestMessages.firstOrNull { it.role == "system" }
                        val compactUserText = textWithExtractedDocs.take(12_000)
                        val compactMessages = buildList {
                            if (sysMsg != null) add(sysMsg)
                            add(OpenAiMessage.text("user", compactUserText))
                        }
                        responseResult = callCloudWithRetry(
                            config = config,
                            messages = compactMessages,
                            useTools = allowTools,
                            tools = if (allowTools) tools else null
                        )
                    }
                }

                val outcome = responseResult.getOrElse { err ->
                    val errEntity = ChatMessageEntity(
                        role = "assistant",
                        content = "请求失败：${err.message ?: "未知错误"}"
                    )
                    chatMessageDao.insert(errEntity)
                    return Result.failure(err)
                }
                outcome.usage?.let { u ->
                    turnPromptTokens += u.promptTokens
                    turnCompletionTokens += u.completionTokens
                    turnCacheHitTokens += u.resolvedCacheHitTokens
                }
                val responseMsg = outcome.message

                val toolCalls = responseMsg.toolCalls.orEmpty()
                if (toolCalls.isEmpty()) {
                    if (turnPromptTokens + turnCompletionTokens > 0) {
                        cloudUsageTracker?.recordTurnUsage(
                            modelName = config.modelName,
                            promptTokens = turnPromptTokens,
                            completionTokens = turnCompletionTokens,
                            cacheHitTokens = turnCacheHitTokens,
                            balanceBefore = balanceBefore
                        )
                    }
                    // 3. 模型给出最终自然语言回复：挂载本轮受影响的待办卡片（活动评估模式永不挂载）
                    val hasCard = !isActivityCheck && affectedTaskIds.isNotEmpty()
                    val finalMessage = ChatMessageEntity(
                        role = "assistant",
                        content = responseMsg.textContent?.takeIf { it.isNotBlank() } ?: "已为你完成处理。",
                        cardType = if (hasCard) ChatCardType.GENERATED_TASKS else ChatCardType.NONE,
                        cardPayloadJson = if (hasCard) {
                            json.encodeToString(GeneratedTasksCardPayload(affectedTaskIds.toList()))
                        } else {
                            null
                        }
                    )
                    val insertedId = chatMessageDao.insert(finalMessage)
                    val updatedRecent = chatMessageDao.getRecentMessagesDesc(CONTEXT_HISTORY_LIMIT).reversed()
                    val usageInfo = estimateContextUsage(
                        allMessages = updatedRecent,
                        modelName = config.modelName,
                        lastPromptTokens = turnPromptTokens,
                        lastCompletionTokens = turnCompletionTokens,
                        lastTurnTimestamp = System.currentTimeMillis()
                    )
                    if (usageInfo.percent >= AUTO_HANDOFF_THRESHOLD_PERCENT) {
                        performSessionHandoff(isAuto = true)
                    }
                    return Result.success(finalMessage.copy(id = insertedId))
                }

                // 4. 模型发起了工具调用：先持久化 assistant(tool_calls) 消息
                chatMessageDao.insert(
                    ChatMessageEntity(
                        role = "assistant",
                        content = responseMsg.textContent,
                        toolCallsJson = json.encodeToString(toolCalls)
                    )
                )

                // 5. 逐个执行本地工具并持久化 role="tool" 结果（活动评估模式严格拦截任何写库工具）
                for (call in toolCalls) {
                    val execResult = if (isActivityCheck && call.function.name !in readOnlyAllowedTools) {
                        ToolExecutionResult(
                            toolCallId = call.id,
                            toolName = call.function.name,
                            resultJson = """{"status":"blocked","message":"当前处于活动评估只读模式，禁止新增、修改、删除任务或设置闹钟，请直接回复判断结果。"}"""
                        )
                    } else {
                        toolExecutor.execute(
                            toolCallId = call.id,
                            toolName = call.function.name,
                            argumentsJson = call.function.arguments
                        )
                    }
                    affectedTaskIds.addAll(execResult.affectedTaskIds)

                    chatMessageDao.insert(
                        ChatMessageEntity(
                            role = "tool",
                            content = execResult.resultJson,
                            toolCallId = execResult.toolCallId,
                            toolName = execResult.toolName
                        )
                    )
                }
            }

            if (turnPromptTokens + turnCompletionTokens > 0) {
                cloudUsageTracker?.recordTurnUsage(
                    modelName = config.modelName,
                    promptTokens = turnPromptTokens,
                    completionTokens = turnCompletionTokens,
                    cacheHitTokens = turnCacheHitTokens,
                    balanceBefore = balanceBefore
                )
            }
            val fallback = ChatMessageEntity(
                role = "assistant",
                content = "本次工具调用轮次已达上限，已执行的操作均已保存到本地数据库。"
            )
            chatMessageDao.insert(fallback)
            return Result.success(fallback)
        } catch (e: CancellationException) {
            val partial = _streamingContent.value.trim()
            withContext(NonCancellable) {
                val stoppedText = if (partial.isNotBlank()) {
                    "$partial\n\n（已停止生成）"
                } else {
                    "已停止生成。"
                }
                chatMessageDao.insert(
                    ChatMessageEntity(
                        role = "assistant",
                        content = stoppedText
                    )
                )
            }
            throw e
        } finally {
            _streamingContent.value = ""
        }
    }

    /**
     * 设置页“测试连通性”接口
     */
    suspend fun testConnection(
        baseUrl: String,
        apiKey: String,
        modelName: String
    ): Result<String> {
        if (apiKey.isBlank()) {
            return Result.failure(IllegalArgumentException("请先填写 API Key"))
        }
        val tempConfig = AppConfig(
            apiBaseUrl = baseUrl,
            apiKey = apiKey,
            modelName = modelName
        )
        val probeMessages = listOf(
            OpenAiMessage.text(role = "user", content = "请回复：连接成功")
        )
        val startedAt = System.currentTimeMillis()
        return callCloudWithRetry(tempConfig, probeMessages, useTools = false, tools = null)
            .map { outcome ->
                val elapsed = System.currentTimeMillis() - startedAt
                val reply = outcome.message.textContent?.trim()?.take(60) ?: "连接成功"
                "$reply（${elapsed} ms）"
            }
    }

    private fun cloudErrorMessage(code: Int, body: String): String = cloudErrorText(code, body)

    /**
     * 从 OpenAI 兼容 API 自动拉取可用模型列表 (GET /v1/models)
     */
    suspend fun fetchAvailableModels(baseUrl: String, apiKey: String): Result<List<String>> {
        if (apiKey.isBlank()) {
            return Result.failure(IllegalArgumentException("请先填写 API Key"))
        }
        val url = OpenAiClientFactory.resolveModelsUrl(baseUrl)
        return try {
            val response = apiService.listModels(
                fullModelsUrl = url,
                authorization = "Bearer ${apiKey.trim()}"
            )
            if (!response.isSuccessful) {
                val hint = when (response.code()) {
                    401 -> "API Key 无效或已过期 (HTTP 401)"
                    404 -> "该服务商不支持 /models 接口 (HTTP 404)"
                    else -> "获取模型列表失败 (HTTP ${response.code()})"
                }
                return Result.failure(IOException(hint))
            }
            val models = response.body()?.data.orEmpty()
                .map { it.id.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .sorted()
            if (models.isEmpty()) {
                Result.failure(IllegalStateException("接口返回的模型列表为空，请手动填写"))
            } else {
                Result.success(models)
            }
        } catch (e: SocketTimeoutException) {
            Result.failure(IOException("获取模型列表超时，请检查网络", e))
        } catch (e: Exception) {
            Result.failure(IOException("获取模型列表失败：${e.message}", e))
        }
    }

    /**
     * 调用 BYOK 模型将杂乱的教务网页文本解析为标准 CourseEntity 列表（供 Phase 3 WebView/粘贴导入调用）
     */
    suspend fun parseCoursesFromRawText(rawContent: String): Result<List<CourseEntity>> {
        val config = appPreferences.getConfig()
        if (config.useLocalModel) return Result.failure(IllegalStateException("本地模式已关闭云端请求"))
        if (config.apiKey.isBlank()) {
            return Result.failure(IllegalStateException("请先在设置中配置 BYOK 模型 API Key"))
        }
        // 截断超长网页内容，避免超出上下文窗口
        val truncated = rawContent.trim().take(28_000)
        val messages = listOf(
            OpenAiMessage.text(role = "system", content = PromptTemplates.COURSE_EXTRACTION_SYSTEM_PROMPT),
            OpenAiMessage.text(role = "user", content = truncated)
        )
        val reply = callLlm(config, messages, useTools = false, tools = null)
            .getOrElse { return Result.failure(it) }

        val content = reply.message.textContent.orEmpty()
        return runCatching {
            val jsonArrayStr = extractJsonArray(content)
            json.decodeFromString<List<CourseEntity>>(jsonArrayStr)
        }.fold(
            onSuccess = { Result.success(it) },
            onFailure = { Result.failure(IllegalStateException("AI 返回的课表 JSON 解析失败：${it.message}")) }
        )
    }

    /**
     * 调用 BYOK 模型执行通用的纯 JSON 推理（供 Phase 3 每日流转 PROJECT 重排复用）
     */
    suspend fun requestRawJsonCompletion(systemPrompt: String, userPrompt: String): Result<String> {
        val config = appPreferences.getConfig()
        if (config.useLocalModel) return Result.failure(IllegalStateException("本地模式已关闭云端请求"))
        if (config.apiKey.isBlank()) {
            return Result.failure(IllegalStateException("未配置 API Key"))
        }
        val messages = listOf(
            OpenAiMessage.text(role = "system", content = systemPrompt),
            OpenAiMessage.text(role = "user", content = userPrompt)
        )
        return callLlm(config, messages, useTools = false, tools = null)
            .map { extractJsonArray(it.message.textContent.orEmpty()) }
    }

    private fun buildCombinedTextWithAttachments(
        userText: String,
        attachments: List<ProcessedAttachment>
    ): String {
        if (attachments.isEmpty()) return userText
        val sb = StringBuilder(userText)
        attachments.forEach { att ->
            sb.append("\n\n【附件: ").append(att.displayName).append("】\n")
            if (att.extractedText.isNotBlank()) {
                sb.append(att.extractedText)
            } else if (att.isImage) {
                sb.append("(图片未识别出明显文字，请直接查看图片内容)")
            }
        }
        return sb.toString()
    }

    // ==================== 内部辅助方法 ====================

    private suspend fun buildConversationContext(
        config: AppConfig,
        mode: ChatMode = ChatMode.SCHEDULE,
        systemPromptOverride: String? = null
    ): List<OpenAiMessage> {
        val today = LocalDate.now()
        val week = scheduleRepository.calculateTeachingWeek(today, config.semesterStartDate)
        val systemPrompt = systemPromptOverride ?: when (mode) {
            ChatMode.SCHEDULE -> PromptTemplates.buildMainSystemPrompt(
                today = today,
                nowTime = LocalTime.now(),
                teachingWeek = week,
                customPersona = config.customSystemPrompt
            )
            ChatMode.ACTIVITY_CHECK -> PromptTemplates.buildActivityCheckSystemPrompt(
                today = today,
                nowTime = LocalTime.now(),
                teachingWeek = week
            )
        }

        val rawRecentAsc = chatMessageDao.getRecentMessagesDesc(CONTEXT_HISTORY_LIMIT).reversed()
        val lastHandoffIdx = rawRecentAsc.indexOfLast { it.cardType == ChatCardType.SESSION_HANDOFF }
        val recentAsc = if (lastHandoffIdx >= 0) {
            rawRecentAsc.subList(lastHandoffIdx, rawRecentAsc.size)
        } else {
            rawRecentAsc
        }

        // 1. 清洗截断边界与中断残留的 tool_calls / tool 配对，打包为完整消息组
        val groups = mutableListOf<List<ChatMessageEntity>>()
        var i = 0
        while (i < recentAsc.size) {
            val entity = recentAsc[i]
            if (entity.role == "tool") {
                i++
                continue
            }
            val parsedToolCalls: List<ToolCallDto>? = entity.toolCallsJson?.let { raw ->
                runCatching { json.decodeFromString<List<ToolCallDto>>(raw) }.getOrNull()
            }?.takeIf { it.isNotEmpty() }

            if (entity.role == "assistant" && parsedToolCalls != null) {
                val expectedIds = parsedToolCalls.map { it.id }.toSet()
                val collectedTools = mutableListOf<ChatMessageEntity>()
                var j = i + 1
                while (j < recentAsc.size && recentAsc[j].role == "tool") {
                    collectedTools.add(recentAsc[j])
                    j++
                }
                val matchedIds = collectedTools.mapNotNull { it.toolCallId }.toSet()
                if (expectedIds.all { it in matchedIds } && collectedTools.isNotEmpty()) {
                    groups.add(listOf(entity) + collectedTools)
                } else if (!entity.content.isNullOrBlank()) {
                    groups.add(listOf(entity.copy(toolCallsJson = null)))
                }
                i = j
            } else {
                groups.add(listOf(entity))
                i++
            }
        }

        // 2. 折叠较早历史中的超长工具返回值（保留当前轮次全部工具输出）
        val lastToolGroupIdx = groups.indexOfLast { grp -> grp.size > 1 && grp.first().role == "assistant" }
        val currentTurn = groups.indexOfLast { it.first().role == "user" }
        val compactedGroups = groups.mapIndexed { idx, grp ->
            if (idx < lastToolGroupIdx && idx < currentTurn && grp.size > 1) {
                grp.map { msg ->
                    val raw = msg.content.orEmpty()
                    if (msg.role == "tool" && raw.length > OLD_TOOL_RESULT_MAX_CHARS) {
                        msg.copy(content = raw.take(400) + "\n...(历史工具输出已折叠以节省上下文)")
                    } else {
                        msg
                    }
                }
            } else {
                grp
            }
        }

        // 3. 按模型真实上下文窗口字符预算从新到旧装填消息组，保证最后一组必定保留
        val dynamicBudget = (resolveModelContextWindowTokens(config.modelName) * 1.8)
            .toInt()
            .coerceAtMost(240_000)
        var charBudget = dynamicBudget - systemPrompt.length
        val selectedGroups = ArrayDeque<List<ChatMessageEntity>>()
        for (idx in compactedGroups.indices.reversed()) {
            val grp = compactedGroups[idx]
            val grpChars = grp.sumOf { (it.content?.length ?: 0) + (it.toolCallsJson?.length ?: 0) + 32 }
            val isLatest = idx == compactedGroups.lastIndex
            if (isLatest || charBudget - grpChars >= 0) {
                selectedGroups.addFirst(grp)
                charBudget -= grpChars
            } else {
                break
            }
        }

        val result = mutableListOf(OpenAiMessage.text(role = "system", content = systemPrompt))
        for (grp in selectedGroups) {
            for (entity in grp) {
                val parsedToolCalls: List<ToolCallDto>? = entity.toolCallsJson?.let { raw ->
                    runCatching { json.decodeFromString<List<ToolCallDto>>(raw) }.getOrNull()
                }
                result.add(
                    OpenAiMessage.text(
                        role = entity.role,
                        content = entity.content,
                        toolCalls = parsedToolCalls,
                        toolCallId = entity.toolCallId,
                        name = entity.toolName
                    )
                )
            }
        }
        return result
    }

    private suspend fun callLlmStreaming(
        config: AppConfig,
        messages: List<OpenAiMessage>,
        useTools: Boolean,
        tools: List<com.chronos.ai.data.remote.dto.ToolDefinition>?
    ): Result<LlmCallOutcome> = withContext(Dispatchers.IO) {
        val url = OpenAiClientFactory.resolveChatCompletionsUrl(config.apiBaseUrl)
        val reqObj = ChatCompletionRequest(
            model = config.modelName,
            messages = messages,
            tools = if (useTools) tools else null,
            toolChoice = if (useTools) "auto" else null,
            stream = true,
            streamOptions = StreamOptionsDto(includeUsage = true)
        )
        val reqBody = json.encodeToString(reqObj)
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        val httpRequest = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${config.apiKey}")
            .header("Accept", "text/event-stream")
            .post(reqBody)
            .build()

        val call = okHttpClient.newCall(httpRequest)
        val cancelHandle = coroutineContext.job.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                call.cancel()
            }
        }
        var failure: Throwable? = null
        val sseResult = try {
            runCatching {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val errBody = resp.body?.string().orEmpty()
                        throw IOException(cloudErrorMessage(resp.code, errBody))
                    }
                    val contentType = resp.header("Content-Type").orEmpty()
                    val body = resp.body ?: return@runCatching null
                    if (!contentType.contains("event-stream", ignoreCase = true) &&
                        contentType.contains("application/json", ignoreCase = true)
                    ) {
                        return@runCatching null
                    }

                    val textBuilder = StringBuilder()
                    val toolBuilders = sortedMapOf<Int, Triple<StringBuilder, StringBuilder, StringBuilder>>()
                    var finalUsage: TokenUsageDto? = null

                    body.source().let { source ->
                        val reader = source.inputStream().bufferedReader(Charsets.UTF_8)
                        while (isActive) {
                            val line = reader.readLine() ?: break
                            val trimmed = line.trim()
                            if (!trimmed.startsWith("data:")) continue
                            val dataPayload = trimmed.removePrefix("data:").trim()
                            if (dataPayload == "[DONE]" || dataPayload.isBlank()) continue

                            runCatching {
                                val chunk = json.parseToJsonElement(dataPayload).jsonObject
                                chunk["usage"]?.let { usageElem ->
                                    runCatching {
                                        json.decodeFromJsonElement(TokenUsageDto.serializer(), usageElem)
                                    }.getOrNull()?.let { finalUsage = it }
                                }
                                val choices = chunk["choices"]?.jsonArray ?: return@runCatching
                                val firstChoice = choices.firstOrNull()?.jsonObject ?: return@runCatching
                                val delta = firstChoice["delta"]?.jsonObject ?: return@runCatching

                                val contentPart = (delta["content"] as? JsonPrimitive)?.contentOrNull
                                if (!contentPart.isNullOrEmpty()) {
                                    textBuilder.append(contentPart)
                                    _streamingContent.value = textBuilder.toString()
                                }

                                val toolCallDeltas = delta["tool_calls"]?.let {
                                    runCatching { it.jsonArray }.getOrNull()
                                }
                                toolCallDeltas?.forEach { tcElem ->
                                    val tcObj = tcElem.jsonObject
                                    val idx = (tcObj["index"] as? JsonPrimitive)?.intOrNull ?: 0
                                    val triple = toolBuilders.getOrPut(idx) {
                                        Triple(StringBuilder(), StringBuilder(), StringBuilder())
                                    }
                                    (tcObj["id"] as? JsonPrimitive)?.contentOrNull?.let { triple.first.append(it) }
                                    val fnObj = tcObj["function"]?.let { runCatching { it.jsonObject }.getOrNull() }
                                    (fnObj?.get("name") as? JsonPrimitive)?.contentOrNull?.let { triple.second.append(it) }
                                    (fnObj?.get("arguments") as? JsonPrimitive)?.contentOrNull?.let { triple.third.append(it) }
                                }
                            }
                        }
                    }

                    if (!isActive) throw CancellationException("User cancelled generation")

                    val toolCalls = toolBuilders.entries.mapNotNull { (idx, triple) ->
                        val fnName = triple.second.toString()
                        if (fnName.isBlank()) return@mapNotNull null
                        val callId = triple.first.toString().ifBlank { "call_stream_$idx" }
                        ToolCallDto(
                            id = callId,
                            type = "function",
                            function = FunctionCallDto(
                                name = fnName,
                                arguments = triple.third.toString().ifBlank { "{}" }
                            )
                        )
                    }.takeIf { it.isNotEmpty() }

                    val finalText = textBuilder.toString().takeIf { it.isNotBlank() }
                    if (finalText == null && toolCalls == null) {
                        throw IOException("云端模型未返回可用内容，请重试或更换模型")
                    } else {
                        LlmCallOutcome(
                            message = OpenAiMessage.text(
                                role = "assistant",
                                content = finalText,
                                toolCalls = toolCalls
                            ),
                            usage = finalUsage
                        )
                    }
                }
            }.onFailure { err ->
                if (err is CancellationException || !isActive) {
                    throw CancellationException("User cancelled generation", err)
                }
                failure = err
            }.getOrNull()
        } finally {
            cancelHandle.dispose()
        }

        if (!isActive) throw CancellationException("User cancelled generation")

        if (sseResult != null) {
            Result.success(sseResult)
        } else {
            val err = failure
            if (err is IOException) {
                _streamingContent.value = ""
                Result.failure(err)
            } else {
                _streamingContent.value = ""
                callLlm(config, messages, useTools, tools)
            }
        }
    }

    /** Retries are only for transport errors, rate limits and server-side failures. */
    private fun isRetryableCloudError(error: Throwable): Boolean = isRetryableCloudFailure(error)

    private suspend fun callCloudWithRetry(
        config: AppConfig,
        messages: List<OpenAiMessage>,
        useTools: Boolean,
        tools: List<com.chronos.ai.data.remote.dto.ToolDefinition>?
    ): Result<LlmCallOutcome> {
        var last: Throwable? = null
        var attempt = 1
        while (attempt <= MAX_CLOUD_ATTEMPTS) {
            val result = callLlmStreaming(config, messages, useTools, tools)
            if (result.isSuccess) return result
            last = result.exceptionOrNull()
            if (attempt == MAX_CLOUD_ATTEMPTS || last == null || !isRetryableCloudError(last)) break
            delay(INITIAL_BACKOFF_MS * (1L shl (attempt - 1)))
            attempt++
        }
        return Result.failure(last ?: IOException("云端请求失败"))
    }

    private suspend fun callLlm(
        config: AppConfig,
        messages: List<OpenAiMessage>,
        useTools: Boolean,
        tools: List<com.chronos.ai.data.remote.dto.ToolDefinition>?
    ): Result<LlmCallOutcome> {
        val url = OpenAiClientFactory.resolveChatCompletionsUrl(config.apiBaseUrl)
        val request = ChatCompletionRequest(
            model = config.modelName,
            messages = messages,
            tools = if (useTools) tools else null,
            toolChoice = if (useTools) "auto" else null
        )

        return try {
            val response = apiService.createChatCompletion(
                fullEndpointUrl = url,
                authorization = "Bearer ${config.apiKey}",
                request = request
            )
            if (!response.isSuccessful) {
                val errBody = response.errorBody()?.string()?.take(300).orEmpty()
                return Result.failure(IOException(cloudErrorMessage(response.code(), errBody)))
            }

            val body = response.body()
                ?: return Result.failure(IOException("模型返回空响应体"))
            body.error?.message?.let { errMsg ->
                return Result.failure(IOException("API 错误: $errMsg"))
            }
            val message = body.choices.firstOrNull()?.message
                ?: return Result.failure(IOException("模型响应中未包含 choices[0].message"))

            Result.success(LlmCallOutcome(message = message, usage = body.usage))
        } catch (e: CancellationException) {
            throw e
        } catch (e: SocketTimeoutException) {
            Result.failure(IOException("请求超时，请检查网络或切换响应更快的模型", e))
        } catch (e: IOException) {
            Result.failure(IOException("网络连接失败：${e.message}", e))
        } catch (e: Exception) {
            Result.failure(IllegalStateException("解析模型响应异常：${e.message}", e))
        }
    }

    /**
     * 容错提取被 Markdown 代码块或前后说明文字包裹的 JSON 数组
     */
    private fun extractJsonArray(raw: String): String {
        val start = raw.indexOf('[')
        val end = raw.lastIndexOf(']')
        if (start != -1 && end > start) {
            return raw.substring(start, end + 1)
        }
        return raw.trim()
    }
}
