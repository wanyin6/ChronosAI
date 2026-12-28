package com.chronos.ai.ai

import com.chronos.ai.ai.local.LocalScheduleAgent
import com.chronos.ai.data.local.dao.ChatMessageDao
import com.chronos.ai.data.local.datastore.AppConfig
import com.chronos.ai.data.local.datastore.AppPreferences
import com.chronos.ai.data.local.entity.ChatCardType
import com.chronos.ai.data.local.entity.ChatMessageEntity
import com.chronos.ai.data.local.entity.CourseEntity
import com.chronos.ai.data.local.entity.TaskStatus
import com.chronos.ai.data.local.entity.CHRONOS_TURN_WRITE_COMMITTED_MARKER
import com.chronos.ai.data.local.entity.hasCommittedTurnWrites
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
import kotlinx.coroutines.flow.update
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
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

internal object PrivacyPrompt {
    const val NOTE =
        "【本地隐私占位符】形如 {{PHONE_ABC123_1}} 的字符串是应用在发送前替换的占位符，不是真实数据。请把它们当作同一个实体保持一致，不要猜测、补全或拒绝回答。需要写入任务、文件或搜索参数时原样返回对应占位符；最终回答也可使用占位符，应用会在本机还原。图片与原始文件在开启隐私脱敏时不会外发，只会发送可识别的本地 OCR 文字。"
}

data class ContextUsageInfo(
    val usedTokens: Int = 0,
    val maxTokens: Int = 128_000,
    val percent: Int = 0,
    val activeMessageCount: Int = 0,
    val isEstimated: Boolean = true,
    val lastTurnInputTokens: Int = usedTokens,
    val lastTurnOutputTokens: Int = 0
)

/**
 * AI 对话与多轮 Tool Calling 编排引擎 (Agent Loop)
 */
internal fun isRetryableCloudFailure(error: Throwable): Boolean {
    if (error is CloudHttpException) {
        return error.statusCode == 408 || error.statusCode == 409 || error.statusCode == 425 ||
            error.statusCode == 429 || error.statusCode in 500..599
    }
    val text = (error.message ?: "").lowercase(Locale.ROOT)
    val status = Regex("\\bhttp (\\d{3})\\b").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
    if (status != null) {
        return status in 500..599 || status in setOf(408, 409, 425, 429)
    }
    if (text.contains("api key") || text.contains("api 密钥") || text.contains("接口地址") ||
        text.contains("模型名") || text.contains("协议要求") || text.contains("内容过大")) return false
    return text.contains("timeout") || text.contains("超时") || text.contains("connect") ||
        text.contains("连接失败") || text.contains("网络") || text.contains("connection reset") ||
        text.contains("econnreset") || text.contains("unexpected end of stream")
}

internal fun cloudErrorText(code: Int, body: String): String {
    val clean = body.replace(Regex("\\s+"), " ").trim().take(180)
    val hint = cloudErrorHint(code)
    return if (clean.isBlank()) hint else "$hint · $clean"
}

/** Status-based advice contains no provider text and is safe to show with redaction enabled. */
internal fun cloudErrorHint(code: Int): String = when (code) {
        400 -> "请求参数不被模型接受，请检查模型是否支持图片、流式输出或工具调用 (HTTP 400)"
        401, 403 -> "API Key 无效、已过期或没有该模型权限 (HTTP $code)"
        404 -> "接口地址或模型名不存在，请检查 Base URL 与 Model Name，必要时点「获取模型」 (HTTP 404)"
        408 -> "服务商处理超时，请稍后重试或换用更快的模型 (HTTP 408)"
        409 -> "请求与同一对话中的前一次操作冲突，请稍后重试 (HTTP 409)"
        413 -> "请求内容过大，请缩短附件或开启新会话交接 (HTTP 413)"
        422 -> "模型拒绝了对当前输入的处理，请检查内容、图片或参数 (HTTP 422)"
        429 -> "请求过于频繁或额度不足，请稍后重试 (HTTP 429)"
        500, 502, 503, 504 -> "服务商暂时不可用，请稍后重试 (HTTP $code)"
        else -> "服务商返回错误 HTTP $code"
    }

