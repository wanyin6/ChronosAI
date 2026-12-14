package com.chronos.ai.ai.local

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive

private val replyStart = Regex("""^(?:```(?:json)?\s*)?\{\s*"reply"\s*:\s*"""", RegexOption.IGNORE_CASE)

/** Only expose the first reply string. The task array is private even while incomplete. */
internal fun visibleReply(raw: String, structured: Boolean): String {
    val text = raw.substringAfterLast("</think>").trimStart()
    if (text.startsWith('<')) return ""
    if (!structured) return if (text.startsWith('{') || text.startsWith('[') || text.startsWith('`')) "" else text
    val start = replyStart.find(text)?.range?.last?.plus(1) ?: return ""
    var i = start
    while (i < text.length && text[i] != '"') {
        if (text[i] == '\\') {
            val size = if (text.getOrNull(i + 1) == 'u') 6 else 2
            if (i + size > text.length) break
            i += size
        } else i++
    }
    return runCatching {
        Json.parseToJsonElement("\"${text.substring(start, i)}\"").jsonPrimitive.content
            .dropLastWhile { it.isHighSurrogate() }
    }.getOrDefault("")
}
