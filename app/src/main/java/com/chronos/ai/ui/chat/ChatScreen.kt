package com.chronos.ai.ui.chat

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.EventAvailable
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chronos.ai.ai.ChatAttachment
import com.chronos.ai.ai.ChatMode
import com.chronos.ai.data.local.entity.ChatCardType
import com.chronos.ai.data.local.entity.TaskEntity
import com.chronos.ai.data.local.entity.TaskPriority
import com.chronos.ai.data.local.entity.TaskStatus
import com.chronos.ai.di.SharedIncomingPayload
import com.chronos.ai.ui.theme.RedlineColor
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    onPlan: (String) -> Unit,
    onSetup: () -> Unit,
    viewModel: ChatViewModel,
    incomingShare: SharedIncomingPayload? = null,
    onConsumeIncomingShare: (Long) -> Unit = {},
    onNavigateToToday: () -> Unit,
    onOpenCourseImport: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var inputText by rememberSaveable { mutableStateOf("") }
    var hasPendingShareBanner by remember { mutableStateOf(false) }
    var showClearConfirmDialog by remember { mutableStateOf(false) }
    var showHandoffConfirmDialog by remember { mutableStateOf(false) }
    var actionTargetMessage by remember { mutableStateOf<ChatUiMessage?>(null) }
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(incomingShare?.id) {
        incomingShare?.let { payload ->
            payload.text?.takeIf { it.isNotBlank() }?.let { sharedText ->
                inputText = if (inputText.isBlank()) sharedText else "$inputText\n$sharedText"
            }
            payload.attachment?.let { att ->
                viewModel.addAttachment(att)
            }
            hasPendingShareBanner = true
            onConsumeIncomingShare(payload.id)
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let { viewModel.addAttachment(resolveAttachment(context, it, forceImage = true)) }
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.addAttachment(resolveAttachment(context, it, forceImage = false)) }
    }

    LaunchedEffect(uiState.messages.size, uiState.streamingText.length) {
        if (uiState.messages.isNotEmpty()) {
            if (uiState.isSending && uiState.streamingText.isNotBlank()) listState.scrollToItem(uiState.messages.size)
            else listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    val isActivityMode = uiState.chatMode == ChatMode.ACTIVITY_CHECK

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (isActivityMode) Icons.Default.EventAvailable else Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = if (isActivityMode) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text("Chronos AI 助手", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (isActivityMode) {
                                    "只检查冲突，不添加任务"
                                } else {
                                    "粘贴通知或写下待办"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    FilterChip(
                        selected = uiState.webSearchEnabled,
                        onClick = { viewModel.toggleWebSearch() },
                        label = { Text(if (uiState.webSearchEnabled) "联网" else "离线", style = MaterialTheme.typography.labelSmall) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Language,
                                contentDescription = "联网搜索开关",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    )
                    if (uiState.messages.isNotEmpty()) {
                        IconButton(onClick = { showClearConfirmDialog = true }) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = "清空对话")
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
        ) {
            // 顶部模式切换栏：智能排期 vs 活动评估（只读）
            Surface(
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = !isActivityMode,
                        onClick = { viewModel.setChatMode(ChatMode.SCHEDULE) },
                        enabled = !uiState.isSending,
                        modifier = Modifier.weight(1f),
                        label = {
                            Text(
                                "智能排期",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    )
                    FilterChip(
                        selected = isActivityMode,
                        onClick = { viewModel.setChatMode(ChatMode.ACTIVITY_CHECK) },
                        enabled = !uiState.isSending,
                        modifier = Modifier.weight(1f),
                        label = {
                            Text(
                                "活动评估（只读）",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.EventAvailable,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    )
                }
            }
            HorizontalDivider(thickness = 0.5.dp)
            if (inputText.isNotBlank() && listOf("四级","备考","计划","目标","汇报","学会","准备").any { it in inputText }) {
                TextButton(onClick = { onPlan(inputText) }, modifier = Modifier.fillMaxWidth()) { Text("用这段话制定每日计划  →") }
            } else if (uiState.local) {
                TextButton(onClick = onSetup, modifier = Modifier.fillMaxWidth()) { Text("本地助手  ·  模型与下载设置") }
            } else Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val ctxUsage = uiState.contextUsage
                val ctxColor = when {
                    ctxUsage.percent >= 75 -> MaterialTheme.colorScheme.error
                    ctxUsage.percent >= 60 -> Color(0xFFD97706)
                    else -> MaterialTheme.colorScheme.primary
                }
                LinearProgressIndicator(
                    progress = { (ctxUsage.percent / 100f).coerceIn(0f, 1f) },
                    color = ctxColor,
                    modifier = Modifier
                        .width(46.dp)
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp))
                )
                val usedK = if (ctxUsage.usedTokens >= 1000) String.format(java.util.Locale.US, "%.1fk", ctxUsage.usedTokens / 1000f) else "${ctxUsage.usedTokens}"
                val maxK = if (ctxUsage.maxTokens >= 1_000_000) "1M" else "${ctxUsage.maxTokens / 1000}k"
                Text(
                    text = "上下文 $usedK/$maxK (${ctxUsage.percent}%)",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (ctxUsage.percent >= 75) ctxColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = { showHandoffConfirmDialog = true },
                    enabled = !uiState.isSending && !uiState.isHandingOff && uiState.messages.isNotEmpty(),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.height(28.dp)
                ) {
                    Text(
                        text = if (uiState.isHandingOff) "交接中..." else "交接新会话",
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            HorizontalDivider(thickness = 0.5.dp)

            if (uiState.messages.isEmpty()) {
                EmptyChatGuide(
                    onPlan = { onPlan(inputText) }, onSetup = onSetup,
                    mode = uiState.chatMode,
                    modifier = Modifier.weight(1f),
                    onQuickPrompt = { prompt ->
                        inputText = prompt
                    }
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(uiState.messages, key = { it.entity.id }) { item ->
                        ChatBubbleItem(
                            item = item,
                            isSending = uiState.isSending,
                            onToggleTask = { viewModel.toggleTaskDone(it) },
                            onUndoRollover = { viewModel.undoRollover(it) },
                            onPromoteActivity = { viewModel.promoteActivityToSchedule(it) },
                            onRetryError = { msgId, userMsgId, prompt ->
                                viewModel.retryLastMessage(msgId, userMsgId, prompt)
                            },
                            onCopyText = { textToCopy ->
                                clipboardManager.setText(AnnotatedString(textToCopy))
                                scope.launch {
                                    snackbarHostState.currentSnackbarData?.dismiss()
                                    snackbarHostState.showSnackbar("已复制到剪贴板")
                                }
                            },
                            onLongPressBubble = { target ->
                                actionTargetMessage = target
                            },
                            onOpenToday = onNavigateToToday,
                            onOpenCourseImport = onOpenCourseImport
                        )
                    }

                    if (uiState.isSending && uiState.streamingText.isNotBlank()) {
                        item(key = "streaming_bubble") {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.Start
                            ) {
                                Box(
                                    modifier = Modifier
                                        .widthIn(max = 310.dp)
                                        .clip(
                                            RoundedCornerShape(
                                                topStart = 16.dp,
                                                topEnd = 16.dp,
                                                bottomStart = 4.dp,
                                                bottomEnd = 16.dp
                                            )
                                        )
                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                        .padding(horizontal = 14.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        text = "${uiState.streamingText} ▍",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            }
                        }
                    }

                    if (uiState.isSending && !uiState.local) {
                        item(key = "loading_indicator") {
                            Row(
                                modifier = Modifier.padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = uiState.statusHint ?: "AI 正在思考并操作本地数据库...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            if (uiState.isSending && uiState.local) {
                LocalWaitBar(uiState.statusHint) { viewModel.cancelCurrentGeneration() }
            }
            // 底部输入区（支持外部分享快捷栏 + 多行长文本粘贴 + 图片/文件上传）
            Surface(
                tonalElevation = 3.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (hasPendingShareBanner) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f))
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "已接收外部分享",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = {
                                    viewModel.setChatMode(ChatMode.SCHEDULE)
                                    val content = inputText
                                    inputText = ""
                                    hasPendingShareBanner = false
                                    viewModel.sendMessage(content)
                                },
                                enabled = !uiState.isSending,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text("直接排期", style = MaterialTheme.typography.labelSmall)
                            }
                            TextButton(
                                onClick = {
                                    viewModel.setChatMode(ChatMode.ACTIVITY_CHECK)
                                    val content = inputText
                                    inputText = ""
                                    hasPendingShareBanner = false
                                    viewModel.sendMessage(content)
                                },
                                enabled = !uiState.isSending,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text("活动评估", style = MaterialTheme.typography.labelSmall)
                            }
                            IconButton(
                                onClick = { hasPendingShareBanner = false },
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "关闭", modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                    if (uiState.pendingAttachments.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            uiState.pendingAttachments.forEach { att ->
                                val preview = uiState.attachmentPreviews[att.uriString]
                                val chipLabel = if (preview != null) {
                                    "${att.displayName} · ${preview.statusLabel}"
                                } else {
                                    att.displayName
                                }
                                val isWarn = preview?.isWarning == true
                                AssistChip(
                                    onClick = { viewModel.removeAttachment(att.uriString) },
                                    label = {
                                        Text(
                                            text = chipLabel,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = if (isWarn) MaterialTheme.colorScheme.error else Color.Unspecified
                                        )
                                    },
                                    colors = if (isWarn) {
                                        AssistChipDefaults.assistChipColors(
                                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                                        )
                                    } else {
                                        AssistChipDefaults.assistChipColors()
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = if (att.isImage) Icons.Default.Image else Icons.Default.AttachFile,
                                            contentDescription = null,
                                            tint = if (isWarn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    },
                                    trailingIcon = {
                                        Icon(Icons.Default.Close, contentDescription = "移除", modifier = Modifier.size(16.dp))
                                    }
                                )
                            }
                        }
                    }

                    val canSend = (inputText.isNotBlank() || uiState.pendingAttachments.isNotEmpty()) && !uiState.isSending
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        IconButton(
                            onClick = { imagePicker.launch("image/*") },
                            enabled = !uiState.isSending
                        ) {
                            Icon(Icons.Default.Image, contentDescription = "上传图片")
                        }
                        IconButton(
                            onClick = { filePicker.launch(arrayOf("application/pdf", "text/*", "*/*")) },
                            enabled = !uiState.isSending
                        ) {
                            Icon(Icons.Default.AttachFile, contentDescription = "上传文件")
                        }
                        OutlinedTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            modifier = Modifier.weight(1f),
                            placeholder = {
                                Text(
                                    if (isActivityMode) "粘贴群活动通知或截图，判断能不能去..."
                                    else "粘贴通知、发图片或文件..."
                                )
                            },
                            maxLines = 5,
                            shape = RoundedCornerShape(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        if (uiState.isSending) {
                            IconButton(onClick = { viewModel.cancelCurrentGeneration() }) {
                                Icon(
                                    imageVector = Icons.Default.StopCircle,
                                    contentDescription = "停止生成",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        } else {
                            IconButton(
                                onClick = {
                                    val content = inputText
                                    inputText = ""
                                    viewModel.sendMessage(content)
                                },
                                enabled = canSend
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "发送",
                                    tint = if (canSend) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showClearConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            title = { Text("清空全部对话记录？") },
            text = { Text("仅清空聊天记录，不会删除本地课程表、待办任务和已设定的闹钟。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearHistory()
                        showClearConfirmDialog = false
                    }
                ) {
                    Text("确认清空", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmDialog = false }) { Text("取消") }
            }
        )
    }

    if (showHandoffConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showHandoffConfirmDialog = false },
            title = { Text("交接新会话？") },
            text = {
                Text(
                    "系统会生成一条包含所有未完成待办与近期要点的交接摘要。\n\n" +
                        "• 之前的聊天记录仍完整保留在界面上，随时可上滑查看；\n" +
                        "• 后续发给云端模型只带入交接点之后的新消息，兼顾 KV Cache 命中率与低费用（当上下文达到 75% 时也会自动触发交接）。"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.handoffSession()
                        showHandoffConfirmDialog = false
                    }
                ) {
                    Text("立即交接")
                }
            },
            dismissButton = {
                TextButton(onClick = { showHandoffConfirmDialog = false }) { Text("取消") }
            }
        )
    }

    actionTargetMessage?.let { target ->
        val rawContent = target.entity.content.orEmpty()
        val isUserMsg = target.entity.role == "user"
        AlertDialog(
            onDismissRequest = { actionTargetMessage = null },
            title = { Text(if (isUserMsg) "我的消息" else "AI 回复") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (rawContent.isNotBlank()) {
                        TextButton(
                            onClick = {
                                clipboardManager.setText(AnnotatedString(rawContent))
                                actionTargetMessage = null
                                scope.launch {
                                    snackbarHostState.currentSnackbarData?.dismiss()
                                    snackbarHostState.showSnackbar("已复制到剪贴板")
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("复制全文", modifier = Modifier.fillMaxWidth())
                        }
                    }
                    if (isUserMsg && rawContent.isNotBlank() && !uiState.isSending) {
                        TextButton(
                            onClick = {
                                val cleanPrompt = rawContent
                                    .removePrefix("[活动评估]")
                                    .trim()
                                    .replace(Regex("^(\\[附件:[^\\]]+\\]\\s*)+"), "")
                                    .trim()
                                actionTargetMessage = null
                                if (cleanPrompt.isNotBlank()) {
                                    if (rawContent.startsWith("[活动评估]")) {
                                        viewModel.setChatMode(ChatMode.ACTIVITY_CHECK)
                                    }
                                    viewModel.sendMessage(cleanPrompt)
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("重新发送这条", modifier = Modifier.fillMaxWidth())
                        }
                    }
                    TextButton(
                        onClick = {
                            viewModel.deleteMessage(target.entity.id)
                            actionTargetMessage = null
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "删除这条消息",
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { actionTargetMessage = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun EmptyChatGuide(
    onPlan: () -> Unit,
    onSetup: () -> Unit,
    mode: ChatMode,
    modifier: Modifier = Modifier,
    onQuickPrompt: (String) -> Unit
) {
    val isActivityMode = mode == ChatMode.ACTIVITY_CHECK
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        com.chronos.ai.ui.theme.Horizon(
            if (isActivityMode) "时间检查" else "日程助手",
            if (isActivityMode) "这段时间有空吗？" else "今天想安排什么？",
            if (isActivityMode) "粘贴活动通知，只检查时间冲突。" else "发一段通知，或告诉我一件待办。",true)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.FilledTonalButton(onClick = onPlan) { Text("制定目标") }
            TextButton(onClick = onSetup) { Text("配置助手") }
        }
        val samples = if (isActivityMode) {
            listOf(
                "下周一14:30在报告厅有创新创业讲座，帮我看看能不能参加",
                "通知：本周四16:00-17:30社团例会，和我课表或固定日程冲突吗？",
                "这周六上午10点有个志愿服务活动，我这天有空去吗？"
            )
        } else {
            listOf(
                "我想准备英语四级，帮我制定计划",
                "明天下午四点提醒我去取快递",
                "帮我看看明天的课程和会议"
            )
        }
        samples.forEach { sample ->
            AssistChip(
                onClick = { onQuickPrompt(sample) },
                label = { Text(sample, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatBubbleItem(
    item: ChatUiMessage,
    isSending: Boolean,
    onToggleTask: (Long) -> Unit,
    onUndoRollover: (RolloverSummaryCardPayload) -> Unit,
    onPromoteActivity: (String) -> Unit,
    onRetryError: (Long, Long?, String?) -> Unit,
    onCopyText: (String) -> Unit,
    onLongPressBubble: (ChatUiMessage) -> Unit,
    onOpenToday: () -> Unit,
    onOpenCourseImport: () -> Unit
) {
    if (item.entity.cardType == ChatCardType.SESSION_HANDOFF) {
        SessionHandoffDividerCard(
            content = item.entity.content.orEmpty(),
            onLongPress = { onLongPressBubble(item) }
        )
        return
    }
    val isUser = item.entity.role == "user"
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        if (!item.entity.content.isNullOrBlank()) {
            val codeBg = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f)
            val bubbleBg = when {
                isUser -> MaterialTheme.colorScheme.primary
                item.isErrorReply -> MaterialTheme.colorScheme.errorContainer
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
            val textColor = when {
                isUser -> MaterialTheme.colorScheme.onPrimary
                item.isErrorReply -> MaterialTheme.colorScheme.onErrorContainer
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Box(
                modifier = Modifier
                    .widthIn(max = 310.dp)
                    .clip(
                        RoundedCornerShape(
                            topStart = 16.dp,
                            topEnd = 16.dp,
                            bottomStart = if (isUser) 16.dp else 4.dp,
                            bottomEnd = if (isUser) 4.dp else 16.dp
                        )
                    )
                    .background(bubbleBg)
                    .combinedClickable(
                        onClick = {},
                        onLongClick = { onLongPressBubble(item) }
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                if (isUser) {
                    Text(
                        text = item.entity.content,
                        color = textColor,
                        style = MaterialTheme.typography.bodyMedium
                    )
                } else {
                    RichMarkdownContent(
                        raw = item.entity.content,
                        textColor = textColor,
                        codeBg = codeBg
                    )
                }
            }
        }

        // 报错消息提供“一键重试”按钮
        if (item.isErrorReply) {
            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                onClick = { onRetryError(item.entity.id, item.retryUserMessageId, item.retryPrompt) },
                enabled = !isSending,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text("一键重试", style = MaterialTheme.typography.labelMedium)
            }
        }

        // 已生成/更新待办卡片
        if (item.entity.cardType == ChatCardType.GENERATED_TASKS && item.linkedTasks.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            GeneratedTasksCard(
                tasks = item.linkedTasks,
                onToggleTask = onToggleTask,
                onOpenToday = onOpenToday
            )
        }

        // 排期已自动微调卡片（含撤销按钮）
        if (item.entity.cardType == ChatCardType.ROLLOVER_SUMMARY && item.rolloverPayload != null) {
            Spacer(Modifier.height(6.dp))
            RolloverSummaryCard(
                payload = item.rolloverPayload,
                tasks = item.linkedTasks,
                onUndo = { onUndoRollover(item.rolloverPayload) },
                onOpenToday = onOpenToday
            )
        }

        // 教务 Cookie 过期提示：提供一键直达「教务导入」登录按钮
        if (item.isCourseSyncExpiredHint) {
            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                onClick = onOpenCourseImport,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Text("去教务导入重新登录", style = MaterialTheme.typography.labelMedium)
            }
        }

        // 活动评估通过：提供“我决定参加 · 加入日程”快捷按钮（不点绝不入库）
        if (!item.promotableActivityPrompt.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                onClick = { onPromoteActivity(item.promotableActivityPrompt) },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.EventAvailable,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text("我决定参加 · 加入日程", style = MaterialTheme.typography.labelMedium)
            }
        }
    }

}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SessionHandoffDividerCard(
    content: String,
    onLongPress: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HorizontalDivider(modifier = Modifier.weight(1f), thickness = 0.6.dp)
            Text(
                text = "  已交接新会话 · 以上历史仅留档  ",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
            HorizontalDivider(modifier = Modifier.weight(1f), thickness = 0.6.dp)
        }
        Spacer(Modifier.height(6.dp))
        Card(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .combinedClickable(
                    onClick = { expanded = !expanded },
                    onLongClick = onLongPress
                ),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
            ),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "新会话起点摘要",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = if (expanded) "收起" else "展开详情",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (expanded && content.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = content,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun GeneratedTasksCard(
    tasks: List<TaskEntity>,
    onToggleTask: (Long) -> Unit,
    onOpenToday: () -> Unit
) {
    val timeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")
    Card(
        modifier = Modifier.fillMaxWidth(0.92f),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "已写入本地待办 (${tasks.size})",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )
                TextButton(onClick = onOpenToday, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("去今日页查看")
                }
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            tasks.forEach { task ->
                val isDone = task.status == TaskStatus.DONE
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleTask(task.id) }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (isDone) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                        contentDescription = "打卡",
                        tint = when {
                            isDone -> MaterialTheme.colorScheme.secondary
                            task.priority == TaskPriority.REDLINE -> RedlineColor
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = task.title,
                            style = MaterialTheme.typography.bodyMedium,
                            textDecoration = if (isDone) TextDecoration.LineThrough else TextDecoration.None,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        val meta = buildString {
                            append(task.scheduledDate)
                            if (!task.scheduledTime.isNullOrBlank()) append(" ${task.scheduledTime}")
                            append(" · ${task.taskType.name}")
                            task.alarmTime?.let { alarm ->
                                val alarmStr = Instant.ofEpochMilli(alarm)
                                    .atZone(ZoneId.systemDefault())
                                    .format(timeFormatter)
                                append(" · 闹钟 $alarmStr")
                            }
                        }
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (task.alarmTime != null) {
                        Icon(
                            imageVector = Icons.Default.Alarm,
                            contentDescription = "已设闹钟",
                            tint = if (task.isStrongAlarm) RedlineColor else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }

}

@Composable
private fun RolloverSummaryCard(
    payload: RolloverSummaryCardPayload,
    tasks: List<TaskEntity>,
    onUndo: () -> Unit,
    onOpenToday: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(0.92f),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = "排期已自动微调",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.secondary
            )
            Spacer(Modifier.height(4.dp))
            Text(text = payload.summaryText, style = MaterialTheme.typography.bodySmall)
            if (tasks.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                tasks.forEach { task ->
                    Text(
                        text = "• ${task.title} → ${task.scheduledDate} ${task.scheduledTime.orEmpty()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (payload.previousSnapshots.isNotEmpty()) {
                    OutlinedButton(onClick = onUndo, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                        Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("撤销微调", style = MaterialTheme.typography.labelMedium)
                    }
                }
                TextButton(onClick = onOpenToday) {
                    Text("查看今日排期")
                }
            }
        }
    }

}

private sealed interface MarkdownBlock {
    data class TextBlock(val text: String) : MarkdownBlock
    data class TableBlock(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
}

@Composable
private fun RichMarkdownContent(
    raw: String,
    textColor: Color,
    codeBg: Color
) {
    val blocks = remember(raw) { parseMarkdownBlocks(raw) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.TextBlock -> {
                    Text(
                        text = buildMarkdownAnnotatedString(block.text, codeBg),
                        color = textColor,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                is MarkdownBlock.TableBlock -> {
                    MarkdownTableView(
                        headers = block.headers,
                        rows = block.rows,
                        textColor = textColor
                    )
                }
            }
        }
    }

}

@Composable
private fun MarkdownTableView(
    headers: List<String>,
    rows: List<List<String>>,
    textColor: Color
) {
    val colCount = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
    val colWidths = remember(headers, rows) {
        (0 until colCount).map { col ->
            val maxChars = maxOf(
                headers.getOrNull(col)?.length ?: 0,
                rows.maxOfOrNull { it.getOrNull(col)?.length ?: 0 } ?: 0
            )
            (maxChars.coerceIn(4, 16) * 11 + 14).dp
        }
    }
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(6.dp)
        ) {
            Row(
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.1f), RoundedCornerShape(6.dp))
                    .padding(vertical = 5.dp, horizontal = 4.dp)
            ) {
                for (c in 0 until colCount) {
                    Text(
                        text = headers.getOrNull(c).orEmpty(),
                        color = textColor,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .width(colWidths[c])
                            .padding(horizontal = 4.dp)
                    )
                }
            }
            HorizontalDivider(thickness = 0.5.dp, modifier = Modifier.padding(vertical = 2.dp))
            rows.forEachIndexed { rIdx, row ->
                Row(modifier = Modifier.padding(vertical = 4.dp, horizontal = 4.dp)) {
                    for (c in 0 until colCount) {
                        Text(
                            text = row.getOrNull(c).orEmpty(),
                            color = textColor,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier
                                .width(colWidths[c])
                                .padding(horizontal = 4.dp)
                        )
                    }
                }
                if (rIdx != rows.lastIndex) {
                    HorizontalDivider(thickness = 0.3.dp, color = textColor.copy(alpha = 0.12f))
                }
            }
        }
    }

}

private fun parseMarkdownBlocks(raw: String): List<MarkdownBlock> {
    val lines = raw.replace("\r\n", "\n").split("\n")
    val blocks = mutableListOf<MarkdownBlock>()
    val textBuf = mutableListOf<String>()
    var idx = 0

    fun flushText() {
        if (textBuf.isNotEmpty()) {
            blocks.add(MarkdownBlock.TextBlock(textBuf.joinToString("\n")))
            textBuf.clear()
        }
    }

    fun splitTableRow(line: String): List<String> =
        line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

    val separatorRegex = Regex("^\\s*\\|?(\\s*:?-{2,}:?\\s*\\|)+\\s*:?-{2,}:?\\s*\\|?\\s*$")

    while (idx < lines.size) {
        val current = lines[idx]
        val next = lines.getOrNull(idx + 1)
        if (current.contains("|") && next != null && separatorRegex.matches(next)) {
            flushText()
            val headers = splitTableRow(current)
            idx += 2
            val rows = mutableListOf<List<String>>()
            while (idx < lines.size && lines[idx].contains("|") && lines[idx].isNotBlank()) {
                rows.add(splitTableRow(lines[idx]))
                idx++
            }
            blocks.add(MarkdownBlock.TableBlock(headers, rows))
        } else {
            textBuf.add(current)
            idx++
        }
    }
    flushText()
    return blocks
}

private fun buildMarkdownAnnotatedString(raw: String, codeBg: Color): AnnotatedString {
    val lines = raw.replace("\r\n", "\n").split("\n")
    return buildAnnotatedString {
        lines.forEachIndexed { idx, line ->
            val trimmedStart = line.trimStart()
            when {
                trimmedStart.startsWith("### ") || trimmedStart.startsWith("## ") || trimmedStart.startsWith("# ") -> {
                    val headingText = trimmedStart.replaceFirst(Regex("^#{1,3}\\s+"), "")
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 15.sp)) {
                        appendInlineMarkdown(headingText, codeBg)
                    }
                }
                trimmedStart.startsWith("- ") || trimmedStart.startsWith("* ") -> {
                    append("• ")
                    appendInlineMarkdown(trimmedStart.drop(2), codeBg)
                }
                else -> {
                    appendInlineMarkdown(line, codeBg)
                }
            }
            if (idx != lines.lastIndex) {
                append("\n")
            }
        }
    }

}

private fun AnnotatedString.Builder.appendInlineMarkdown(text: String, codeBg: Color) {
    val pattern = Regex("(\\*\\*[^*]+\\*\\*|`[^`]+`)")
    var cursor = 0
    for (match in pattern.findAll(text)) {
        if (match.range.first > cursor) {
            append(text.substring(cursor, match.range.first))
        }
        val token = match.value
        if (token.startsWith("**") && token.endsWith("**") && token.length > 4) {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                append(token.substring(2, token.length - 2))
            }
        } else if (token.startsWith("`") && token.endsWith("`") && token.length > 2) {
            withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg)) {
                append(token.substring(1, token.length - 1))
            }
        } else {
            append(token)
        }
        cursor = match.range.last + 1
    }
    if (cursor < text.length) {
        append(text.substring(cursor))
    }
}

private fun resolveAttachment(context: Context, uri: Uri, forceImage: Boolean): ChatAttachment {
    val mime = context.contentResolver.getType(uri).orEmpty()
    var name = uri.lastPathSegment ?: if (forceImage) "image.jpg" else "file"
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        cursor.getString(idx)?.takeIf { it.isNotBlank() }?.let { name = it }
                    }
                }
            }
    }
    val isImg = forceImage || mime.startsWith("image/", ignoreCase = true)
    return ChatAttachment(
        uriString = uri.toString(),
        displayName = name,
        mimeType = mime,
        isImage = isImg
    )
}

@Composable
private fun LocalWaitBar(stage: String?, stop: () -> Unit) {
    var elapsed by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) {
        val start = android.os.SystemClock.elapsedRealtime()
        while (true) {
            kotlinx.coroutines.delay(1000)
            elapsed = (android.os.SystemClock.elapsedRealtime() - start) / 1000
        }
    }
    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(Modifier.padding(start=14.dp,end=6.dp,top=6.dp,bottom=6.dp),verticalAlignment=Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp),strokeWidth=2.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text((stage ?: "准备中") + " · " + elapsed + " 秒",style=MaterialTheme.typography.labelLarge)
                if (elapsed >= 12L) Text("可随时停止，无需重新打开应用。",style=MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick=stop) { Text("停止等待") }
        }
    }
}