/** Never echo a credential that a provider may have reflected in an error body. */
internal fun redactSecret(body: String, secret: String): String =
    if (secret.isBlank()) body else body.replace(secret, "[已隐藏]")

/** Conservative token estimate for mixed Chinese and English prompts. */
internal fun estimatePromptTokens(text: String): Int = text.sumOf { ch ->
    when {
        ch.isWhitespace() -> 0.15
        ch.code < 128 -> 0.3
        else -> 1.1
    }
}.toInt().coerceAtLeast(1)

internal fun estimatePromptTokens(messages: List<OpenAiMessage>): Int {
    val perMessage = messages.sumOf { msg ->
        val textTokens = msg.textContent?.let(::estimatePromptTokens)?.takeIf { it > 0 } ?: 0
        val imageTokens = (msg.content as? JsonArray)?.fold(0) { total, part ->
            val type = runCatching { part.jsonObject["type"].toString() }.getOrNull()
            total + if (type != null && type.contains("image")) 512 else 0
        } ?: 0
        val toolTokens = msg.toolCalls.orEmpty().sumOf { call ->
            estimatePromptTokens(call.function.name + call.function.arguments)
        }
        textTokens + imageTokens + toolTokens + 8
    }
    return (perMessage + 24).coerceAtLeast(1)
}

