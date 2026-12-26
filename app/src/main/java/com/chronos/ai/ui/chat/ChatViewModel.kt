package com.chronos.ai.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.chronos.ai.ai.AiOrchestrator
import com.chronos.ai.ai.AttachmentProcessor
import com.chronos.ai.ai.ChatAttachment
import com.chronos.ai.ai.ChatMode
import com.chronos.ai.ai.CloudUsageSnapshot
import com.chronos.ai.ai.CloudUsageTracker
import com.chronos.ai.ai.ContextUsageInfo
import com.chronos.ai.ai.GeneratedTasksCardPayload
import com.chronos.ai.ai.ProcessedAttachment
import com.chronos.ai.data.local.datastore.AppPreferences
import com.chronos.ai.data.local.entity.ChatCardType
import com.chronos.ai.data.local.entity.ChatMessageEntity
import com.chronos.ai.data.local.entity.TaskEntity
import com.chronos.ai.data.remote.OpenAiClientFactory
import com.chronos.ai.data.repository.ScheduleRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/**
 * 排期自动微调卡片的撤销快照结构（Phase 3 流转引擎会写入此格式）
 */
@Serializable
data class RolloverSummaryCardPayload(
    val summaryText: String,
    val previousSnapshots: List<TaskEntity> = emptyList(),
    val affectedTaskIds: List<Long> = emptyList()
)

data class AttachmentPreviewState(
    val isLoading: Boolean = true,
    val statusLabel: String = "解析中...",
    val isWarning: Boolean = false,
    val processed: ProcessedAttachment? = null
)

data class ChatUiMessage(
    val entity: ChatMessageEntity,
    val linkedTasks: List<TaskEntity> = emptyList(),
    val rolloverPayload: RolloverSummaryCardPayload? = null,
    val promotableActivityPrompt: String? = null,
    val isErrorReply: Boolean = false,
    val retryPrompt: String? = null,
    val retryUserMessageId: Long? = null,
    val isCourseSyncExpiredHint: Boolean = false
)

data class ChatUiState(
    val messages: List<ChatUiMessage> = emptyList(),
    val isSending: Boolean = false,
    val statusHint: String? = null,
    val streamingText: String = "",
    val pendingAttachments: List<ChatAttachment> = emptyList(),
    val attachmentPreviews: Map<String, AttachmentPreviewState> = emptyMap(),
    val webSearchEnabled: Boolean = true,
    val chatMode: ChatMode = ChatMode.SCHEDULE,
    val local: Boolean = true,
    val contextUsage: ContextUsageInfo = ContextUsageInfo(),
    val isHandingOff: Boolean = false
)

