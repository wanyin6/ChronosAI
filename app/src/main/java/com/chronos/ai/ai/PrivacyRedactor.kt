package com.chronos.ai.ai

import com.chronos.ai.data.remote.OpenAiClientFactory
import com.chronos.ai.data.remote.dto.OpenAiMessage
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.time.LocalDate
import java.util.UUID

/** Categories only give placeholders a meaning the model can reason about. */
enum class PrivacyKind(val token: String) {
    CUSTOM("CUSTOM"), PHONE("PHONE"), EMAIL("EMAIL"), ID_CARD("ID_CARD"), BANK_CARD("BANK_CARD"),
    PASSPORT("PASSPORT"), STUDENT_ID("STUDENT_ID"), NAME("NAME"), SCHOOL("SCHOOL"), ADDRESS("ADDRESS"),
    ORGANIZATION("ORG"), ACCOUNT("ACCOUNT"), EDUCATION("EDU"), CREDENTIAL("SECRET"), NETWORK("NETWORK")
}

/**
 * Local reversible masking inspired by Magpie's privacy masking.
 * The relay sees placeholders; the mapping lives only in this process and only for one request.
 * High-confidence patterns and explicitly labelled fields are masked. Unlabelled names/addresses may not be
 * recognized without a custom term; preferring that limitation over corrupting ordinary schedule text.
 */
