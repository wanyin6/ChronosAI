package com.chronos.ai.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * 聊天气泡下方挂载的交互卡片类型
 */
@Serializable
enum class ChatCardType {
    NONE,
    GENERATED_TASKS,    // AI 调用工具写入/更新待办后展示的“已生成待办卡片”
    ROLLOVER_SUMMARY,   // 每日流转自动微调排期后推送的“排期已自动微调”通知卡片（支持撤销）
    SESSION_HANDOFF     // 会话交接锚点卡片（后续上下文仅从此锚点往后发送，兼顾 KV Cache 命中率）
}

/**
 * 聊天记录实体 (chat_messages)
 * 完整保留 user / assistant / tool 消息，支撑 OpenAI Function Calling 多轮上下文。
 */
@Serializable
@Entity(tableName = "chat_messages")
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val role: String,                     // "user" | "assistant" | "tool" | "system"
    val content: String? = null,
    val toolCallsJson: String? = null,    // assistant 发起的 tool_calls JSON
    val toolCallId: String? = null,       // role="tool" 时对应的 tool_call_id
    val toolName: String? = null,         // role="tool" 时对应的工具名
    val cardType: ChatCardType = ChatCardType.NONE,
    val cardPayloadJson: String? = null,  // 卡片序列化数据（如 taskIds 或撤销快照）
    val timestamp: Long = System.currentTimeMillis()
)

/**
 * Local-only suffix stored in content after an error caused by a turn that
 * already executed a write tool. It prevents the UI from blindly replaying
 * non-idempotent writes. Existing rows and the database schema remain intact.
 */
internal const val CHRONOS_TURN_WRITE_COMMITTED_MARKER =
    "\n\n[chronos:turn-write-committed]"

internal fun ChatMessageEntity.hasCommittedTurnWrites(): Boolean =
    role == "assistant" && content?.endsWith(CHRONOS_TURN_WRITE_COMMITTED_MARKER) == true
