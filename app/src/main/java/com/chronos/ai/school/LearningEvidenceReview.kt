package com.chronos.ai.school

import java.time.LocalDate
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.serialization.Serializable

@Serializable
data class EvidenceFinding(val claim: String = "", val sourceIds: List<String> = emptyList(), val agrees: Boolean = false,
    val note: String = "", val quotes: Map<String, String> = emptyMap())
@Serializable
data class EvidenceReview(val status: String = "INSUFFICIENT", val summary: String = "", val findings: List<EvidenceFinding> = emptyList())

/** Domain suffixes are clues, never a proof of a claim. */
object LearningEvidencePolicy {
    const val UNKNOWN = "UNKNOWN"
    const val SINGLE_SOURCE = "SINGLE_SOURCE"
    const val CORROBORATED = "INDEPENDENTLY_CORROBORATED"
    const val CONFLICT = "CONFLICT"
    const val STALE = "OUTDATED"
    const val INSUFFICIENT = "INSUFFICIENT"

    internal data class ReviewPacket(val text: String, val sources: List<Triple<String, LearningMaterial, String>>)

    /** The verifier can quote only the exact bounded text shown to it, including on long pages. */
    internal fun forReview(topic: String, pending: PendingResearch): ReviewPacket {
        val pages = pending.result.materials.filter { it.state == MaterialState.INDEXED.name }
            .distinctBy { it.contentHash }.take(4)
        val text = StringBuilder()
        val sources = mutableListOf<Triple<String, LearningMaterial, String>>()
        for ((index, material) in pages.withIndex()) {
            val body = pending.bodies[material.id] ?: continue
            val id = "S" + (sources.size + 1)
            val header = "来源 $id\n站点：" + material.host.take(255) + "\n域名线索：" + material.sourceTier.take(60) +
                "\n发布日期：" + (material.publishedDate?.take(10) ?: "未知") +
                "\n标题：" + material.title.replace(Regex("\\s+"), " ").take(140) + "\n摘录："
            val available = ((5_500 - text.length) / (pages.size - index) - header.length - 2).coerceIn(0, 1_400)
            val excerpt = LearningRetrieval.search(material.id, material.title, body, topic, 3, 1_800)
                .joinToString("\n…\n") { it.excerpt }.ifBlank { body.take(available) }.take(available)
            if (excerpt.isBlank()) continue
            text.append(header).append(excerpt).append("\n\n")
            sources += Triple(id, material, excerpt)
        }
        return ReviewPacket(text.toString(), sources)
    }

    fun tier(host: String, fetched: Boolean): String {
        if (!fetched) return "SEARCH_SNIPPET"
        val h = host.lowercase().removePrefix("www.")
        return when {
            listOf("neea.edu.cn", "neea.cn", "ielts.org", "ets.org", "collegeboard.org").any { h == it || h.endsWith(".$it") } -> "KNOWN_PROVIDER_DOMAIN_CLUE"
            h == "gov.cn" || h.endsWith(".gov.cn") || h.endsWith(".gov") -> "GOVERNMENT_DOMAIN_CLUE"
            h == "edu.cn" || h.endsWith(".edu.cn") || h.endsWith(".edu") -> "EDUCATION_DOMAIN_CLUE"
            else -> "INDEPENDENT_DOMAIN"
        }
    }

    fun isTimeSensitive(query: String) = exam.containsMatchIn(query) ||
        Regex("报名|时间|日期|截止|政策|大纲|版本|发布|更新|schedule|deadline|syllabus", RegexOption.IGNORE_CASE).containsMatchIn(query)
    fun siteKey(host: String): String {
        val normalized = host.lowercase().removePrefix("www.").trimEnd('.')
        return ("https://" + normalized).toHttpUrlOrNull()?.topPrivateDomain() ?: normalized
    }
    fun stale(publishedDate: String?, query: String, today: LocalDate = LocalDate.now()): Boolean {
        val published = publishedDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return false
        if (published.isAfter(today.plusDays(1))) return true
        val age = java.time.temporal.ChronoUnit.DAYS.between(published, today)
        return if (isTimeSensitive(query)) age > 366 else age > 5 * 366
    }

