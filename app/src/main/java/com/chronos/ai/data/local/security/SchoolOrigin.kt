package com.chronos.ai.data.local.security

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.chronos.ai.data.local.datastore.AppConfig

/**
 * Allows only HTTPS requests to the exact configured school origin.
 * The default argument keeps legacy callers on the built-in school.
 */
internal fun isSchoolUrl(
    value: String?,
    allowedBaseUrl: String? = AppConfig.DEFAULT_COURSE_SCHEDULE_URL
): Boolean {
    val url = value?.toHttpUrlOrNull() ?: return false
    val school = allowedBaseUrl?.toHttpUrlOrNull() ?: return false
    return url.isHttps && school.isHttps &&
        url.host == school.host && url.port == school.port &&
        url.username.isEmpty() && url.password.isEmpty()
}

internal fun sameHttpsOrigin(value: String?, reference: String?): Boolean {
    val url = value?.toHttpUrlOrNull() ?: return false
    val base = reference?.toHttpUrlOrNull() ?: return false
    return url.isHttps && base.isHttps &&
        url.host == base.host && url.port == base.port &&
        url.username.isEmpty() && url.password.isEmpty() &&
        base.username.isEmpty() && base.password.isEmpty()
}
