package com.chronos.ai.data.repository

import java.time.LocalDate

data class GoalHints(val due: String?, val daily: String?, val focus: String?, val level: String?)

fun goalHints(text: String, today: LocalDate): GoalHints {
    val explicit = Regex("""(?:(\d{4})[年./-])?(\d{1,2})[月./-](\d{1,2})[日号]?""").find(text)
    val due = if (explicit != null) {
        val (year,month,day) = explicit.destructured
        runCatching {
            val date = LocalDate.of(year.toIntOrNull() ?: today.year,month.toInt(),day.toInt())
            if (year.isBlank() && date < today) date.plusYears(1) else date
        }.getOrNull()
    } else {
        val days = Regex("""(\d{1,3})天后""").find(text)?.groupValues?.get(1)?.toLongOrNull()
        when {
            days != null -> today.plusDays(days)
            "明天" in text -> today.plusDays(1)
            "后天" in text -> today.plusDays(2)
            else -> null
        }
    }
    val time = Regex("""(?:每天|每日|每晚)[^，。；,\d]{0,8}(半|一|两|二|三|\d{1,3})(分钟|小时)""").find(text)
    val daily = time?.destructured?.let { (n,unit) ->
        val count = mapOf("一" to 1, "二" to 2, "两" to 2, "三" to 3)[n] ?: n.toIntOrNull()
        when {
            n=="半" && unit=="小时" -> 30
            count!=null && "小时"==unit -> count*60
            else -> count
        }
    }
    val focus = when {
        "听力" in text -> "听力"
        "写作" in text || "翻译" in text -> "写译"
        "阅读" in text -> "阅读"
        "词汇" in text || "单词" in text -> "词汇"
        else -> null
    }
    val level = when {
        listOf("零基础","基础弱","基础差","刚入门").any { it in text } -> "入门"
        "基础好" in text || "熟练" in text -> "熟练"
        else -> null
    }
    return GoalHints(due?.toString(), daily?.takeIf { it in 1..720 }?.toString(),focus,level)
}
