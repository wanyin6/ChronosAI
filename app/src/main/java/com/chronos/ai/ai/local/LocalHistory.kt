package com.chronos.ai.ai.local

import com.chronos.ai.data.local.entity.ChatCardType
import com.chronos.ai.data.local.entity.ChatMessageEntity

/** Input is newest first. Do not replay tools, task payloads or earlier sessions. */
internal fun localHistory(recent: List<ChatMessageEntity>): String {
    val lines = recent.takeWhile { it.cardType != ChatCardType.SESSION_HANDOFF }
        .filter { it.role in setOf("user", "assistant") && it.toolCallsJson == null && !it.content.isNullOrBlank() }
        .take(4).asReversed().map {
            val who = if (it.role == "user") "用户" else "助手"
            who + "：" + it.content.orEmpty().take(100).replace('\n', ' ')
        }
    if (lines.isEmpty()) return ""
    return lines.joinToString("\n", "\n【近期对话，仅用于理解指代，勿重新执行】\n")
}
