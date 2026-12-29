package com.chronos.ai.school

import com.chronos.ai.ai.PrivacyRedactor

/** Final local boundary for text that is about to leave the device for search. */
object LearningSearchSafety {
    fun sanitizeQuery(raw: String, customTerms: String = ""): String {
        if (raw.isBlank()) return ""
        val redactor = PrivacyRedactor(
            customTerms = PrivacyRedactor.normalizeTermsText(customTerms)
        )
        return redactor.redact(raw)
            .replace(Regex("""\{\{[^}]+}}"""), " ")
            .replace(Regex("""[\p{Cc}]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(240)
    }
}