    fun publishedDate(html: String): String? {
        fun normalize(value: String?): String? {
            val raw = value?.trim()?.take(80) ?: return null
            val day = Regex("^\\d{4}-\\d{2}-\\d{2}").find(raw)?.value
            if (day != null && runCatching { LocalDate.parse(day) }.isSuccess) return day
            return runCatching { java.time.OffsetDateTime.parse(raw).toLocalDate().toString() }.getOrNull()
                ?: runCatching { java.time.Instant.parse(raw).atZone(java.time.ZoneOffset.UTC).toLocalDate().toString() }.getOrNull()
        }
        fun attributes(tag: String): Map<String, String> {
            val result = mutableMapOf<String, String>()
            val pattern = Regex("(?i)([a-z_:][-a-z0-9_:]*)\\s*=\\s*")
            for (match in pattern.findAll(tag).take(100)) {
                val start = match.range.last + 1
                if (start >= tag.length) continue
                val quote = tag[start]
                if (quote.code != 34 && quote.code != 39) continue
                val end = tag.indexOf(quote, start + 1)
                if (end > start) result[match.groupValues[1].lowercase()] = tag.substring(start + 1, end)
            }
            return result
        }
        for (match in Regex("(?is)<meta\\b[^>]{0,1200}>").findAll(html).take(500)) {
            val attrs = attributes(match.value)
            val key = (attrs["property"] ?: attrs["name"] ?: attrs["itemprop"]).orEmpty().lowercase()
            if (key in setOf("article:published_time", "datepublished", "date.published", "pubdate")) {
                normalize(attrs["content"] ?: attrs["datetime"])?.let { return it }
            }
        }
        val q = 34.toChar()
        val jsonPattern = Regex("(?is)" + q + "datePublished" + q + "\\s*:\\s*" + q + "([^" + q + "]+)" + q)
        val jsonLd = jsonPattern.find(html)?.groupValues?.getOrNull(1)
        normalize(jsonLd)?.let { return it }
        for (match in Regex("(?is)<time\\b[^>]{0,800}>").findAll(html).take(500)) {
            val attrs = attributes(match.value)
            val itemProp = attrs["itemprop"].orEmpty().lowercase()
            val classes = attrs["class"].orEmpty().lowercase().split(Regex("\\s+"))
            if (itemProp == "datepublished" || classes.any { it in setOf("publication-date", "published-date") }) {
                normalize(attrs["datetime"])?.let { return it }
            }
        }
        val explicit = Regex("""(?:发布时间|发布日期|发稿时间|发布于)\s*[：:]?\s*(\d{4})[年./-](\d{1,2})[月./-](\d{1,2})""")
            .find(html.replace(Regex("<[^>]{1,300}>"), " "))?.groupValues
        if (explicit != null) return runCatching {
            LocalDate.of(explicit[1].toInt(), explicit[2].toInt(), explicit[3].toInt()).toString()
        }.getOrNull()
        return null
    }

    private fun compact(text: String) = text.filterNot(Char::isWhitespace)
    private val dayPattern = Regex("""(?<!\d)(?:(\d{4})\s*[年./-]\s*)?(\d{1,2})\s*[月./-]\s*(\d{1,2})(?:\s*[日号])?(?!\d)""")
    private val exam = Regex("四级|六级|四[、/和与]?六级|考试|备考|考研|高考|雅思|托福|CET[- ]?[46]|IELTS|TOEFL|\\bexams?\\b", RegexOption.IGNORE_CASE)
    private val otherEvent = Regex("报名|缴费|准考证|查分|成绩查询|开学|放假|生日|出发|上次|去年|上回|取消|延期")
    private val cetFour = Regex("四级|CET[- ]?4", RegexOption.IGNORE_CASE)
    private val cetSix = Regex("六级|CET[- ]?6", RegexOption.IGNORE_CASE)
    private val cetBoth = Regex("四[、/和与]?六级|CET[- ]?4[/和、](?:CET[- ]?)?6", RegexOption.IGNORE_CASE)

    private fun sameExam(subject: String, quote: String): Boolean {
        if (!exam.containsMatchIn(quote)) return false
        if (cetBoth.containsMatchIn(subject)) return cetBoth.containsMatchIn(quote)
        if (cetFour.containsMatchIn(subject)) return cetFour.containsMatchIn(quote) || cetBoth.containsMatchIn(quote)
        if (cetSix.containsMatchIn(subject)) return cetSix.containsMatchIn(quote) || cetBoth.containsMatchIn(quote)
        for (pattern in listOf("雅思|IELTS", "托福|TOEFL", "考研|硕士研究生招生", "高考|普通高等学校招生")) {
            val test = Regex(pattern, RegexOption.IGNORE_CASE)
            if (test.containsMatchIn(subject)) return test.containsMatchIn(quote)
        }
        return true
    }

    private fun includesDay(text: String, date: LocalDate, requireYear: Boolean) = dayPattern.findAll(text).any { found ->
        val year = found.groupValues[1].toIntOrNull()
        (year == date.year || !requireYear && year == null) && found.groupValues[2].toInt() == date.monthValue &&
            found.groupValues[3].toInt() == date.dayOfMonth
    }