/** Removes local-only retry safety markers before any model request. */
internal fun sanitizeForPrompt(content: String?): String? =
    content?.replace(CHRONOS_TURN_WRITE_COMMITTED_MARKER, "")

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

    private val _lastRequestInputTokens = MutableStateFlow(0)
    val lastRequestInputTokens: StateFlow<Int> = _lastRequestInputTokens.asStateFlow()

    private data class LlmCallOutcome(
        val message: OpenAiMessage,
        val usage: TokenUsageDto?
    )

    private class PrivacyExchange(val redactor: PrivacyRedactor) {
        fun redactOutbound(message: OpenAiMessage): OpenAiMessage = redactor.redactMessage(message)

        fun restoreInbound(message: OpenAiMessage): OpenAiMessage = redactor.restoreMessage(message)

        fun visibleStream(raw: String, flush: Boolean = false): String =
            redactor.restoreVisiblePrefix(raw, flush)

        fun redactTools(definitions: List<com.chronos.ai.data.remote.dto.ToolDefinition>?): List<com.chronos.ai.data.remote.dto.ToolDefinition>? =
            definitions?.let(redactor::redactToolDefinitions)
    }
    companion object {
        private const val MAX_TOOL_ROUNDS = 5
        private const val MAX_CLOUD_ATTEMPTS = 3
        private const val INITIAL_BACKOFF_MS = 800L
        private const val CONTEXT_HISTORY_LIMIT = 40
        const val CONTEXT_BUDGET_CHARS = 36_000
        const val AUTO_HANDOFF_THRESHOLD_PERCENT = 75
        private const val MAX_CONTEXT_CHARS = CONTEXT_BUDGET_CHARS
        private const val OLD_TOOL_RESULT_MAX_CHARS = 500
        private const val MAX_SYSTEM_PROMPT_CHARS = 12_000
    }

    private fun newPrivacyExchange(config: AppConfig): PrivacyExchange = PrivacyExchange(
        PrivacyRedactor(
            customTerms = PrivacyRedactor.normalizeTermsText(config.cloudPrivacyCustomTerms),
            enabled = config.redactCloudPersonalData
        )
    )

    private fun cloudErrorMessage(
        code: Int,
        body: String,
        secret: String,
        config: AppConfig
    ): String {
        val withoutKey = redactSecret(body, secret)
        val privacySafe = if (config.redactCloudPersonalData) {
            PrivacyRedactor(PrivacyRedactor.normalizeTermsText(config.cloudPrivacyCustomTerms)).redact(withoutKey)
        } else withoutKey
        return cloudErrorText(code, privacySafe)
    }
    private fun safeCloudError(code: Int, errBody: String, config: AppConfig): String =
        if (config.redactCloudPersonalData) {
            "${cloudErrorHint(code)}（错误详情已隐藏，避免回显个人信息）"
        } else {
            cloudErrorMessage(code, errBody, config.apiKey, config)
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
        val windowRecent = allMessages.takeLast(CONTEXT_HISTORY_LIMIT)
        val lastHandoffIdx = windowRecent.indexOfLast { it.cardType == ChatCardType.SESSION_HANDOFF }
        val activeMessages = if (lastHandoffIdx >= 0) windowRecent.subList(lastHandoffIdx, windowRecent.size) else windowRecent
        val handoffTs = if (lastHandoffIdx >= 0) windowRecent[lastHandoffIdx].timestamp else 0L
        val maxTokens = resolveModelContextWindowTokens(modelName)
        val reportedInput = if (lastPromptTokens > 0 && lastTurnTimestamp >= handoffTs) lastPromptTokens else 0
        val reportedOutput = if (reportedInput > 0) lastCompletionTokens.coerceAtLeast(0) else 0
        val liveInput = _lastRequestInputTokens.value
        val input = if (liveInput > 0 && lastTurnTimestamp < handoffTs) liveInput else reportedInput
        val estimated = input <= 0
        val usedTokens = if (input > 0) {
            input + reportedOutput
        } else {
            val lastAssistantToolIdx = activeMessages.indexOfLast { it.role == "assistant" && !it.toolCallsJson.isNullOrBlank() }
            val foldedChars = activeMessages.mapIndexed { idx, msg ->
                val rawLen = (msg.content?.length ?: 0) + (msg.toolCallsJson?.length ?: 0) + 32
                if (msg.role == "tool" && idx < lastAssistantToolIdx && rawLen > OLD_TOOL_RESULT_MAX_CHARS) OLD_TOOL_RESULT_MAX_CHARS else rawLen
            }.sum()
            // Chinese can approach one token per character; reserve room for the system prompt and reply.
            val chars = foldedChars + 2_400
            (chars * 0.85).toInt().coerceAtLeast(1)
        }
        val percent = ((usedTokens * 100.0) / maxTokens).toInt().coerceIn(0, 100)
        return ContextUsageInfo(
            usedTokens = usedTokens,
            maxTokens = maxTokens,
            percent = percent,
            activeMessageCount = activeMessages.size,
            isEstimated = estimated,
            lastTurnInputTokens = input,
            lastTurnOutputTokens = reportedOutput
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
        val privacyExchange = newPrivacyExchange(config)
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

        // Raw media can contain names/IDs that no text rule can reliably find. With privacy on,
        // only locally OCR'd text is sent; imported workspace file names are masked before the
        // model can see which file to read.
        val imageUrls = if (config.redactCloudPersonalData) emptyList() else processed.mapNotNull { it.imageBase64DataUrl }
        val textWithExtractedDocsRaw = buildCombinedTextWithAttachments(effectiveText, processed)
        val textWithExtractedDocs = textWithExtractedDocsRaw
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
        val effectiveSystemPrompt = if (config.redactCloudPersonalData) {
            systemPrompt + "\n\n" + PrivacyPrompt.NOTE
        } else systemPrompt
        val readOnlyAllowedTools = setOf(
            ToolRegistry.TOOL_GET_SCHEDULE_AND_TASKS,
            ToolRegistry.TOOL_WEB_SEARCH
        )
        val balanceBefore = cloudUsageTracker?.state?.value?.totalBalance
        val requestStartedAt = System.currentTimeMillis()
        var turnPromptTokens = 0
        var turnCompletionTokens = 0
        var turnCacheHitTokens = 0
        var lastRoundPrompt = 0
        var lastRoundCompletion = 0
        var lastRoundCacheHit = 0

        // 2. 多轮 Agent Loop（最多 5 轮工具调用，防止死循环）
        try {
            var visionFallbackToTextOnly = false
            for (round in 1..MAX_TOOL_ROUNDS) {
                _streamingContent.value = ""
                val requestMessages = buildConversationContext(config, mode, effectiveSystemPrompt).toMutableList()
                // 每轮保留文件索引和图片识别信息
                if (processed.isNotEmpty()) {
                    val lastIdx = requestMessages.indexOfLast { it.role == "user" }
                    if (lastIdx >= 0) {
                        val outgoingContent = if (round == 1 && imageUrls.isNotEmpty() && !visionFallbackToTextOnly) {
                            OpenAiMessage.multimodal(textWithExtractedDocsRaw, imageUrls)
                        } else {
                            OpenAiMessage.text("user", textWithExtractedDocsRaw)
                        }
                        requestMessages[lastIdx] = privacyExchange.redactOutbound(outgoingContent)
                    }
                }
                _lastRequestInputTokens.value = estimatePromptTokens(requestMessages)
                val allowTools = round < MAX_TOOL_ROUNDS

                var responseResult = callCloudWithRetry(
                    config = config,
                    messages = requestMessages,
                    useTools = allowTools,
                    tools = if (allowTools) tools else null, exchange = privacyExchange
                )
                // 若云端模型不支持 Vision 图片输入（常见 HTTP 400），自动降级为纯文本 + OCR 识别结果重试
                if (responseResult.isFailure && round == 1 && imageUrls.isNotEmpty() && !visionFallbackToTextOnly) {
                    visionFallbackToTextOnly = true
                    _streamingContent.value = ""
                    val lastIdx = requestMessages.indexOfLast { it.role == "user" }
                    if (lastIdx >= 0) {
                        requestMessages[lastIdx] = privacyExchange.redactOutbound(OpenAiMessage.text("user", textWithExtractedDocsRaw))
                        responseResult = callCloudWithRetry(
                            config = config,
                            messages = requestMessages,
                            useTools = allowTools,
                            tools = if (allowTools) tools else null, exchange = privacyExchange
                        )
                    }
                }

                // 三层防爆盾兜底：若仍因上下文/Token 超限失败，精简为仅 system + 最新 user（截断至 12,000 字）无感重试一次
                if (responseResult.isFailure) {
                    val failureCause = responseResult.exceptionOrNull()
                    val isContextOverflow = failureCause?.let { isContextOverflowError(it) } == true
                    if (isContextOverflow) {
                        _streamingContent.value = ""
                        val sysMsg = requestMessages.firstOrNull { it.role == "system" }
                        val compactUserText = textWithExtractedDocs.take(12_000)
                        val handoff = chatMessageDao.getRecentMessagesDesc(CONTEXT_HISTORY_LIMIT)
                            .firstOrNull { it.cardType == ChatCardType.SESSION_HANDOFF && !it.content.isNullOrBlank() }
                        val compactMessages = buildList {
                            if (sysMsg != null) add(sysMsg)
                            if (handoff != null) add(OpenAiMessage.text("assistant", handoff.content))
                            add(privacyExchange.redactOutbound(OpenAiMessage.text("user", textWithExtractedDocsRaw.take(12_000))))
                        }
                        // Never offer another write tool after a write already committed in this turn.
                        val safeTools = allowTools && affectedTaskIds.isEmpty()
                        responseResult = callCloudWithRetry(
                            config = config,
                            messages = compactMessages,
                            useTools = safeTools,
                            tools = if (safeTools) tools else null, exchange = privacyExchange
                        )
                    }
                }

                val outcome = responseResult.getOrElse { err ->
                    val suffix = if (affectedTaskIds.isNotEmpty()) CHRONOS_TURN_WRITE_COMMITTED_MARKER else ""
                    val errEntity = ChatMessageEntity(
                        role = "assistant",
                        content = "请求失败：${err.message ?: "未知错误"}$suffix"
                    )
                    chatMessageDao.insert(errEntity)
                    return Result.failure(err)
                }
                outcome.usage?.let { u ->
                    lastRoundPrompt = u.promptTokens
                    lastRoundCompletion = u.completionTokens
                    lastRoundCacheHit = u.resolvedCacheHitTokens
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
                            balanceBefore = balanceBefore,
                            contextInputTokens = lastRoundPrompt,
                            contextOutputTokens = lastRoundCompletion,
                            elapsedMs = System.currentTimeMillis() - requestStartedAt
                        )
                    }
                    // 3. 模型给出最终自然语言回复：挂载本轮受影响的待办卡片（活动评估模式永不挂载）
                    val hasCard = !isActivityCheck && affectedTaskIds.isNotEmpty()
                    val finalMessage = ChatMessageEntity(
                        role = "assistant",
                        content = responseMsg.textContent?.take(100_000)?.takeIf { it.isNotBlank() } ?: "已为你完成处理。",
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
                        lastPromptTokens = lastRoundPrompt.takeIf { it > 0 } ?: _lastRequestInputTokens.value,
                        lastCompletionTokens = lastRoundCompletion,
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
                    balanceBefore = balanceBefore,
                    contextInputTokens = lastRoundPrompt,
                    contextOutputTokens = lastRoundCompletion,
                    elapsedMs = System.currentTimeMillis() - requestStartedAt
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
        val secureBaseUrl = try {
            requireSecureCloudUrl(baseUrl)
        } catch (e: IllegalArgumentException) {
            return Result.failure(e)
        }
        val saved = appPreferences.getConfig()
        val tempConfig = saved.copy(
            apiBaseUrl = secureBaseUrl,
            apiKey = apiKey,
            modelName = modelName
        )
        val privacyExchange = newPrivacyExchange(tempConfig)
        val probeMessages = listOf(
            OpenAiMessage.text(role = "user", content = "请回复：连接成功")
        )
        val startedAt = System.currentTimeMillis()
        return callCloudWithRetry(tempConfig, probeMessages, useTools = false, tools = null, exchange = privacyExchange)
            .map { outcome ->
                val elapsed = System.currentTimeMillis() - startedAt
                val reply = outcome.message.textContent?.trim()?.take(60) ?: "连接成功"
                "$reply（${elapsed} ms）"
            }
    }

    /**
     * 从 OpenAI 兼容 API 自动拉取可用模型列表 (GET /v1/models)
     */
    suspend fun fetchAvailableModels(baseUrl: String, apiKey: String): Result<List<String>> {
        if (apiKey.isBlank()) {
            return Result.failure(IllegalArgumentException("请先填写 API Key"))
        }
        val url = try {
            OpenAiClientFactory.resolveModelsUrl(requireSecureCloudUrl(baseUrl))
        } catch (e: IllegalArgumentException) {
            return Result.failure(e)
        }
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
        val privacyExchange = newPrivacyExchange(config)
        if (config.useLocalModel) return Result.failure(IllegalStateException("本地模式已关闭云端请求"))
        if (config.apiKey.isBlank()) {
            return Result.failure(IllegalStateException("请先在设置中配置 BYOK 模型 API Key"))
        }
        // 截断超长网页内容，避免超出上下文窗口
        val truncated = rawContent.trim().take(28_000)
        val messages = listOf(
            OpenAiMessage.text(role = "system", content = withPrivacyNote(PromptTemplates.COURSE_EXTRACTION_SYSTEM_PROMPT, config)),
            OpenAiMessage.text(role = "user", content = truncated)
        )
        val reply = callLlmWithRetry(config, messages, useTools = false, tools = null, exchange = privacyExchange)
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
    suspend fun requestLearningCompletion(
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int = 1_600,
        onStage: (String) -> Unit = {},
        onOutput: (String) -> Unit = {}
    ): Result<String> {
        val config = appPreferences.getConfig()
        if (config.useLocalModel) return Result.failure(IllegalStateException("当前选择的是本地模型"))
        if (config.apiKey.isBlank()) return Result.failure(IllegalStateException("请先配置云端 API"))
        onStage("正在连接已配置的学习模型")
        val exchange = newPrivacyExchange(config)
        val messages = listOf(
            OpenAiMessage.text("system", withPrivacyNote(systemPrompt, config)),
            OpenAiMessage.text("user", userPrompt)
        )
        val bounded = maxTokens.coerceIn(128, 8_192)
        val first = callCloudWithRetry(
            config, messages, useTools = false, tools = null, exchange = exchange,
            maxTokens = bounded, onStreamText = onOutput
        )
        val result = if (first.isFailure && first.exceptionOrNull()?.let(::rejectsMaxTokens) == true) {
            // Some OpenAI-compatible relays reject max_tokens even though they accept the messages.
            // Retry only after that explicit 400 diagnosis, once, without the optional field.
            onStage("当前服务商不接受输出长度参数，正在自动兼容重试")
            onOutput("")
            callCloudWithRetry(
                config, messages, useTools = false, tools = null, exchange = exchange,
                maxTokens = null, onStreamText = onOutput
            )
        } else first
        return result.map {
            val text = it.message.textContent.orEmpty().take(60_000)
            onOutput(text)
            text
        }
    }

    suspend fun requestRawJsonCompletion(systemPrompt: String, userPrompt: String): Result<String> {
        val config = appPreferences.getConfig()
        val privacyExchange = newPrivacyExchange(config)
        if (config.useLocalModel) return Result.failure(IllegalStateException("本地模式已关闭云端请求"))
        if (config.apiKey.isBlank()) {
            return Result.failure(IllegalStateException("未配置 API Key"))
        }
        val messages = listOf(
            OpenAiMessage.text(role = "system", content = withPrivacyNote(systemPrompt, config)),
            OpenAiMessage.text(role = "user", content = userPrompt)
        )
        return callLlmWithRetry(config, messages, useTools = false, tools = null, exchange = privacyExchange)
            .map { extractJsonArray(it.message.textContent.orEmpty()) }
    }

    private fun withPrivacyNote(prompt: String, config: AppConfig): String =
        if (config.redactCloudPersonalData) prompt + "\n\n" + PrivacyPrompt.NOTE else prompt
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
        // Reserve about 25% of the model window for instructions, tool schemas and the reply.
        // This remains valid for Chinese, where a UTF-16 character can be close to one token.
        val tokenBudget = (resolveModelContextWindowTokens(config.modelName) * 0.70).toInt()
        val systemTokens = estimatePromptTokens(systemPrompt.take(MAX_SYSTEM_PROMPT_CHARS))
        var tokenBudgetLeft = (tokenBudget - systemTokens).coerceAtLeast(0)
        val selectedGroups = ArrayDeque<List<ChatMessageEntity>>()
        for (idx in compactedGroups.indices.reversed()) {
            val grp = compactedGroups[idx]
            val grpTokens = grp.sumOf { msg ->
                estimatePromptTokens(msg.content.orEmpty()) +
                    (msg.toolCallsJson?.let(::estimatePromptTokens) ?: 0) + 8
            }
            val isLatest = idx == compactedGroups.lastIndex
            if (isLatest || tokenBudgetLeft - grpTokens >= 0) {
                selectedGroups.addFirst(grp)
                tokenBudgetLeft -= grpTokens
            } else {
                break
            }
        }

        val safeSystemPrompt = systemPrompt.take(MAX_SYSTEM_PROMPT_CHARS)
        val result = mutableListOf(OpenAiMessage.text(role = "system", content = safeSystemPrompt))
        for (grp in selectedGroups) {
            for (entity in grp) {
                // Keep the local retry-safety marker out of prompts sent to
                // the provider. It is internal bookkeeping, not chat context.
                if (entity.hasCommittedTurnWrites()) {
                    result.add(
                        OpenAiMessage.text(
                            role = entity.role,
                            content = sanitizeForPrompt(entity.content)
                        )
                    )
                    continue
                }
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
        tools: List<com.chronos.ai.data.remote.dto.ToolDefinition>?,
        exchange: PrivacyExchange,
        maxTokens: Int? = null,
        onStreamText: (String) -> Unit = {}
    ): Result<LlmCallOutcome> = withContext(Dispatchers.IO) {
        val url = OpenAiClientFactory.resolveChatCompletionsUrl(requireSecureCloudUrl(config.apiBaseUrl))
        val outboundMessages = if (exchange.redactor.enabled) messages.map(exchange::redactOutbound) else messages
        val reqObj = ChatCompletionRequest(
            model = config.modelName,
            messages = outboundMessages,
            tools = if (useTools) exchange.redactTools(tools) else null,
            toolChoice = if (useTools) "auto" else null,
            temperature = cloudTemperature(config.modelName),
            stream = true,
            streamOptions = StreamOptionsDto(includeUsage = true),
            maxTokens = maxTokens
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
                        val safeError = safeCloudError(resp.code, errBody, config)
                        throw CloudHttpException(
                            statusCode = resp.code,
                            retryAfterMs = parseRetryAfterMillis(resp.header("Retry-After")),
                            message = safeError,
                            diagnosticBody = errBody
                        )
                    }
                    val contentType = resp.header("Content-Type").orEmpty()
                    val body = resp.body ?: return@runCatching null
                    if (!contentType.contains("event-stream", ignoreCase = true) &&
                        contentType.contains("application/json", ignoreCase = true)
                    ) {
                        return@runCatching null
                    }

                    val accumulator = CloudReplyAccumulator()
                    val dataLines = mutableListOf<String>()
                    var lastVisibleUpdateAt = 0L
                    var pendingVisibleText = false
                    fun publishVisible(force: Boolean = false) {
                        val now = System.currentTimeMillis()
                        if (!pendingVisibleText && !force) return
                        if (force || now - lastVisibleUpdateAt >= 32L) {
                            val visible = exchange.visibleStream(accumulator.textSnapshot(), flush = force)
                            _streamingContent.value = visible
                            onStreamText(visible)
                            lastVisibleUpdateAt = now
                            pendingVisibleText = false
                        }
                    }
                    fun flushEvent() {
                        if (dataLines.isEmpty()) return
                        val payload = dataLines.joinToString("\n").trim()
                        dataLines.clear()
                        if (payload.isBlank() || payload == "[DONE]") return
                        try {
                            val visibleChanged = accumulator.accept(payload)
                            if (visibleChanged) {
                                pendingVisibleText = true
                                publishVisible()
                            }
                            if (accumulator.reasoningLength() > 0 && accumulator.textSnapshot().isBlank()) {
                                _streamingContent.value = "正在思考推理过程…"
                            }
                        } catch (parseError: IOException) {
                            if (config.redactCloudPersonalData) {
                                throw IOException("服务商返回错误（详情已隐藏）")
                            }
                            throw parseError
                        } catch (_: Exception) {
                            // Ignore malformed non-critical SSE frames from incompatible providers.
                        }
                    }

                    body.source().let { source ->
                        val reader = source.inputStream().bufferedReader(Charsets.UTF_8)
                        while (isActive) {
                            val line = reader.readLine() ?: break
                            val trimmed = line.trim()
                            if (trimmed.startsWith("data:")) {
                                dataLines.add(trimmed.removePrefix("data:").trim())
                            } else if (trimmed.isEmpty() && dataLines.isNotEmpty()) {
                                flushEvent()
                            }
                        }
                        flushEvent()
                    }
                    publishVisible(force = true)

                    if (!isActive) throw CancellationException("User cancelled generation")

                    val decoded = accumulator.decode()
                    if (decoded.text == null && decoded.toolCalls == null) {
                        val reasoningHint = if (decoded.reasoningLength > 0) "模型只输出了推理过程，请重试或关闭深度思考模式。" else "云端模型未返回可用内容，请重试或更换模型"
                        throw IOException(reasoningHint)
                    } else {
                        val rawMessage = OpenAiMessage.text(
                            role = "assistant",
                            content = decoded.text,
                            toolCalls = decoded.toolCalls
                        )
                        LlmCallOutcome(
                            message = exchange.restoreInbound(rawMessage),
                            usage = decoded.usage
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
                if (shouldFallbackToNonStream(err)) {
                    _streamingContent.value = ""
                    callLlm(config, messages, useTools, tools, exchange)
                } else {
                    _streamingContent.value = ""
                    Result.failure(err)
                }
            } else {
                _streamingContent.value = ""
                callLlm(config, messages, useTools, tools, exchange)
            }
        }
    }

    /** Retries are only for transport errors, rate limits and server-side failures. */
    private fun isRetryableCloudError(error: Throwable): Boolean = isRetryableCloudFailure(error)

    private suspend fun callCloudWithRetry(
        config: AppConfig,
        messages: List<OpenAiMessage>,
        useTools: Boolean,
        tools: List<com.chronos.ai.data.remote.dto.ToolDefinition>?,
        exchange: PrivacyExchange,
        maxTokens: Int? = null,
        onStreamText: (String) -> Unit = {}
    ): Result<LlmCallOutcome> {
        var last: Throwable? = null
        var attempt = 1
        while (attempt <= MAX_CLOUD_ATTEMPTS) {
            val result = callLlmStreaming(config, messages, useTools, tools, exchange, maxTokens, onStreamText)
            if (result.isSuccess) return result
            last = result.exceptionOrNull()
            if (attempt == MAX_CLOUD_ATTEMPTS || last == null || !isRetryableCloudError(last)) break
            val backoff = INITIAL_BACKOFF_MS * (1L shl (attempt - 1))
            val retryAfter = (last as? CloudHttpException)?.retryAfterMs
            delay(retryAfter?.coerceAtMost(10_000L) ?: backoff)
            onStreamText("")
            attempt++
        }
        return Result.failure(last ?: IOException("云端请求失败"))
    }

    /** Auxiliary JSON completions get the same bounded retry policy as chat. */
    private suspend fun callLlmWithRetry(
        config: AppConfig,
        messages: List<OpenAiMessage>,
        useTools: Boolean,
        tools: List<com.chronos.ai.data.remote.dto.ToolDefinition>?,
        exchange: PrivacyExchange,
        maxTokens: Int? = null
    ): Result<LlmCallOutcome> {
        var last: Throwable? = null
        var attempt = 1
        while (attempt <= MAX_CLOUD_ATTEMPTS) {
            val result = callLlm(config, messages, useTools, tools, exchange, maxTokens)
            if (result.isSuccess) return result
            last = result.exceptionOrNull()
            if (attempt == MAX_CLOUD_ATTEMPTS || last == null || !isRetryableCloudError(last)) break
            val backoff = INITIAL_BACKOFF_MS * (1L shl (attempt - 1))
            val retryAfter = (last as? CloudHttpException)?.retryAfterMs
            delay(retryAfter?.coerceAtMost(10_000L) ?: backoff)
            attempt++
        }
        return Result.failure(last ?: IOException("云端请求失败"))
    }

    private suspend fun callLlm(
        config: AppConfig,
        messages: List<OpenAiMessage>,
        useTools: Boolean,
        tools: List<com.chronos.ai.data.remote.dto.ToolDefinition>?,
        exchange: PrivacyExchange,
        maxTokens: Int? = null
    ): Result<LlmCallOutcome> {
        val url = OpenAiClientFactory.resolveChatCompletionsUrl(requireSecureCloudUrl(config.apiBaseUrl))
        val outboundMessages = if (exchange.redactor.enabled) messages.map(exchange::redactOutbound) else messages
        val request = ChatCompletionRequest(
            model = config.modelName,
            messages = outboundMessages,
            tools = if (useTools) exchange.redactTools(tools) else null,
            toolChoice = if (useTools) "auto" else null,
            temperature = cloudTemperature(config.modelName),
            maxTokens = maxTokens
        )

        return try {
            val response = apiService.createChatCompletion(
                fullEndpointUrl = url,
                authorization = "Bearer ${config.apiKey}",
                request = request
            )
            if (!response.isSuccessful) {
                val errBody = response.errorBody()?.string()?.take(2_000).orEmpty()
                return Result.failure(
                    CloudHttpException(
                        statusCode = response.code(),
                        retryAfterMs = parseRetryAfterMillis(response.headers()["Retry-After"]),
                        message = safeCloudError(response.code(), errBody, config),
                        diagnosticBody = errBody
                    )
                )
            }

            val body = response.body()
                ?: return Result.failure(IOException("模型返回空响应体"))
            body.error?.message?.let { errMsg ->
                val safe = safeCloudError(502, errMsg, config)
                return Result.failure(IOException("API 错误: $safe"))
            }
            val message = body.choices.firstOrNull()?.message
                ?: return Result.failure(IOException("模型响应中未包含 choices[0].message"))

            Result.success(LlmCallOutcome(message = exchange.restoreInbound(message), usage = body.usage))
        } catch (e: CancellationException) {
            throw e
        } catch (e: SocketTimeoutException) {
            Result.failure(IOException("请求超时，请检查网络或切换响应更快的模型", e))
        } catch (e: IOException) {
            val detail = if (config.redactCloudPersonalData) "" else "：${e.message}"
            Result.failure(IOException("网络连接失败$detail", e))
        } catch (e: Exception) {
            val detail = if (config.redactCloudPersonalData) "（服务商返回的内容无法解析）" else "：${e.message}"
            Result.failure(IllegalStateException("解析模型响应异常$detail", e))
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