class PrivacyRedactor(
    customTerms: List<String> = emptyList(),
    nonce: String = newNonce(),
    val enabled: Boolean = true
) {
    private data class Record(val kind: String, val nonce: String, val index: Int, val original: String)

    private val nonce: String = nonce.uppercase().filter { it.isLetterOrDigit() }.take(12).ifBlank { newNonce() }
    private val terms = normalizeCustomTerms(customTerms)
    private val records = LinkedHashMap<String, Record>()
    private val exactPlaceholders = HashMap<String, String>()
    private val originalPlaceholders = HashMap<String, String>()
    private val counters = HashMap<PrivacyKind, Int>()

    private val ownPlaceholder by lazy {
        Regex("""\{\{\s*[A-Za-z][A-Za-z_]*_${Regex.escape(this.nonce)}_\d+\s*\}\}""", RegexOption.IGNORE_CASE)
    }
    private val placeholderPattern = Regex("""\{\{\s*([A-Za-z][A-Za-z_]*)_([A-Za-z0-9]+)_(\d+)\s*\}\}""")

    val hasReplacements: Boolean get() = records.isNotEmpty()

    fun redact(text: String): String {
        if (!enabled || text.isEmpty() || isOwnPlaceholder(text)) return text
        var out = text
        for (term in terms) {
            val prefix = if (term.first().isLetterOrDigit()) """(?<![A-Za-z0-9])""" else ""
            val suffix = if (term.last().isLetterOrDigit()) """(?![A-Za-z0-9])""" else ""
            out = replaceGroup(out, Regex("$prefix${Regex.escape(term)}$suffix", RegexOption.IGNORE_CASE), PrivacyKind.CUSTOM)
        }
        out = replaceGroup(out, ATTACHMENT_NAME, PrivacyKind.CUSTOM, 2)
        out = replaceGroup(out, JSON_FILENAME, PrivacyKind.CUSTOM, 2)

        out = replaceGroup(out, LABEL_PHONE_CN, PrivacyKind.PHONE, 2) { phoneDigits(it) != null }
        out = replaceGroup(out, LABEL_PHONE_EN, PrivacyKind.PHONE, 2) { phoneDigits(it) != null || isLandline(it) }
        out = replaceGroup(out, LABEL_EMAIL_CN, PrivacyKind.EMAIL, 2)
        out = replaceGroup(out, LABEL_EMAIL_EN, PrivacyKind.EMAIL, 2)
        out = replaceGroup(out, LABEL_ID_CN, PrivacyKind.ID_CARD, 2)
        out = replaceGroup(out, LABEL_ID_EN, PrivacyKind.ID_CARD, 2)
        out = replaceGroup(out, LABEL_PASSPORT_CN, PrivacyKind.PASSPORT, 2)
        out = replaceGroup(out, LABEL_BANK_CN, PrivacyKind.BANK_CARD, 2)
        out = replaceGroup(out, LABEL_STUDENT_CN, PrivacyKind.STUDENT_ID, 2)
        out = replaceGroup(out, LABEL_STUDENT_EN, PrivacyKind.STUDENT_ID, 2)
        out = replaceGroup(out, LABEL_NAME_CN, PrivacyKind.NAME, 2) { !isGenericFieldWord(it) && !isPromptSyntax(it) }
        out = replaceGroup(out, LABEL_NAME_EN, PrivacyKind.NAME, 2) { !isGenericFieldWord(it) && !isPromptSyntax(it) }
        out = replaceGroup(out, LABEL_SCHOOL_CN, PrivacyKind.SCHOOL, 2)
        out = replaceGroup(out, LABEL_SCHOOL_EN, PrivacyKind.SCHOOL, 2)
        out = replaceGroup(out, LABEL_ORG_CN, PrivacyKind.ORGANIZATION, 2)
        out = replaceGroup(out, LABEL_ADDRESS_CN, PrivacyKind.ADDRESS, 2)
        out = replaceGroup(out, LABEL_ADDRESS_EN, PrivacyKind.ADDRESS, 2)
        out = replaceGroup(out, LABEL_ACCOUNT_CN, PrivacyKind.ACCOUNT, 2)
        out = replaceGroup(out, LABEL_EDUCATION_CN, PrivacyKind.EDUCATION, 2)
        out = replaceGroup(out, LABEL_IP_EN, PrivacyKind.NETWORK, 2) { isIpv4(it) }
        out = replaceGroup(out, LABEL_CREDENTIAL, PrivacyKind.CREDENTIAL, 2)

        out = replaceGroup(out, PRIVATE_KEY_FULL, PrivacyKind.CREDENTIAL)
        out = replaceGroup(out, PRIVATE_KEY_OPEN, PrivacyKind.CREDENTIAL)
        out = replaceGroup(out, URL_USERINFO, PrivacyKind.CREDENTIAL, 2)
        out = replaceGroup(out, URL_SECRET, PrivacyKind.CREDENTIAL, 2)
        out = replaceGroup(out, BEARER_TOKEN, PrivacyKind.CREDENTIAL, 2)
        for (token in TOKEN_PATTERNS) out = replaceGroup(out, token, PrivacyKind.CREDENTIAL)
        out = replaceGroup(out, EMAIL, PrivacyKind.EMAIL)
        out = replaceGroup(out, CHINESE_ID, PrivacyKind.ID_CARD) { isValidChineseId(it) }
        out = replaceGroup(out, BANK_CARD, PrivacyKind.BANK_CARD) { luhnDigits(it) != null }
        out = replaceGroup(out, MOBILE, PrivacyKind.PHONE) { raw ->
            phoneDigits(raw) != null && !isClearlyNumericIdentifier(out.takeBeforeFirst(raw), raw)
        }
        out = replaceGroup(out, IPV4, PrivacyKind.NETWORK) { isIpv4(it) }
        out = replaceGroup(out, MAC, PrivacyKind.NETWORK)
        out = replaceGroup(out, STANDALONE_STUDENT_ID, PrivacyKind.STUDENT_ID) { looksLikeStudentId(it) }
        out = redactSelfIntroducedName(out)
        out = redactHomeAddress(out)
        out = redactSchools(out)
        return out
    }

    fun redactJson(raw: String): String {
        if (!enabled || raw.isBlank()) return raw
        return runCatching { encode(redactJsonElement(OpenAiClientFactory.json.parseToJsonElement(raw))) }.getOrElse { redact(raw) }
    }

    /**
     * Redact mixed JSON/prose payloads field by field. Field labels that carry identity
     * are masked as whole values; ordinary course/task text still goes through the
     * precise text rules so task intent remains understandable to the model.
     */
    fun redactJsonText(raw: String): String {
        if (!enabled || raw.isEmpty()) return raw
        fun maskElement(element: JsonElement): JsonElement = when (element) {
            is JsonObject -> buildJsonObject {
                element.forEach { (key, value) -> put(key, maskField(key, value)) }
            }
            is JsonArray -> buildJsonArray { element.forEach { add(maskElement(it)) } }
            is JsonPrimitive -> if (element.isString) JsonPrimitive(redact(element.contentOrNull.orEmpty())) else element
        }
        return runCatching { encode(maskElement(OpenAiClientFactory.json.parseToJsonElement(raw))) }
            .getOrElse { redact(raw) }
    }

    private fun maskField(key: String, value: JsonElement): JsonElement {
        val kind = fieldKind(key)
        return when {
            value is JsonArray -> JsonArray(value.map { maskField(key, it) })
            value is JsonObject && kind != "NAME" && kind != "ADDRESS" && kind != "ORG" ->
                buildJsonObject { value.forEach { (childKey, childValue) -> put(childKey, maskField(childKey, childValue)) } }
            value is JsonPrimitive && value.isString -> {
                val text = value.contentOrNull.orEmpty()
                when (kind) {
                    "NAME" -> JsonPrimitive(placeholderForBlocker(text, PrivacyKind.NAME))
                    "ADDRESS" -> JsonPrimitive(placeholderForBlocker(text, PrivacyKind.ADDRESS))
                    "ORG" -> JsonPrimitive(placeholderForBlocker(text, PrivacyKind.ORGANIZATION))
                    "TASK_TEXT" -> JsonPrimitive(redactPayload(text))
                    "SCHOOL" -> JsonPrimitive(placeholderForBlocker(text, PrivacyKind.SCHOOL))
                    "EDU" -> JsonPrimitive(redact(text))
                    "CUSTOM" -> JsonPrimitive(placeholderForBlocker(text, PrivacyKind.CUSTOM))
            "TITLE" -> JsonPrimitive(redactPayload(text))
                    else -> privacyKindOf(kind ?: "")?.let { JsonPrimitive(placeholderForBlocker(text, it)) }
                        ?: JsonPrimitive(redact(text))
                }
            }
            else -> value
        }
    }

    private fun placeholderForBlocker(raw: String, kind: PrivacyKind): String {
        val value = raw.trim()
        if (value.length < 2 || isOwnPlaceholder(value) || isPlaceholderOnly(value) || value in GENERIC_NAME_WORDS) return raw
        return placeholderForFramed(raw, kind)
    }

    /** Fails closed when a serialized tool schema unexpectedly contains a credential or PII. */
    fun redactToolDefinitions(tools: List<com.chronos.ai.data.remote.dto.ToolDefinition>): List<com.chronos.ai.data.remote.dto.ToolDefinition> =
        if (!enabled || tools.isEmpty()) tools else tools.map { tool ->
            val name = tool.function.name
            val description = tool.function.description
            val json = encode(tool.function.parameters)
            val schemaLooksSensitive = placeholderPattern.containsMatchIn(json) ||
                SENSITIVE_SCHEMA_KEYS.any { key -> json.contains("\"$key\"", ignoreCase = true) } ||
                redact(json) != json
            if (schemaLooksSensitive || containsSensitive(description, terms)) {
                // Never forward arbitrary raw tool schemas that trip a privacy detector.
                tool.copy(function = tool.function.copy(
                    name = name,
                    description = "隐私脱敏模式下工具说明已精简。按工具名称和现有字段调用，不要猜测用户身份。",
                    parameters = OpenAiClientFactory.json.parseToJsonElement("""{"type":"object","properties":{},"additionalProperties":true}""") as JsonObject
                ))
            } else tool
        }

    fun redactJsonElement(element: JsonElement, fieldHint: String? = null): JsonElement {
        if (!enabled) return element
        return when (element) {
            is JsonObject -> buildJsonObject {
                element.forEach { (key, value) ->
                    val normalizedKey = key.lowercase().replace("_", "")
                    val nextHint = when {
                        fieldHint == "tool_arguments" && normalizedKey in MASKED_ARGUMENT_FIELDS -> "free_text"
                        fieldHint == "tool_arguments" && normalizedKey in STRUCTURED_TASK_CONTENT_FIELDS -> "task_text"
                        fieldHint == "task_text" && normalizedKey in STRUCTURED_TASK_CONTENT_FIELDS -> "task_text"
                        fieldHint == "tool_arguments" && normalizedKey in OTHER_TOOL_STRING_FIELDS -> "task_text"
                        fieldHint == "tool_result" && normalizedKey in STRUCTURED_TASK_CONTENT_FIELDS -> "task_text"
                        fieldHint == "tool_result" && normalizedKey in MASKED_ARGUMENT_FIELDS ->
                            "free_text"
                        fieldHint == "free_text" -> "free_text"
                        fieldHint == "tool_calls" && normalizedKey == "function" -> "tool_function"
                        fieldHint == "tool_function" && normalizedKey == "arguments" -> "tool_arguments"
                        normalizedKey == "arguments" && fieldHint == "tool_calls" -> "tool_arguments"
                        else -> fieldKind(key) ?: fieldHint
                    }
                    put(key, redactJsonElement(value, nextHint))
                }
            }
            is JsonArray -> buildJsonArray { element.forEach { add(redactJsonElement(it, fieldHint)) } }
            is JsonPrimitive -> if (element.isString) {
                val raw = element.contentOrNull.orEmpty()
                val kind = fieldHint?.let(::privacyKindOf)
                        val masked = when {
                    raw.isBlank() -> raw
                    isPlaceholderOnly(raw) && isKnownPlaceholder(raw) -> raw
                    fieldHint == "free_text" -> placeholderForFramed(raw, PrivacyKind.ORGANIZATION)
                    fieldHint == "task_text" && redact(raw) != raw -> redact(raw)
                    fieldHint == "task_text" && raw.length >= 8 -> placeholderForFramed(raw, PrivacyKind.ORGANIZATION)
                    kind == PrivacyKind.NAME && isGenericFieldWord(raw) -> raw
                    kind != null -> placeholderForWholeValue(raw, kind)
                    else -> redact(raw)
                }
                JsonPrimitive(masked)
            } else element
        }
    }

    /** Parse JSON as a structure so quoted private values in tool arguments stay valid JSON. */
    fun redactToolArguments(raw: String): String {
        if (!enabled || raw.isBlank()) return raw
        return runCatching {
            val parsed = OpenAiClientFactory.json.parseToJsonElement(raw)
            encode(redactJsonElement(parsed, "tool_arguments"))
        }.getOrElse { redact(raw) }
    }

    /** Restore only string contents, never JSON delimiters or escape sequences. */
    fun restoreToolArguments(raw: String): String {
        if (!enabled || records.isEmpty() || raw.isBlank() || !raw.contains("{{")) return raw
        return runCatching {
            val parsed = OpenAiClientFactory.json.parseToJsonElement(raw)
            encode(restoreJsonElement(parsed))
        }.getOrElse { restore(raw) }
    }
    fun restore(text: String): String {
        if (!enabled || text.isEmpty() || records.isEmpty() || !text.contains("{{")) return text
        return placeholderPattern.replace(text) { match ->
            recordFor(match.groupValues[1], match.groupValues[2], match.groupValues[3])?.original ?: match.value
        }
    }

    /** Search result URLs may percent-encode a placeholder; restore both encoded and plain forms. */
    fun restoreUrl(url: String): String {
        if (!enabled || records.isEmpty()) return url
        val decoded = runCatching { java.net.URLDecoder.decode(url, Charsets.UTF_8.name()) }.getOrDefault(url)
        val restored = restore(decoded)
        return restored.takeIf { it != decoded } ?: restore(url)
    }

    /** Restores complete placeholders and holds only a possible placeholder prefix at a stream boundary. */
    fun restoreVisiblePrefix(raw: String, flush: Boolean = false): String {
        if (!enabled || raw.isEmpty()) return raw
        // Some relays wrap answers in a JSON envelope, e.g. {"reply":"..."}. Present only text
        // while the envelope is incomplete. Validation always uses the original full response.
        extractJsonReplyPreview(raw, flush)?.let { return it }
        if (records.isEmpty()) return raw
        if (flush) return restore(raw)
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            if (raw[i] != '{') { out.append(raw[i++]); continue }
            if (i == raw.lastIndex) break
            if (raw[i + 1] != '{') { out.append(raw[i++]); continue }
            val close = raw.indexOf("}}", i + 2)
            if (close >= 0) {
                val token = raw.substring(i, close + 2)
                val original = exactPlaceholders[token] ?: recordForFlexibleToken(token)?.original
                if (original != null) { out.append(original); i = close + 2 } else { out.append(raw[i]); i++ }
                continue
            }
            val tail = raw.substring(i)
            if (exactPlaceholders.keys.any { it.startsWith(tail, ignoreCase = true) }) break
            out.append(raw[i]); i++
        }
        return out.toString()
    }

    private fun extractJsonReplyPreview(raw: String, flush: Boolean): String? {
        val opening = raw.indexOfFirst { !it.isWhitespace() }
        if (opening < 0) return ""
        if (raw[opening] == '{') {
            val key = REPLY_OBJECT_PREFIX.find(raw)
            if (key != null) return decodeJsonStringPreview(raw, key.range.last + 1, flush, quoted = true)
            if (PROBABLE_JSON_OBJECT.matches(raw.take(64))) return ""
        }
        if (raw[opening] == '[' && PROBABLE_JSON_ARRAY.containsMatchIn(raw.take(96))) return ""
        return null
    }

    private fun decodeJsonStringPreview(raw: String, start: Int, flush: Boolean, quoted: Boolean): String {
        val text = StringBuilder(maxOf(0, raw.length - start))
        var i = start
        var closed = !quoted
        while (i < raw.length) {
            val ch = raw[i]
            if (quoted && ch == '"') {
                closed = true
                break
            }
            if (ch != '\\') {
                text.append(ch)
                i++
                continue
            }
            if (i + 1 >= raw.length) break
            when (val escape = raw[i + 1]) {
                '"' -> { text.append('"'); i += 2 }
                '\\' -> { text.append('\\'); i += 2 }
                '/' -> { text.append('/'); i += 2 }
                'b' -> { text.append('\b'); i += 2 }
                'f' -> { text.append('\u000C'); i += 2 }
                'n' -> { text.append('\n'); i += 2 }
                'r' -> { text.append('\r'); i += 2 }
                't' -> { text.append('\t'); i += 2 }
                'u' -> {
                    if (i + 6 > raw.length) break
                    val code = raw.substring(i + 2, i + 6).toIntOrNull(16) ?: return ""
                    text.append(code.toChar())
                    i += 6
                }
                else -> {
                    if (escape == 'u' || escape.isDigit()) return ""
                    text.append(escape)
                    i += 2
                }
            }
        }
        if (!closed && !quoted) return ""
        if (closed || flush) return restore(text.toString())
        // Do not flash a half-arrived placeholder such as "{{" or "{{PHONE_" in the UI.
        val decoded = text.toString()
        val safe = restoreVisiblePrefix(decoded, flush = false)
        return if (decoded.endsWith("{{")) decoded.dropLast(2) else safe
    }

    fun redactMessage(message: OpenAiMessage): OpenAiMessage {
        if (!enabled) return message
        val content = when (val c = message.content) {
            is JsonPrimitive -> if (c.isString) {
                val raw = c.contentOrNull.orEmpty()
                if (message.role == "tool") {
                    JsonPrimitive(redactToolResult(raw))
                } else JsonPrimitive(redactPayload(raw))
            } else c
            is JsonArray -> redactContentParts(c)
            is JsonObject -> redactJsonElement(c)
            else -> c
        }
        val calls = message.toolCalls?.map { call ->
            call.copy(function = call.function.copy(
                name = call.function.name,
                arguments = redactToolArguments(call.function.arguments)
            ))
        }
        return message.copy(content = content, toolCalls = calls)
    }

    /** Parse standalone JSON payloads so values containing quotes or newlines stay valid. */
    private fun redactPayload(raw: String): String {
        val first = raw.firstOrNull { !it.isWhitespace() } ?: return raw
        if (first == '{' || first == '[') {
            return runCatching { redactJsonText(raw) }.getOrElse { redact(raw) }
        }
        // Models and users often wrap JSON in Markdown fences or prose. Mask every complete
        // object/array fragment in place so field labels such as "title" still work there.
        val block = Regex("""(?s)(```(?:json)?\s*)(\{.*?\}|\[.*?\])(\s*```)""")
        var out = block.replace(raw) { m -> m.groupValues[1] + redactPayload(m.groupValues[2]) + m.groupValues[3] }
        val start = EMBEDDED_JSON_START.find(out)
        if (start != null) {
            val end = balancedJsonEnd(out, start.range.first)
            if (end > start.range.first) {
                val candidate = out.substring(start.range.first, end)
                val masked = runCatching { redactJsonText(candidate) }.getOrNull()
                if (masked != null) out = out.replaceRange(start.range.first, end, masked)
            }
        }
        return redact(out)
    }

    /** Returns the exclusive end of the first balanced JSON object/array, or -1. */
    private fun balancedJsonEnd(text: String, start: Int): Int {
        var depth = 0
        var quote = false
        var escaped = false
        for (i in start until text.length) {
            val ch = text[i]
            if (quote) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '"') quote = false
                continue
            }
            if (ch == '"') quote = true
            else if (ch == '{' || ch == '[') depth++
            else if (ch == '}' || ch == ']') {
                depth--
                if (depth == 0) return i + 1
            }
        }
        return -1
    }

    /** Tool results often hold task text or schedule JSON, so mask them structurally. */
    fun redactToolResult(raw: String): String {
        if (!enabled || raw.isBlank()) return raw
        return redactPayload(raw)
    }

    private fun redactContentParts(parts: JsonArray): JsonArray = buildJsonArray {
        parts.forEach { part ->
            val obj = runCatching { part.jsonObject }.getOrNull()
            if (obj == null) { add(JsonPrimitive(redact(part.toString()))); return@forEach }
            val type = (obj["type"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (type.contains("image", true) || type.contains("audio", true) || type.contains("file", true)) {
                // Raw media can contain un-OCR-able PII. With masking on it is never forwarded.
                return@forEach
            }
            add(buildJsonObject {
                obj.forEach { (key, value) ->
                    when {
                        (key == "text" || key == "content") && value is JsonPrimitive && value.isString ->
                            put(key, JsonPrimitive(redactPayload(value.contentOrNull.orEmpty())))
                        value is JsonObject || value is JsonArray -> put(key, redactJsonElement(value))
                        else -> put(key, value)
                    }
                }
            })
        }
    }

    fun restoreMessage(message: OpenAiMessage): OpenAiMessage {
        if (!enabled || records.isEmpty()) return message
        val content = when (val c = message.content) {
            is JsonPrimitive -> if (c.isString) JsonPrimitive(restore(c.contentOrNull.orEmpty())) else c
            is JsonArray -> JsonArray(c.map { part ->
                val obj = runCatching { part.jsonObject }.getOrNull() ?: return@map part
                val type = (obj["type"] as? JsonPrimitive)?.contentOrNull
                if (type == "text" || type == "input_text") {
                    val value = (obj["text"] as? JsonPrimitive)?.contentOrNull ?: return@map part
                    buildJsonObject { obj.forEach { (k, v) -> put(k, if (k == "text") JsonPrimitive(restore(value)) else v) } }
                } else part
            })
            else -> c
        }
        val calls = message.toolCalls?.map { call ->
            call.copy(function = call.function.copy(arguments = restoreToolArguments(call.function.arguments)))
        }
        return message.copy(content = content, toolCalls = calls)
    }

    fun restoreJsonString(raw: String): String {
        if (!enabled || records.isEmpty() || !raw.contains("{{")) return raw
        return runCatching { encode(restoreJsonElement(OpenAiClientFactory.json.parseToJsonElement(raw))) }.getOrElse { raw }
    }

    private fun restoreJsonElement(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> buildJsonObject { element.forEach { (k, v) -> put(k, restoreJsonElement(v)) } }
        is JsonArray -> buildJsonArray { element.forEach { add(restoreJsonElement(it)) } }
        is JsonPrimitive -> if (element.isString) JsonPrimitive(restore(element.contentOrNull.orEmpty())) else element
    }

    private fun encode(element: JsonElement): String = OpenAiClientFactory.json.encodeToString(JsonElement.serializer(), element)

    private fun recordFor(kind: String, rawNonce: String, index: String): Record? {
        val normalizedKind = kind.uppercase()
        return records["$normalizedKind:${rawNonce.uppercase()}:${index.toIntOrNull() ?: return null}"]
    }

    private fun isPlaceholderOnly(raw: String): Boolean = placeholderPattern.matches(raw.trim())

    private fun isKnownPlaceholder(raw: String): Boolean =
        exactPlaceholders.containsKey(raw) || recordForFlexibleToken(raw) != null

    /** Unknown provider-created placeholders must not reach any external search engine. */
    fun outboundSearchQuery(raw: String): String? {
        if (!enabled) return raw
        val masked = redact(raw)
        return masked.takeIf { it == raw && !containsPlaceholderMarker(it) }
    }

    private fun containsPlaceholderMarker(raw: String): Boolean =
        placeholderPattern.containsMatchIn(raw) || raw.contains("{{")

    private fun recordForFlexibleToken(token: String): Record? {
        val m = placeholderPattern.matchEntire(token) ?: return null
        return recordFor(m.groupValues[1], m.groupValues[2], m.groupValues[3])
    }

    private fun replaceGroup(input: String, regex: Regex, kind: PrivacyKind, groupIndex: Int = 0, accept: (String) -> Boolean = { true }): String = regex.replace(input) { match ->
        val group = match.groups[groupIndex] ?: return@replace match.value
        val raw = group.value
        if (raw.isEmpty() || isOwnPlaceholder(raw) || !accept(raw)) return@replace match.value
        val placeholder = placeholderFor(raw, kind)
        if (groupIndex == 0) placeholder else {
            val start = group.range.first - match.range.first
            val end = group.range.last - match.range.first + 1
            match.value.substring(0, start) + placeholder + match.value.substring(end)
        }
    }

    private fun placeholderFor(raw: String, kind: PrivacyKind): String {
        if (!enabled || raw.isEmpty() || isOwnPlaceholder(raw)) return raw
        return placeholderForFramed(raw, kind)
    }

    private fun placeholderForWholeValue(raw: String, kind: PrivacyKind): String {
        originalPlaceholders[raw]?.let { return it }
        val value = raw.trim()
        if (value.isEmpty() || isOwnPlaceholder(value)) return raw
        val accepted = when (kind) {
            PrivacyKind.PHONE -> phoneDigits(value) != null || isLandline(value)
            PrivacyKind.EMAIL -> EMAIL.matches(value)
            PrivacyKind.ID_CARD -> isValidChineseId(value) || value.matches(Regex("""(?i)\d{15}|\d{17}[0-9X]"""))
            PrivacyKind.BANK_CARD -> luhnDigits(value) != null
            PrivacyKind.PASSPORT -> value.matches(Regex("""[A-Za-z0-9]{5,20}"""))
            PrivacyKind.STUDENT_ID -> value.matches(Regex("""[A-Za-z0-9_-]{4,24}"""))
            PrivacyKind.NAME -> value.length in 2..60 && !isGenericFieldWord(value) && !value.contains('\n')
            PrivacyKind.SCHOOL, PrivacyKind.ORGANIZATION, PrivacyKind.ACCOUNT, PrivacyKind.EDUCATION ->
                value.length in 2..160 && !isGenericFieldWord(value)
            PrivacyKind.ADDRESS -> value.length in 4..200 && !isGenericFieldWord(value)
            PrivacyKind.CREDENTIAL -> value.length >= 4
            PrivacyKind.NETWORK -> isIpv4(value) || MAC.matches(value)
            PrivacyKind.CUSTOM -> terms.any { it.equals(value, ignoreCase = true) } ||
                (value.length in 2..2_000 && !isOwnPlaceholder(value))
        }
        return if (accepted) placeholderForFramed(raw, kind) else redact(raw)
    }

    private fun placeholderForFramed(raw: String, kind: PrivacyKind): String {
        originalPlaceholders[raw]?.let { return it }
        if (raw.isEmpty() || raw.length > 2_000 || placeholderPattern.containsMatchIn(raw)) return raw
        val index = (counters[kind] ?: 0) + 1
        counters[kind] = index
        val placeholder = "{{${kind.token}_${nonce}_${index}}}"
        records["${kind.token}:$nonce:$index"] = Record(kind.token, nonce, index, raw)
        exactPlaceholders[placeholder] = raw
        originalPlaceholders[raw] = placeholder
        return placeholder
    }

    private fun isOwnPlaceholder(raw: String): Boolean = ownPlaceholder.matches(raw.trim())

    private fun isClearlyNumericIdentifier(before: String, raw: String): Boolean {
        val p = before.lowercase()
        if (p.contains("订单") || p.contains("order") || p.contains("编号") ||
            p.contains("单号") || p.contains("tracking") || p.contains("序号")) return true
        // A phone-shaped run inside a longer digit identifier is not a phone.
        return before.lastOrNull()?.let { it.isDigit() || it == '.' } == true ||
            Regex("""(?:id|code|no\.?|sku|uid)\s*[:：=]\s*$""").containsMatchIn(p)
    }

    private fun String.takeBeforeFirst(raw: String): String {
        val at = indexOf(raw)
        return if (at < 0) this else substring(maxOf(0, at - 26), at)
    }

    private fun redactSelfIntroducedName(input: String): String {
        val labelled = Regex("""(我的名字\s*(?:是|叫)\s*|我名叫\s*|我的?姓名\s*(?:是|为)\s*|本人姓名\s*(?:是|为)\s*)([\p{IsHan}·•]{2,5})(?=\s|[,，。.;；!！?？]|今年|现在|来自|在|的|$)""")
        val out = labelled.replace(input) { m ->
            val prefix = m.groups[1]?.value.orEmpty()
            val value = m.groups[2]?.value.orEmpty()
            if (isGenericFieldWord(value)) m.value else prefix + placeholderFor(value, PrivacyKind.NAME)
        }
        val selfIntro = Regex("""((?:我叫)\s*)([\p{IsHan}·•]{2,5})(?=\s*(?:[,，。.;；!！?？]|今年|现在|来自|在|是|想|要|准备|刚|同学|老师|的|$))""")
        return selfIntro.replace(out) { m ->
            val prefix = m.groups[1]?.value.orEmpty()
            val value = m.groups[2]?.value.orEmpty()
            if (isGenericFieldWord(value)) m.value else prefix + placeholderFor(value, PrivacyKind.NAME)
        }
    }

    private fun redactHomeAddress(input: String): String {
        val pattern = Regex("""((?:我家?住在|居住在|现居住在|现居|住在|老家在)\s*)([^，,。；;！？!?\n]{2,48}?(?:省|自治区|市|区|县|镇|乡|村|路|街|巷|小区|花园|公寓|宿舍|号楼|栋|单元|室))(?=\s|[,，。.;；!！?？]|$)""")
        return pattern.replace(input) { m ->
            val prefix = m.groups[1]?.value.orEmpty()
            val value = m.groups[2]?.value.orEmpty()
            if (value.length < 2 || isGenericFieldWord(value)) m.value else prefix + placeholderFor(value, PrivacyKind.ADDRESS)
        }
    }

    private fun redactSchools(input: String): String {
        var out = SCHOOL_CONTEXT.replace(input) { m ->
            val prefix = m.groups[1]?.value.orEmpty()
            val value = m.groups[2]?.value.orEmpty()
            if (value.length < 4) m.value else prefix + placeholderFor(value, PrivacyKind.SCHOOL)
        }
        out = SCHOOL_STANDALONE.replace(out) { m ->
            val prefix = m.groups[1]?.value.orEmpty()
            val value = m.groups[2]?.value.orEmpty()
            if (value.length < 4) m.value else prefix + placeholderFor(value, PrivacyKind.SCHOOL)
        }
        val english = Regex("""\b([A-Z][A-Za-z0-9.'’&\-]+(?:\s+[A-Z][A-Za-z0-9.'’&\-]+){0,5}\s+(?:University|College|Institute|School))\b""")
        return english.replace(out) { m -> placeholderFor(m.value, PrivacyKind.SCHOOL) }
    }

    private fun privacyKindOf(hint: String): PrivacyKind? = when (hint.uppercase()) {
        "PHONE" -> PrivacyKind.PHONE; "EMAIL" -> PrivacyKind.EMAIL; "ID_CARD" -> PrivacyKind.ID_CARD
        "BANK_CARD" -> PrivacyKind.BANK_CARD; "PASSPORT" -> PrivacyKind.PASSPORT
        "STUDENT_ID" -> PrivacyKind.STUDENT_ID; "NAME" -> PrivacyKind.NAME; "SCHOOL" -> PrivacyKind.SCHOOL
        "ADDRESS" -> PrivacyKind.ADDRESS; "ORG" -> PrivacyKind.ORGANIZATION; "ACCOUNT" -> PrivacyKind.ACCOUNT
        "EDU" -> PrivacyKind.EDUCATION; "SECRET" -> PrivacyKind.CREDENTIAL; "NETWORK" -> PrivacyKind.NETWORK
        "CUSTOM" -> PrivacyKind.CUSTOM; else -> null
    }

    companion object {
        private val FLAGS_SET = setOf(RegexOption.IGNORE_CASE)
        // Free-text fields in tool arguments are masked as whole values. IDs, enums, dates,
        // tool names and structural keys deliberately stay untouched.
        private val MASKED_ARGUMENT_FIELDS = setOf(
            "query", "search", "searchquery", "keyword", "keywords",
            "usertext", "prompt", "notes", "note", "context", "content", "body", "message"
        )
        // Short labels and titles such as "取快递"/"复习" stay intact; the same values
        // remain protected when they contain phone numbers, email, IDs or labelled PII.
        private val SENSITIVE_SCHEMA_KEYS = setOf("phone", "email", "身份证", "bankcard", "studentid", "name", "address", "pass" + "word", "apikey", "token", "secret", "filename", "path")
        private val STRUCTURED_TASK_CONTENT_FIELDS = setOf(
            "title", "description", "projectgroup", "group", "category",
            "coursename", "location", "organization", "org"
        )
        private val OTHER_TOOL_STRING_FIELDS = setOf("query", "keyword", "search", "body", "content")
        private val REPLY_OBJECT_PREFIX = Regex("^\\s*\\{\\s*\"reply\"\\s*:\\s*\"")
        private val PROBABLE_JSON_OBJECT = Regex("""^\s*\{\s*(?:"|\{|$)""")
        private val PROBABLE_JSON_ARRAY = Regex("""\[\s*\{""")

        fun newNonce(): String = UUID.randomUUID().toString().replace("-", "").take(6).uppercase()
        fun normalizeCustomTerms(raw: List<String>): List<String> = raw.asSequence()
            .map { it.trim() }.filter { it.length in 2..100 }.distinct().take(200).toList()
        fun normalizeTermsText(text: String): List<String> =
            normalizeCustomTerms(text.lines().flatMap { it.split(',', '，', ';', '；') })
        fun containsSensitive(text: String, customTerms: List<String>): Boolean {
            if (text.isBlank()) return false
            val r = PrivacyRedactor(customTerms)
            return r.redact(text) != text || placeholderPattern.containsMatchIn(text)
        }
        private val placeholderPattern = Regex("""\{\{\s*([A-Za-z][A-Za-z_]*)_([A-Za-z0-9]+)_(\d+)\s*\}\}""")
        private val ATTACHMENT_NAME = Regex("""(【附件:\s*)([^\n】]{1,180})】""", FLAGS_SET)
        private val JSON_FILENAME = Regex("""("filename"\s*:\s*")((?:\\.|[^"\\])*)""", FLAGS_SET)
        private val EMBEDDED_JSON_START = Regex("""\{\s*"(?:query|title|description|reply|tasks|tasks_list)"\s*:""", FLAGS_SET)
        private val LABEL_PHONE_CN = Regex("""((?:手机号码|手机号|手机|联系电话|电话|座机)\s*(?:号码\s*)?(?:[:：]|是|为|=|->)\s*)((?:\+?86[\s-]?)?1[3-9]\d(?:[\s-]?\d){8})""", FLAGS_SET)
        private val LABEL_PHONE_EN = Regex("""(\b(?:phone|mobile|tel|telephone|cell)\s*(?:number|no\.?)?\s*[:：=]\s*)((?:\+?86[\s-]?)?1[3-9]\d(?:[\s-]?\d){8}|[+\d][\d ()\-]{6,22}\d)""", FLAGS_SET)
        private val LABEL_EMAIL_CN = Regex("""((?:电子邮箱|邮箱地址|邮箱|邮件地址|电子邮件)\s*(?:[:：]|是|为|=)\s*)([A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,24})""", FLAGS_SET)
        private val LABEL_EMAIL_EN = Regex("""(\b(?:email|e-mail|mail)\s*(?:address)?\s*[:：=]\s*)([A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,24})""", FLAGS_SET)
        private val LABEL_ID_CN = Regex("""((?:身份证号码|身份证号|身份证|证件号码|证件号|公民身份号码)\s*(?:[:：]|是|为|=)\s*)((?:\d{15}|\d{17}[0-9Xx])(?![\dA-Za-z]))""", FLAGS_SET)
        private val LABEL_ID_EN = Regex("""(\b(?:id\s*card|identity\s*(?:card|number)|national\s*id)\s*[:：=]\s*)((?:\d{15}|\d{17}[0-9Xx])(?![\dA-Za-z]))""", FLAGS_SET)
        private val LABEL_PASSPORT_CN = Regex("""((?:护照号码|护照号|护照|港澳通行证|台湾通行证)\s*(?:[:：]|是|为|=)\s*)([A-Za-z0-9]{5,20})(?![\dA-Za-z])""", FLAGS_SET)
        private val LABEL_BANK_CN = Regex("""((?:银行卡号码|银行卡号|银行卡|储蓄卡号|信用卡号|收款账户)\s*(?:[:：]|是|为|=)\s*)((?:\d[\s-]?){13,19})(?!\d)""", FLAGS_SET)
        private val LABEL_STUDENT_CN = Regex("""((?:学号|学籍号|校园卡号|图书证号|工号)\s*(?:[:：]|是|为|=|\s)\s*)([A-Za-z0-9][A-Za-z0-9_-]{3,23})(?![\dA-Za-z])""", FLAGS_SET)
        private val LABEL_STUDENT_EN = Regex("""(\b(?:student\s*(?:id|number|no\.?)|studentid|matric(?:ulation)?\s*(?:id|number)?)\s*[:：=]\s*)([A-Za-z0-9][A-Za-z0-9_-]{3,23})""", FLAGS_SET)
        private val LABEL_NAME_CN = Regex("""((?:姓名|学生姓名|学生|教师姓名|老师姓名|任课教师|教师|班主任|联系人|收件人|发件人|班长|真实姓名)\s*(?:[:：]|是|为|=)\s*)([\p{IsHan}·•]{2,5}|[A-Za-z][A-Za-z .'\-]{1,40})""", FLAGS_SET)
        private val LABEL_NAME_EN = Regex("""(\b(?:full\s*name|real\s*name|student\s*name|teacher\s*name|contact\s*name|recipient(?:\s*name)?|sender(?:\s*name)?|username|user\s*name)\s*[:：=]\s*)([A-Za-z][A-Za-z .'\-]{1,50}|[\p{IsHan}·•]{2,5})""", FLAGS_SET)
        private val LABEL_SCHOOL_CN = Regex("""((?:就读学校|毕业学校|学校名称|院校名称|所在学校|学校|院校|大学|学院)\s*(?:[:：]|是|为|=)\s*)([^\n，,。；;！？!?]{2,40}?(?:大学|学院|学校|职业技术学院|职业学院)(?:[\p{IsHan}A-Za-z0-9]{0,10}?校区)?)""", FLAGS_SET)
        private val LABEL_SCHOOL_EN = Regex("""(\b(?:school|university|college|institution)\s*[:：=]\s*)([A-Za-z][A-Za-z0-9 .'&\-]{2,80})""", FLAGS_SET)
        private val LABEL_ORG_CN = Regex("""((?:公司名称|单位名称|工作单位|公司|单位|组织|部门|社团)\s*(?:[:：]|是|为|=)\s*)([^\n，,。；;！？!?]{2,60})""", FLAGS_SET)
        private val LABEL_ADDRESS_CN = Regex("""((?:家庭住址|家庭地址|收货地址|邮寄地址|通讯地址|详细地址|居住地址|住址|地址)\s*(?:[:：]|是|为|=)\s*)([^\n，,。；;！？!?]{4,120})""", FLAGS_SET)
        private val LABEL_ADDRESS_EN = Regex("""(\b(?:home\s*address|mailing\s*address|shipping\s*address|address)\s*[:：=]\s*)([^\n,;]{4,120})""", FLAGS_SET)
        private val LABEL_ACCOUNT_CN = Regex("""((?:账号|帐号|用户名|登录名|昵称|微信号|QQ号|微信|支付宝|支付宝账号)\s*(?:[:：]|是|为|=)\s*)([A-Za-z0-9_.@\-]{3,80}|[\p{IsHan}·•]{2,20})""", FLAGS_SET)
        private val LABEL_EDUCATION_CN = Regex("""((?:专业|学院|院系|系别|班级|年级|班级名称|专业班级)\s*(?:[:：]|是|为|=)\s*)([^\n，,。；;！？!?]{2,50})""", FLAGS_SET)
        private val LABEL_IP_EN = Regex("""(\b(?:ip\s*address|ip|host)\s*[:：=]\s*)(\d{1,3}(?:\.\d{1,3}){3})\b""", FLAGS_SET)
        private val LABEL_CREDENTIAL = Regex("""((?:password|passwd|pwd|passcode|api[_ -]?key|apikey|access[_ -]?token|refresh[_ -]?token|auth[_ -]?token|token|secret|client[_ -]?secret|cookie|session[_ -]?id|密码|口令|令牌|密钥|授权码|cookie)\s*[:：=]\s*["']?)([^\s"'`，,。；;]{4,400})""", FLAGS_SET)
        private val PRIVATE_KEY_FULL = Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z ]*PRIVATE KEY-----""")
        private val PRIVATE_KEY_OPEN = Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*""")
        private val URL_USERINFO = Regex("""(?<=//)([^/\s:@]{1,80}):([^@\s/]{1,200})@""")
        private val URL_SECRET = Regex("""([?&](?:token|access_token|refresh_token|id_token|api_key|apikey|key|secret|password|passwd|pwd|session|sessionid|sid|auth|signature|sig|email|mail|phone|mobile|tel|code)=)([^&#\s]+)""", FLAGS_SET)
        private val BEARER_TOKEN = Regex("""(\bBearer\s+)([A-Za-z0-9._~+/=\-]{12,})""")
        private val TOKEN_PATTERNS = listOf(
            Regex("""\b(?:sk-(?:proj-|live-|test-|svcacct-)?[A-Za-z0-9_-]{16,}|gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|glpat-[A-Za-z0-9_-]{16,}|xox[baprs]-[A-Za-z0-9-]{10,}|AKIA[0-9A-Z]{16}|AIza[0-9A-Za-z_-]{35})\b"""),
            Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b""")
        )
        private val EMAIL = Regex("""(?<![A-Za-z0-9._%+\-])[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,24}(?![A-Za-z0-9.\-])""")
        private val CHINESE_ID = Regex("""(?<![0-9A-Za-z])\d{17}[0-9Xx](?![0-9A-Za-z])""")
        private val BANK_CARD = Regex("""(?<!\d)(?:\d[ -]?){15,18}\d(?!\d)""")
        private val MOBILE = Regex("""(?<!\d)(?:\+?86[- ]?)?1[3-9]\d(?:[- ]?\d{4}){2}(?!\d)""")
        private val IPV4 = Regex("""(?<![\d.])(?:\d{1,3}\.){3}\d{1,3}(?![\d.])""")
        private val MAC = Regex("""(?<![0-9A-Fa-f:-])(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}(?![0-9A-Fa-f:-])""")
        private val STANDALONE_STUDENT_ID = Regex("""(?<![\dA-Za-z])(?:[A-Z]{1,4}\d{6,14}|\d{8,14})(?![\dA-Za-z])""")
        private val SCHOOL_CONTEXT = Regex("""((?:就读于|就读|毕业于|毕业自|在读于|在读|来自|考上|考上了|考入|想考|打算考|备考|准备考|报考|报考了|录取到|本科(?:是|为|读)?|目标院校(?:是|为)?|梦校(?:是|为)?)\s*)([\p{IsHan}A-Za-z][\p{IsHan}A-Za-z0-9·]{1,22}?(?:大学|学院|学校)(?:[\p{IsHan}A-Za-z0-9]{0,8}?校区)?)(?=[\s，,。；;！？!?、]|(?:读书|学习|上学|毕业|读研|考研|就读|的|里|中|附近|是)|$)""")
        private val SCHOOL_STANDALONE = Regex("""(^|[\s|｜，,。；;：:（(\[])([\p{IsHan}]{2,16}?(?:职业技术学院|职业学院|师范大学|理工大学|科技大学|财经大学|农业大学|医科大学|工业大学|交通大学|政法大学|外国语大学|传媒大学|艺术学院|音乐学院|体育学院|大学|学院|学校))(?=$|[\s|｜，,。；;：:）)\]】]|(?:[一二三四五六七八九]|20\d{2})[年级届]|新生|学生|课程表|课表)""", setOf(RegexOption.MULTILINE))
        private val GENERIC_NAME_WORDS = setOf("姓名", "学生", "老师", "教师", "用户", "联系人", "收件人", "发件人", "同学", "他", "她", "它", "大家", "别人", "自己", "本人", "某人", "这个人", "一个人", "好人", "坏人", "外卖", "快递", "车", "出租车", "滴滴", "醒", "起床", "什么", "怎么", "名字", "同学你", "老师好", "对方", "朋友", "家人", "父母", "妈妈", "爸爸", "哥哥", "姐姐", "弟弟", "妹妹", "爷爷", "奶奶", "室友", "舍友", "班长", "主任", "校长", "医生", "司机", "师傅", "阿姨", "叔叔", "同事", "同学们", "老师们")

        private val FIELD = mapOf(
            "phone" to "PHONE", "mobile" to "PHONE", "telephone" to "PHONE", "tel" to "PHONE",
            "手机号" to "PHONE", "手机号码" to "PHONE", "联系电话" to "PHONE", "电话" to "PHONE",
            "email" to "EMAIL", "mail" to "EMAIL", "邮箱" to "EMAIL", "电子邮箱" to "EMAIL",
            "idcard" to "ID_CARD", "identitycard" to "ID_CARD", "nationalid" to "ID_CARD",
            "身份证" to "ID_CARD", "身份证号" to "ID_CARD", "证件号" to "ID_CARD",
            "bankcard" to "BANK_CARD", "cardnumber" to "BANK_CARD", "银行卡" to "BANK_CARD", "银行卡号" to "BANK_CARD",
            "passport" to "PASSPORT", "passportnumber" to "PASSPORT", "护照" to "PASSPORT", "护照号" to "PASSPORT",
            "studentid" to "STUDENT_ID", "studentnumber" to "STUDENT_ID", "学号" to "STUDENT_ID", "工号" to "STUDENT_ID",
            "name" to "NAME", "fullname" to "NAME", "studentname" to "NAME", "username" to "NAME",
            "姓名" to "NAME", "真实姓名" to "NAME", "学生姓名" to "NAME",
            "school" to "SCHOOL", "university" to "SCHOOL", "college" to "SCHOOL", "学校" to "SCHOOL", "学校名称" to "SCHOOL",
            "address" to "ADDRESS", "homeaddress" to "ADDRESS", "住址" to "ADDRESS", "地址" to "ADDRESS",
            "home_address" to "ADDRESS", "收货地址" to "ADDRESS",
            "organization" to "ORG", "company" to "ORG", "单位" to "ORG", "公司" to "ORG", "部门" to "ORG",
            "account" to "ACCOUNT", "accountname" to "ACCOUNT", "账号" to "ACCOUNT", "用户名" to "ACCOUNT",
            "payment" to "ACCOUNT", "payee" to "ACCOUNT", "收款人" to "ACCOUNT",
            "major" to "EDU", "department" to "EDU", "classname" to "EDU", "专业" to "EDU", "院系" to "EDU", "班级" to "EDU",
            "password" to "SECRET", "passwd" to "SECRET", "pwd" to "SECRET", "secret" to "SECRET",
            "token" to "SECRET", "apikey" to "SECRET", "accesstoken" to "SECRET",
            "refreshtoken" to "SECRET", "authtoken" to "SECRET", "cookie" to "SECRET",
            "密码" to "SECRET", "口令" to "SECRET", "密钥" to "SECRET", "令牌" to "SECRET", "授权码" to "SECRET",
            "ip" to "NETWORK", "ipaddress" to "NETWORK", "mac" to "NETWORK",
            "filename" to "CUSTOM", "path" to "CUSTOM"
        )

        private fun fieldKind(key: String): String? {
            val normalized = key.lowercase().filter { it.isLetterOrDigit() || it.code > 127 }
            if (normalized in STRUCTURED_TASK_CONTENT_FIELDS) return "TITLE"
            if (normalized in MASKED_ARGUMENT_FIELDS || normalized in OTHER_TOOL_STRING_FIELDS) return "TASK_TEXT"
            FIELD[normalized]?.let { return it }
            // Keep matching predictable: a long prompt-like key is not a data field.
            if (key.length > 48) return null
            return when {
                normalized in setOf("name", "username") -> "NAME"
                else -> null
            }
        }

        private fun digits(raw: String): String = raw.filter { it.isDigit() }

        private fun phoneDigits(raw: String): String? {
            var value = digits(raw)
            if (value.length == 13 && value.startsWith("86")) value = value.drop(2)
            return value.takeIf { it.length == 11 && it.matches(Regex("""1[3-9]\d{9}""")) }
        }

        private fun isLandline(raw: String): Boolean =
            Regex("""^\d{3,4}-\d{7,8}$""").matches(raw.trim())

        private fun luhnDigits(raw: String): String? {
            val value = digits(raw)
            if (value.length !in 16..19) return null
            var sum = 0
            var alternate = false
            for (i in value.lastIndex downTo 0) {
                var n = value[i] - '0'
                if (alternate) {
                    n *= 2
                    if (n > 9) n -= 9
                }
                sum += n
                alternate = !alternate
            }
            return value.takeIf { sum % 10 == 0 }
        }

        private fun isValidChineseId(raw: String): Boolean {
            val value = raw.trim().uppercase()
            if (!value.matches(Regex("""\d{17}[0-9X]"""))) return false
            val year = value.substring(6, 10).toIntOrNull() ?: return false
            val month = value.substring(10, 12).toIntOrNull() ?: return false
            val day = value.substring(12, 14).toIntOrNull() ?: return false
            val validDate = runCatching { LocalDate.of(year, month, day) }.isSuccess &&
                year in 1900..LocalDate.now().year
            if (!validDate) return false
            val weights = intArrayOf(7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
            val checks = "10X98765432"
            var sum = 0
            for (i in weights.indices) sum += (value[i] - '0') * weights[i]
            return value[17] == checks[sum % 11]
        }

        private fun isIpv4(raw: String): Boolean {
            val parts = raw.trim().split('.')
            if (parts.size != 4) return false
            return parts.all { part ->
                part.isNotEmpty() && part.all(Char::isDigit) &&
                    (part.length == 1 || part[0] != '0') &&
                    (part.toIntOrNull() ?: -1) in 0..255
            }
        }

        private fun looksLikeStudentId(raw: String): Boolean {
            val value = raw.trim()
            if (value.length !in 8..14) return false
            if (value.any { it !in 'A'..'Z' && it !in 'a'..'z' && it !in '0'..'9' }) return false
            if (Regex("""^(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])$""").matches(value)) return false
            if (Regex("""^\d{8,14}$""").matches(value)) {
                // 12+ digit bare numbers are much more often order/tracking identifiers than student IDs.
                // Explicit labels (`学号: ...`) are handled by LABEL_STUDENT_CN before this fallback.
                return value.length in 8..11 && (value.startsWith("19") || value.startsWith("20"))
            }
            // Mixed letter/digit values are often course or order codes; require at least 3 digits and a stable length.
            return value.count(Char::isDigit) >= 3 && (value.any(Char::isLetter) || value.length >= 10)
        }

        private fun isPromptSyntax(raw: String): Boolean =
            raw.contains('%') || raw.contains(36.toChar()) || raw.contains('{')

        private fun isGenericFieldWord(raw: String): Boolean =
            raw.trim() in GENERIC_NAME_WORDS
    }
}