    /** Date-sensitive plans may use an explicit user date or a date visible in
     * independent quoted originals, including an exam provider / government clue. */
    fun canUseDeadline(draft: GoalCoachResponse, learnerText: String, result: LearningResearchResult?): Boolean {
        val subject = draft.title + " " + draft.outcome
        val request = subject + " " + learnerText
        if (!exam.containsMatchIn(request)) return true
        val date = draft.targetDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: return !Regex("下次|下一次|下场|下一场|最近一次|考试前|考前|next exam", RegexOption.IGNORE_CASE).containsMatchIn(request)
        val dateClauses = learnerText.split(Regex("[，,。！？；;\\n]"))
            .filter { dayPattern.containsMatchIn(it) && !otherEvent.containsMatchIn(it) &&
                !Regex("不是|并非|不要|改掉|不按|不确定|可能|大概").containsMatchIn(it) }
        // The latest unambiguous learner-supplied date wins over older conversation turns.
        if (dateClauses.isNotEmpty()) return includesDay(dateClauses.last(), date, false)
        val review = result?.review ?: return false
        if (review.status != CORROBORATED) return false
        val known = result.materials.associateBy { it.id }
        return review.findings.any { finding ->
            val evidence = finding.quotes.filterValues { text ->
                includesDay(text, date, true) && sameExam(request, text) && !otherEvent.containsMatchIn(text) &&
                    dayPattern.findAll(text).count() == 1
            }.keys.mapNotNull { known[it] }
            finding.agrees && evidence.map { siteKey(it.host) }.distinct().size >= 2 &&
                evidence.any { it.sourceTier in setOf("GOVERNMENT_DOMAIN_CLUE", "KNOWN_PROVIDER_DOMAIN_CLUE") }
        }
    }

    fun normalize(
        review: EvidenceReview, materials: List<LearningMaterial>, query: String,
        excerpts: Map<String, String> = emptyMap(), today: LocalDate = LocalDate.now()
    ): EvidenceReview {
        val available = materials.filter { m ->
            m.kind == "PUBLIC_WEB" && m.state == "INDEXED" && m.host.isNotBlank() &&
                m.sourceTier != "SEARCH_SNIPPET" && m.contentHash.isNotBlank() &&
                m.sourceUrl.toHttpUrlOrNull()?.let { it.isHttps && it.host == m.host } == true
        }.distinctBy { it.contentHash }
        val known = available.associateBy { it.id }
        val matched = review.findings.take(8).mapNotNull { finding ->
            val ids = finding.sourceIds.distinct()
            if (finding.claim.isBlank() || ids.size !in 2..4) return@mapNotNull null
            val verified = ids.mapNotNull { id ->
                val quote = finding.quotes[id]?.trim().orEmpty()
                val original = excerpts[id].orEmpty()
                if (id in known && compact(quote).length in 6..240 && compact(original).contains(compact(quote))) id to quote else null
            }.toMap()
            if (verified.size != ids.size || ids.map { siteKey(known.getValue(it).host) }.distinct().size < 2) null
            else finding.copy(claim = finding.claim.take(240), sourceIds = ids, note = finding.note.take(200), quotes = verified)
        }
        val fresh = matched.filter { finding -> finding.sourceIds.all { id ->
            val published = known.getValue(id).publishedDate
            (!isTimeSensitive(query) || published != null) && !stale(published, query, today)
        } }
        val conflicts = fresh.filterNot { it.agrees }
        val agreeing = fresh.filter { it.agrees }
        val status = when {
            materials.isEmpty() -> UNKNOWN
            available.isEmpty() -> INSUFFICIENT
            conflicts.isNotEmpty() -> CONFLICT
            review.status == "CONVERGENT" && conflicts.isEmpty() && agreeing.isNotEmpty() -> CORROBORATED
            available.any { stale(it.publishedDate, query, today) } -> STALE
            available.map { siteKey(it.host) }.distinct().size == 1 -> SINGLE_SOURCE
            else -> INSUFFICIENT
        }
        val summary = when (status) {
            CONFLICT -> "不同站点的说法有分歧，请对照引文并以原始机构公告为准。"
            STALE -> "存在过期资料，暂不能据此确定当前日期、政策或大纲。"
            CORROBORATED -> "不同站点的原文摘录支持同一要点。仍请以原始公告为准。"
            SINGLE_SOURCE -> "目前只有一个站点的原文线索。"
            else -> "缺少可比原文、独立来源或时效证据，暂不采信具体结论。"
        }
        return EvidenceReview(status, summary, when (status) {
            CONFLICT -> conflicts
            CORROBORATED -> agreeing
            else -> emptyList()
        })
    }
}
