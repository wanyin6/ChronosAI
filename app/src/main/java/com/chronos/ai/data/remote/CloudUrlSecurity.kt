package com.chronos.ai.data.remote

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Validates an API base URL before any credential-bearing request is made.
 * Plain HTTP is accepted only for the loopback interface used during local development.
 */
fun requireSecureCloudUrl(rawBaseUrl: String): String {
    val trimmed = rawBaseUrl.trim()
    val url = trimmed.toHttpUrlOrNull()
        ?: throw IllegalArgumentException("API Base URL 格式不正确，请填写完整的 HTTPS 地址。")
    if (!url.username.isEmpty() || !url.password.isEmpty()) {
        throw IllegalArgumentException("API Base URL 不能包含用户名或密码。")
    }
    val loopback = url.host.equals("localhost", ignoreCase = true) ||
        url.host == "127.0.0.1"
    if (url.scheme != "https" && !(url.scheme == "http" && loopback)) {
        throw IllegalArgumentException("为防止 API Key 明文传输，Base URL 必须使用 HTTPS（本机调试地址除外）。")
    }
    return trimmed
}
