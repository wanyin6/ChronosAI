package com.chronos.ai.data.local.security

import com.chronos.ai.data.local.datastore.AppConfig
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private fun httpsSite(value: String?): HttpUrl? = value?.toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.username.isEmpty() && it.password.isEmpty()
}

internal fun schoolOrigin(value: String?): String? = httpsSite(value)?.newBuilder()
    ?.encodedPath("/")?.query(null)?.fragment(null)?.build()?.toString()

internal fun sameHttpsOrigin(value: String?, reference: String?): Boolean {
    val origin = schoolOrigin(value) ?: return false
    return origin == schoolOrigin(reference)
}

internal fun isSchoolUrl(
    value: String?,
    allowedBaseUrl: String? = AppConfig.DEFAULT_COURSE_SCHEDULE_URL
): Boolean = sameHttpsOrigin(value, allowedBaseUrl)

/** Only the standard Zhengfang path is known. Keep the actual school's host and port. */
internal fun schoolScheduleLinkFor(page: String?): String? {
    val site = httpsSite(page) ?: return null
    if (site.pathSegments.firstOrNull() != "jwglxt") return null
    return site.resolve("/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N253508&layout=default")?.toString()
}

internal fun validSchoolSchedule(portal: String?, savedSchedule: String?): String {
    val base = portal?.ifBlank { null } ?: AppConfig.DEFAULT_COURSE_SCHEDULE_URL
    return savedSchedule?.takeIf { sameHttpsOrigin(it, base) }
        ?: schoolScheduleLinkFor(base).orEmpty()
}

/** Old installs have no explicit binding. Only accept a consistent saved portal/schedule pair. */
internal fun schoolSessionMatches(portal: String?, savedSchedule: String?, savedOrigin: String?): Boolean {
    val base = portal?.ifBlank { null } ?: AppConfig.DEFAULT_COURSE_SCHEDULE_URL
    val schedule = savedSchedule?.ifBlank { null } ?: AppConfig.DEFAULT_COURSE_SCHEDULE_URL
    return if (savedOrigin == null) sameHttpsOrigin(schedule, base) else sameHttpsOrigin(savedOrigin, base)
}
