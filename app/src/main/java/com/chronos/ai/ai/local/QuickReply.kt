package com.chronos.ai.ai.local

import com.chronos.ai.data.local.entity.TaskStatus
import com.chronos.ai.data.repository.DailyScheduleSnapshot

internal enum class QuickQuery { HELLO, HELP, TODAY, TOMORROW }

internal fun quickQuery(text: String): QuickQuery? =
    when (text.trim().lowercase().trimEnd('！','!','。','？','?','~','～','，',',','.')) {
        "你好","你好呀","你好啊","嗨","哈喽","您好","在吗","hi","hello","hey","早上好","早安","晚上好" -> QuickQuery.HELLO
        "帮助","怎么用","你能做什么","你会什么" -> QuickQuery.HELP
        "今天","今天的安排","今天有什么安排","今日日程","今天有什么课和待办","今天的日程","今天有什么事","今天做什么" -> QuickQuery.TODAY
        "明天","明天的安排","明天有什么安排","明天日程","明天有什么课和待办","明天的日程","明天有什么事","明天做什么" -> QuickQuery.TOMORROW
        else -> null
    }

internal fun QuickQuery.reply(day: DailyScheduleSnapshot? = null): String {
    if (this == QuickQuery.HELLO) return "你好！想先看看今天的安排，还是一起做个计划？发「今天的安排」就能直接查看。"
    if (this == QuickQuery.HELP) return "发「今天的安排」或「明天的安排」就能查日程。想准备四级、面试或汇报？打开「今日 → 制定目标」，不用下载模型。"
    requireNotNull(day)
    val entries = day.courses.map { it.startTime to it.courseName } +
        day.tasks.filter { it.status == TaskStatus.TODO }.map { it.scheduledTime.orEmpty() to it.title }
    if (entries.isEmpty()) return day.date + " 没有课程和未完成的待办。"
    return entries.sortedBy { it.first.ifBlank { "99:99" } }.joinToString("\n",day.date + " 的安排\n") {
        it.first.ifBlank { "随时" } + "  " + it.second
    }
}
