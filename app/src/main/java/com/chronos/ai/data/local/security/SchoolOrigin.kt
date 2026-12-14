package com.chronos.ai.data.local.security

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.chronos.ai.data.local.datastore.AppConfig

private val school = requireNotNull(AppConfig.DEFAULT_COURSE_SCHEDULE_URL.toHttpUrlOrNull())

internal fun isSchoolUrl(value: String?): Boolean {
    val url = value?.toHttpUrlOrNull() ?: return false
    return url.isHttps && url.host == school.host && url.port == school.port &&
        url.username.isEmpty() && url.password.isEmpty()
}