class ChatViewModel(
    private val aiOrchestrator: AiOrchestrator,
    private val scheduleRepository: ScheduleRepository,
    private val appPreferences: AppPreferences,
    private val attachmentProcessor: AttachmentProcessor,
    private val cloudUsageTracker: CloudUsageTracker
) : ViewModel() {

    private val json = OpenAiClientFactory.json
    private val isSendingFlow = MutableStateFlow(false)
    private val localOutput = MutableStateFlow("")
    private val statusHintFlow = MutableStateFlow<String?>(null)
    private val pendingAttachmentsFlow = MutableStateFlow<List<ChatAttachment>>(emptyList())
    private val attachmentPreviewsFlow = MutableStateFlow<Map<String, AttachmentPreviewState>>(emptyMap())
    private val chatModeFlow = MutableStateFlow(ChatMode.SCHEDULE)
    private val isHandingOffFlow = MutableStateFlow(false)

    private var currentSendJob: Job? = null
    private var lastSentText: String = ""
    private var lastSentAttachments: List<ChatAttachment> = emptyList()
    private var lastSentPreProcessed: Map<String, ProcessedAttachment> = emptyMap()
    private var lastSentMode: ChatMode = ChatMode.SCHEDULE

    val uiState: StateFlow<ChatUiState> = combine(
        aiOrchestrator.observeChatMessages(),
        scheduleRepository.observeAllTasks(),
        isSendingFlow,
        statusHintFlow,
        pendingAttachmentsFlow,
        attachmentPreviewsFlow,
        appPreferences.configFlow,
        chatModeFlow,
        combine(aiOrchestrator.streamingContent, localOutput) { cloud, local -> local.ifEmpty { cloud } },
        isHandingOffFlow,
        cloudUsageTracker.state
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val rawMessages = values[0] as List<ChatMessageEntity>
        @Suppress("UNCHECKED_CAST")
        val allTasks = values[1] as List<TaskEntity>
        val isSending = values[2] as Boolean
        val statusHint = values[3] as String?
        @Suppress("UNCHECKED_CAST")
        val pendingAttachments = values[4] as List<ChatAttachment>
        @Suppress("UNCHECKED_CAST")
        val attachmentPreviews = values[5] as Map<String, AttachmentPreviewState>
        val config = values[6] as com.chronos.ai.data.local.datastore.AppConfig
        val chatMode = values[7] as ChatMode
        val streamingText = values[8] as String
        val isHandingOff = values[9] as Boolean
        val cloudUsage = values[10] as CloudUsageSnapshot
        val taskMap = allTasks.associateBy { it.id }
        val contextUsage = aiOrchestrator.estimateContextUsage(
            allMessages = rawMessages,
            modelName = config.modelName,
            lastPromptTokens = cloudUsage.lastRequestPromptTokens,
            lastCompletionTokens = cloudUsage.lastRequestCompletionTokens,
            lastTurnTimestamp = cloudUsage.lastTurnTimestamp
        )

        // 仅展示面向用户的消息（过滤掉底层的 role="tool" 与纯工具调用中间态）
        val filtered = rawMessages.filter { msg ->
            msg.role == "user" || (msg.role == "assistant" && (!msg.content.isNullOrBlank() || msg.cardType != ChatCardType.NONE))
        }
        val visibleMessages = filtered.mapIndexed { idx, msg ->
            when (msg.cardType) {
                ChatCardType.GENERATED_TASKS -> {
                    val payload = msg.cardPayloadJson?.let {
                        runCatching { json.decodeFromString<GeneratedTasksCardPayload>(it) }.getOrNull()
                    }
                    val tasks = payload?.taskIds.orEmpty().mapNotNull { taskMap[it] }
                    ChatUiMessage(entity = msg, linkedTasks = tasks)
                }
                ChatCardType.ROLLOVER_SUMMARY -> {
                    val payload = msg.cardPayloadJson?.let {
                        runCatching { json.decodeFromString<RolloverSummaryCardPayload>(it) }.getOrNull()
                    }
                    val tasks = payload?.affectedTaskIds.orEmpty().mapNotNull { taskMap[it] }
                    ChatUiMessage(entity = msg, linkedTasks = tasks, rolloverPayload = payload)
                }
                ChatCardType.SESSION_HANDOFF -> {
                    ChatUiMessage(entity = msg)
                }
                ChatCardType.NONE -> {
                    val prevUserMsg = filtered.take(idx).lastOrNull { it.role == "user" }
                    val prevUserContent = prevUserMsg?.content.orEmpty()
                    val replyText = msg.content.orEmpty()
                    val isErrorReply = msg.role == "assistant" && (
                        replyText.startsWith("请求失败：") ||
                            replyText.startsWith("本地模型推理失败：") ||
                            replyText.startsWith("本地推理失败：") ||
                            replyText.startsWith("尚未配置")
                        )
                    val isCourseSyncExpiredHint = msg.role == "assistant" && (
                        replyText.contains("Cookie 已过期") ||
                            replyText.contains("重新进入「教务导入」")
                        )
                    val canPromote = !isErrorReply &&
                        !isCourseSyncExpiredHint &&
                        msg.role == "assistant" &&
                        prevUserContent.startsWith("[活动评估]") &&
                        (replyText.contains("✅") || replyText.contains("可以参加")) &&
                        !replyText.contains("❌") &&
                        !replyText.contains("不能参加")
                    val cleanActivityPrompt = if (canPromote) {
                        prevUserContent.removePrefix("[活动评估]").trim()
                    } else null
                    ChatUiMessage(
                        entity = msg,
                        promotableActivityPrompt = cleanActivityPrompt,
                        isErrorReply = isErrorReply,
                        retryPrompt = if (isErrorReply) prevUserContent.takeIf { it.isNotBlank() } else null,
                        retryUserMessageId = if (isErrorReply) prevUserMsg?.id else null,
                        isCourseSyncExpiredHint = isCourseSyncExpiredHint
                    )
                }
            }
        }

        ChatUiState(
            messages = visibleMessages,
            isSending = isSending,
            statusHint = statusHint,
            streamingText = streamingText,
            pendingAttachments = pendingAttachments,
            attachmentPreviews = attachmentPreviews,
            webSearchEnabled = config.webSearchEnabled,
            chatMode = chatMode,
            local = config.useLocalModel,
            contextUsage = contextUsage,
            isHandingOff = isHandingOff
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ChatUiState()
    )

    fun setChatMode(mode: ChatMode) {
        chatModeFlow.value = mode
    }

    fun promoteActivityToSchedule(activityPrompt: String) {
        if (isSendingFlow.value || activityPrompt.isBlank()) return
        chatModeFlow.value = ChatMode.SCHEDULE
        sendMessage("我决定参加刚才评估通过的这个活动，请直接把它按固定时间写入待办日程并设置合理提醒：\n$activityPrompt")
    }

    fun addAttachment(attachment: ChatAttachment) {
        if (pendingAttachmentsFlow.value.any { it.uriString == attachment.uriString }) return
        pendingAttachmentsFlow.value = pendingAttachmentsFlow.value + attachment
        attachmentPreviewsFlow.value = attachmentPreviewsFlow.value + (
            attachment.uriString to AttachmentPreviewState(isLoading = true, statusLabel = "解析中...")
            )
        viewModelScope.launch {
            if (!attachment.isImage && chatModeFlow.value == ChatMode.SCHEDULE && !appPreferences.getConfig().useLocalModel) {
                attachmentPreviewsFlow.value = attachmentPreviewsFlow.value + (
                    attachment.uriString to AttachmentPreviewState(isLoading = false, statusLabel = "发送后存入云端 AI 可读的本机工作区")
                )
                return@launch
            }
            val processed = runCatching { attachmentProcessor.process(attachment) }.getOrNull()
            val preview = buildPreviewState(attachment, processed)
            attachmentPreviewsFlow.value = attachmentPreviewsFlow.value + (attachment.uriString to preview)
        }
    }

    fun removeAttachment(uriString: String) {
        pendingAttachmentsFlow.value = pendingAttachmentsFlow.value.filterNot { it.uriString == uriString }
        attachmentPreviewsFlow.value = attachmentPreviewsFlow.value - uriString
    }

    private fun buildPreviewState(
        attachment: ChatAttachment,
        processed: ProcessedAttachment?
    ): AttachmentPreviewState {
        if (processed == null) {
            return AttachmentPreviewState(isLoading = false, statusLabel = "⚠️ 解析异常", isWarning = true)
        }
        val text = processed.extractedText.trim()
        val lowerName = attachment.displayName.lowercase()
        val isLegacyOffice = lowerName.endsWith(".doc") || lowerName.endsWith(".xls") || lowerName.endsWith(".ppt")
        val isWarning = isLegacyOffice ||
            text.startsWith("[暂不支持") ||
            text.startsWith("[该二进制") ||
            text.startsWith("[图片读取失败") ||
            text.startsWith("[文件内容为空") ||
            text.startsWith("[PDF 未识别")
        val label = when {
            isLegacyOffice -> "⚠️ 暂不支持旧版格式"
            isWarning -> "⚠️ 读取失败"
            attachment.isImage && text.isBlank() -> "图片就绪"
            text.length >= 1000 -> String.format("已读 %.1fk 字", text.length / 1000f)
            else -> "已读 ${text.length} 字"
        }
        return AttachmentPreviewState(
            isLoading = false,
            statusLabel = label,
            isWarning = isWarning,
            processed = processed
        )
    }

    fun sendMessage(text: String) {
        val attachments = pendingAttachmentsFlow.value
        val mode = chatModeFlow.value
        if ((text.isBlank() && attachments.isEmpty()) || isSendingFlow.value) return
        val preProcessed = attachments.mapNotNull { att ->
            attachmentPreviewsFlow.value[att.uriString]?.processed?.let { att.uriString to it }
        }.toMap()
        pendingAttachmentsFlow.value = emptyList()
        attachmentPreviewsFlow.value = emptyMap()
        launchSend(
            text = text,
            attachments = attachments,
            preProcessed = preProcessed,
            mode = mode
        )
    }

    fun cancelCurrentGeneration() {
        val job = currentSendJob ?: return
        currentSendJob = null
        job.cancel()
        localOutput.value = ""
        isSendingFlow.value = false
        statusHintFlow.value = null
        aiOrchestrator.cancelStreaming()
    }

    fun retryLastMessage(
        errorMessageId: Long,
        userMessageId: Long? = null,
        fallbackUserContent: String? = null
    ) {
        if (isSendingFlow.value) return
        viewModelScope.launch {
            aiOrchestrator.deleteMessageById(errorMessageId)
            if (userMessageId != null) {
                aiOrchestrator.deleteMessageById(userMessageId)
            }
            val fallbackRaw = fallbackUserContent.orEmpty().trim()
            val isFallbackActivity = fallbackRaw.startsWith("[活动评估]")
            val cleanFallback = fallbackRaw
                .removePrefix("[活动评估]")
                .trim()
                .replace(Regex("^(\\[附件:[^\\]]+\\]\\s*)+"), "")
                .trim()

            val useLastCache = (lastSentText.isNotBlank() || lastSentAttachments.isNotEmpty()) &&
                (cleanFallback.isBlank() || cleanFallback == lastSentText.trim())
            val retryText = if (useLastCache) lastSentText else cleanFallback
            val retryAttachments = if (useLastCache) lastSentAttachments else emptyList()
            val retryPreProcessed = if (useLastCache) lastSentPreProcessed else emptyMap()
            val retryMode = when {
                useLastCache -> lastSentMode
                isFallbackActivity -> ChatMode.ACTIVITY_CHECK
                else -> chatModeFlow.value
            }
            if (retryText.isBlank() && retryAttachments.isEmpty()) return@launch
            chatModeFlow.value = retryMode
            launchSend(
                text = retryText,
                attachments = retryAttachments,
                preProcessed = retryPreProcessed,
                mode = retryMode
            )
        }
    }

    private fun launchSend(
        text: String,
        attachments: List<ChatAttachment>,
        preProcessed: Map<String, ProcessedAttachment> = emptyMap(),
        mode: ChatMode
    ) {
        lastSentText = text
        lastSentAttachments = attachments
        lastSentPreProcessed = preProcessed
        lastSentMode = mode
        val request = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val owner = coroutineContext.job
            isSendingFlow.value = true
            statusHintFlow.value = when {
                mode == ChatMode.ACTIVITY_CHECK && attachments.isNotEmpty() ->
                    "正在识别活动通知并核对课表与日程..."
                mode == ChatMode.ACTIVITY_CHECK ->
                    "AI 正在核对你的课表与日程，评估是否冲突..."
                attachments.isNotEmpty() ->
                    "正在识别图片/文件内容并结合课表规划..."
                else ->
                    "AI 正在读取本地课表与待办并规划..."
            }
            try {
                aiOrchestrator.sendUserMessage(
                    userText = text,
                    attachments = attachments,
                    mode = mode,
                    preProcessedAttachments = preProcessed,
                    onLocalOutput = { text ->
                        viewModelScope.launch {
                            if (currentSendJob === owner && owner.isActive) localOutput.value = text
                        }
                    },
                    onLocalStage = { stage ->
                        viewModelScope.launch {
                            if (currentSendJob === owner && owner.isActive) statusHintFlow.value = stage
                        }
                    }
                )
            } finally {
                if (currentSendJob === owner) {
                    isSendingFlow.value = false
                    localOutput.value = ""
                    statusHintFlow.value = null
                    currentSendJob = null
                }
            }
        }
        currentSendJob = request
        request.start()
    }

    fun toggleTaskDone(taskId: Long) {
        viewModelScope.launch {
            scheduleRepository.toggleTaskDone(taskId)
        }
    }

    /**
     * 撤销某次“排期已自动微调”操作，将任务恢复到流转前的快照状态
     */
    fun undoRollover(payload: RolloverSummaryCardPayload) {
        viewModelScope.launch {
            payload.previousSnapshots.forEach { oldTask ->
                scheduleRepository.updateTask(oldTask)
            }
            statusHintFlow.value = "已撤销本次排期微调"
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            aiOrchestrator.clearHistory()
        }
    }

    fun deleteMessage(messageId: Long) {
        viewModelScope.launch {
            aiOrchestrator.deleteMessageById(messageId)
        }
    }

    fun handoffSession() {
        if (isHandingOffFlow.value || isSendingFlow.value) return
        viewModelScope.launch {
            isHandingOffFlow.value = true
            try {
                aiOrchestrator.performSessionHandoff(isAuto = false)
            } finally {
                isHandingOffFlow.value = false
            }
        }
    }

    fun toggleWebSearch() {
        viewModelScope.launch {
            val current = appPreferences.getConfig().webSearchEnabled
            appPreferences.setWebSearchEnabled(!current)
        }
    }

    fun dismissHint() {
        statusHintFlow.value = null
    }

    class Factory(
        private val aiOrchestrator: AiOrchestrator,
        private val scheduleRepository: ScheduleRepository,
        private val appPreferences: AppPreferences,
        private val attachmentProcessor: AttachmentProcessor,
        private val cloudUsageTracker: CloudUsageTracker
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ChatViewModel(aiOrchestrator, scheduleRepository, appPreferences, attachmentProcessor, cloudUsageTracker) as T
        }
    }
}
