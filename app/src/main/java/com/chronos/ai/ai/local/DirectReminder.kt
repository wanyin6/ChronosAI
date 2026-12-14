package com.chronos.ai.ai.local

import java.time.LocalDateTime
import java.time.LocalTime

internal data class DirectReminder(val title: String, val at: LocalDateTime)

private val reminderPattern = Regex(
    """(提醒我|帮我记一下)?(今天|明天|后天)(早上|上午|下午|晚上)?(\d{1,2}|[一二两三四五六七八九十]{1,2})(?:[:：](\d{2})|点(半|\d{1,2}分?)?)(提醒我)?([^，,。！？?！;；\n]{1,40}?)(?:[，,]?(帮我记一下))?[。！!]?"""
)

/** Intentionally narrow. Never infer AM/PM, multiple reminders or a new date. */
internal fun directReminder(text: String, now: LocalDateTime): DirectReminder? {
    val g = reminderPattern.matchEntire(text.trim().replace(" ", ""))?.groupValues ?: return null
    if (listOf(g[1], g[7], g[9]).count { it.isNotEmpty() } != 1) return null
    val title = g[8]
    if (Regex("取消|不要|不用|别提醒|删除|改成|改到|然后|再提醒|还是|或者|每天|今天|明天|后天|[点:：]|提醒我|[吗呢]$|^(半|分|整|一刻|三刻|左右|[0-9])").containsMatchIn(title)) return null
    val day = now.toLocalDate().plusDays(listOf("今天", "明天", "后天").indexOf(g[2]).toLong())
    var hour = g[4].toIntOrNull() ?: when (g[4]) {
        "两" -> 2
        "十一" -> 11
        "十二" -> 12
        else -> "零一二三四五六七八九十".indexOf(g[4].singleOrNull() ?: return null)
    }
    when (g[3]) {
        "下午", "晚上" -> if (hour in 1..11) hour += 12 else return null
        "早上", "上午" -> if (hour !in 1..11) return null
        else -> if (hour !in 0..23 || g[5].isEmpty() && hour in 1..11) return null
    }
    val minute = when (val m = g[5] + g[6]) {
        "半" -> 30
        "" -> 0
        else -> m.removeSuffix("分").toIntOrNull() ?: return null
    }
    if (minute !in 0..59) return null
    val at = day.atTime(LocalTime.of(hour, minute))
    return if (at.isAfter(now)) DirectReminder(title, at) else null
}
