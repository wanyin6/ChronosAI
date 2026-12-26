package com.chronos.ai.system.worker

import android.util.Base64
import com.chronos.ai.ai.AiOrchestrator
import com.chronos.ai.data.local.dao.ChatMessageDao
import com.chronos.ai.data.local.datastore.AppPreferences
import com.chronos.ai.data.local.entity.ChatMessageEntity
import com.chronos.ai.data.local.entity.CourseEntity
import com.chronos.ai.data.local.security.SchoolCredentialStore
import com.chronos.ai.data.local.security.isSchoolUrl
import com.chronos.ai.data.local.security.sameHttpsOrigin
import com.chronos.ai.data.remote.OpenAiClientFactory
import com.chronos.ai.data.repository.ScheduleRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import okio.Buffer
import java.math.BigInteger
import java.security.KeyFactory
import java.security.spec.RSAPublicKeySpec
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher

/**
 * 教务课表自动同步引擎：
 * 1. 优先适配正方新教务 (jwglxt) 原生课表 JSON 接口，0 误差、免消耗 AI Token；
 * 2. 若非正方 JSON 或接口结构不同，自动回退到 HTML 清洗 + AI 智能解析。
 */
class CourseSyncEngine(
    private val appPreferences: AppPreferences,
    private val scheduleRepository: ScheduleRepository,
    private val aiOrchestrator: AiOrchestrator,
    private val chatMessageDao: ChatMessageDao,
    private val schoolCredentialStore: SchoolCredentialStore? = null
) {
    private val timeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")
    private val json = OpenAiClientFactory.json
    private val client: OkHttpClient by lazy { buildSchoolOkHttpClient(followRedirects = true) }
    private val noRedirectClient: OkHttpClient by lazy { buildSchoolOkHttpClient(followRedirects = false) }
    @Volatile private var allowedSchoolBaseUrl: String = com.chronos.ai.data.local.datastore.AppConfig.DEFAULT_COURSE_SCHEDULE_URL

    companion object {
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        private const val MAX_RESPONSE_BYTES = 4_000_000L
    }

    /**
     * 验证学号密码登录正方新教务，成功后仅在本地 Keystore 加密保存凭据，并立即同步一次课表。
     */
    suspend fun verifySaveCredentialsAndSync(
        studentId: String,
        password: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val cleanId = studentId.trim()
        if (cleanId.isBlank() || password.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("学号和密码不能为空"))
        }
        val loginRes = loginWithCredentials(cleanId, password)
        if (loginRes.isFailure) {
            return@withContext Result.failure(
                loginRes.exceptionOrNull() ?: IllegalStateException("教务登录失败")
            )
        }
        val saved = schoolCredentialStore?.saveCredentials(cleanId, password) ?: false
        if (!saved) {
            return@withContext Result.failure(IllegalStateException("登录成功，但系统安全存储不可用，账号未保存"))
        }
        val syncRes = syncCoursesNow(isAuto = false)
        syncRes.fold(
            onSuccess = { Result.success("已本地加密保存并同步成功：$it") },
            onFailure = { Result.success("登录验证成功，账号已仅存本地加密保存（课表同步提示：${it.message}）") }
        )
    }

    /**
     * 使用学号与密码静默登录正方新教务 (jwglxt)，刷新并保存最新会话 Cookie。
     * 账号密码仅直连学校教务域名，不经任何第三方中转。
     */
    suspend fun loginWithCredentials(
        studentId: String,
        password: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val config = appPreferences.getConfig()
        allowedSchoolBaseUrl = config.courseScheduleUrl
        val origin = resolveOriginOrNull(config.courseScheduleUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("教务网址必须使用 HTTPS"))
        val loginUrl = "$origin/jwglxt/xtgl/login_slogin.html"
        val pubKeyUrl = "$origin/jwglxt/xtgl/login_getPublicKey.html"

        // 1. GET 登录页，获取初始 Session Cookie 与 csrftoken
        var sessionCookie = ""
        val loginHtml: String
        try {
            val initReq = Request.Builder()
                .url(loginUrl)
                .header("User-Agent", MOBILE_UA)
                .get()
                .build()
            client.newCall(initReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException("访问教务登录页失败 (HTTP ${resp.code})"))
                }
                sessionCookie = mergeCookies(sessionCookie, resp.headers("Set-Cookie"))
                loginHtml = resp.body?.readTextWithSizeLimit().orEmpty()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withContext Result.failure(IllegalStateException("连接学校教务系统失败：${e.message}", e))
        }

        val csrfToken = Regex("name=\"csrftoken\"[^>]*value=\"([^\"]+)\"")
            .find(loginHtml)?.groupValues?.getOrNull(1)
            ?: Regex("id=\"csrftoken\"[^>]*value=\"([^\"]+)\"")
                .find(loginHtml)?.groupValues?.getOrNull(1)
            ?: return@withContext Result.failure(IllegalStateException("未在登录页获取到 csrftoken，教务页面结构可能已变更"))

        val needCaptcha = Regex("id=\"dlsfbxyzm\"[^>]*value\\s*=\\s*\"?1\"?").containsMatchIn(loginHtml)
        if (needCaptcha) {
            return@withContext Result.failure(IllegalStateException("教务系统当前要求输入图形验证码，请暂时通过「教务导入」手动登录"))
        }

        // 2. GET RSA 公钥 (modulus & exponent)
        val pubKeyJson: String
        try {
            val keyReq = Request.Builder()
                .url(pubKeyUrl)
                .header("User-Agent", MOBILE_UA)
                .header("Cookie", sessionCookie)
                .header("Referer", loginUrl)
                .get()
                .build()
            client.newCall(keyReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException("获取教务加密公钥失败 (HTTP ${resp.code})"))
                }
                sessionCookie = mergeCookies(sessionCookie, resp.headers("Set-Cookie"))
                pubKeyJson = resp.body?.readTextWithSizeLimit().orEmpty()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withContext Result.failure(IllegalStateException("获取教务公钥异常：${e.message}", e))
        }

        val encryptedPwd = try {
            val keyObj = json.parseToJsonElement(pubKeyJson).jsonObject
            val modulus = keyObj.str("modulus") ?: error("缺少 modulus")
            val exponent = keyObj.str("exponent") ?: error("缺少 exponent")
            encryptZfPassword(password, modulus, exponent)
        } catch (e: CancellationException) {
            throw e
        } catch (err: Exception) {
            return@withContext Result.failure(IllegalStateException("教务密码加密失败：${err.message}", err))
        }

        // 3. POST 登录表单（禁止自动重定向，直接检查 302 跳转并收齐 Set-Cookie）
        val formBody = FormBody.Builder()
            .add("csrftoken", csrfToken)
            .add("language", "zh_CN")
            .add("yhm", studentId.trim())
            .add("mm", encryptedPwd)
            .build()

        val postReq = Request.Builder()
            .url(loginUrl)
            .header("User-Agent", MOBILE_UA)
            .header("Cookie", sessionCookie)
            .header("Referer", loginUrl)
            .header("Origin", origin)
            .post(formBody)
            .build()

        var redirectLocation: String? = null
        var postStatusCode = 0
        var postBody = ""
        try {
            noRedirectClient.newCall(postReq).execute().use { resp ->
                postStatusCode = resp.code
                sessionCookie = mergeCookies(sessionCookie, resp.headers("Set-Cookie"))
                redirectLocation = resp.header("Location")
                postBody = resp.body?.readTextWithSizeLimit().orEmpty()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withContext Result.failure(IllegalStateException("提交教务登录请求失败：${e.message}", e))
        }

        val redirectedToApp = postStatusCode in 300..399 &&
            !redirectLocation.isNullOrBlank() &&
            !redirectLocation!!.contains("login_slogin", ignoreCase = true)

        if (!redirectedToApp) {
            val serverTip = Regex("id=\"tips\"[^>]*>([\\s\\S]*?)</p>", RegexOption.IGNORE_CASE)
                .find(postBody)?.groupValues?.getOrNull(1)
                ?.let { stripHtml(it) }
                ?.takeIf { it.isNotBlank() }
                ?: "学号或密码错误，或教务系统要求验证码"
            return@withContext Result.failure(IllegalStateException("教务登录失败：$serverTip"))
        }

        // 4. 跟进一次重定向页面以收集服务端可能下发的后续 Cookie
        val followUrl = if (redirectLocation!!.startsWith("http", ignoreCase = true)) {
            redirectLocation!!
        } else {
            "$origin${if (redirectLocation!!.startsWith("/")) "" else "/"}$redirectLocation"
        }
        try {
            require(sameHttpsOrigin(followUrl, config.courseScheduleUrl))
            val followReq = Request.Builder()
                .url(followUrl)
                .header("User-Agent", MOBILE_UA)
                .header("Cookie", sessionCookie)
                .get()
                .build()
            noRedirectClient.newCall(followReq).execute().use { resp ->
                sessionCookie = mergeCookies(sessionCookie, resp.headers("Set-Cookie"))
            }

        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The redirect target is optional; keep the cookies already obtained.
        }

        appPreferences.saveSchoolSession(cookie = sessionCookie)
        Result.success(sessionCookie)
    }

    suspend fun syncCoursesNow(isAuto: Boolean = false): Result<String> = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val config = appPreferences.getConfig()
        allowedSchoolBaseUrl = config.courseScheduleUrl
        if (isAuto && !config.autoSyncCoursesEnabled) {
            return@withContext Result.success("自动同步已关闭")
        }
        val safeOrigin = resolveOriginOrNull(config.courseScheduleUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("教务网址必须使用 HTTPS，请重新填写学校入口"))

        var latestCookie = config.schoolCookie
        val savedCreds = withContext(Dispatchers.IO) {
            schoolCredentialStore?.loadCredentials()
        }

        if (latestCookie.isBlank()) {
            if (savedCreds != null) {
                latestCookie = loginWithCredentials(savedCreds.studentId, savedCreds.password).getOrElse { err ->
                    val msg = "自动登录续期失败：${err.message}"
                    appPreferences.setLastCourseSyncInfo("${nowLabel()} $msg")
                    return@withContext Result.failure(IllegalStateException(msg, err))
                }
            } else {
                val msg = "请先配置「账号自动续期」或进入「教务导入」登录一次"
                return@withContext Result.failure(IllegalStateException(msg))
            }
        }

        val targetUrl = config.courseScheduleUrl
        if (!targetUrl.startsWith("$safeOrigin/", ignoreCase = true)) {
            return@withContext Result.failure(IllegalArgumentException("教务网址主机与登录入口不一致"))
        }
        var pageFetch = fetchSchedulePage(targetUrl, latestCookie).getOrElse { err ->
            val msg = "教务网络请求失败：${err.message}"
            appPreferences.setLastCourseSyncInfo("${nowLabel()} 失败：$msg")
            return@withContext Result.failure(err)
        }
        latestCookie = pageFetch.updatedCookie

        // 若 Cookie 已失效，优先尝试用本地加密保存的账号自动静默续期并重试一次
        if (pageFetch.looksLikeLogin) {
            if (savedCreds != null) {
                val reloginRes = loginWithCredentials(savedCreds.studentId, savedCreds.password)
                if (reloginRes.isSuccess) {
                    latestCookie = reloginRes.getOrThrow()
                    pageFetch = fetchSchedulePage(targetUrl, latestCookie).getOrElse { err ->
                        val msg = "自动续期后拉取课表失败：${err.message}"
                        appPreferences.setLastCourseSyncInfo("${nowLabel()} 失败：$msg")
                        return@withContext Result.failure(err)
                    }
                    latestCookie = pageFetch.updatedCookie
                } else {
                    val errDetail = reloginRes.exceptionOrNull()?.message ?: "自动续期失败"
                    appPreferences.setLastCourseSyncInfo("${nowLabel()} $errDetail")
                    if (isAuto) {
                        chatMessageDao.insert(
                            ChatMessageEntity(
                                role = "assistant",
                                content = "教务课表自动同步提示：$errDetail。"
                            )
                        )
                    }
                    return@withContext Result.failure(IllegalStateException(errDetail))
                }
            }
        }

        if (pageFetch.looksLikeLogin) {
            val expiredMsg = "Cookie 已过期，建议在「周课表 → 账号自动续期」配置本地加密账号，或重新进入「教务导入」"
            appPreferences.setLastCourseSyncInfo("${nowLabel()} Cookie 已过期")
            if (isAuto) {
                chatMessageDao.insert(
                    ChatMessageEntity(
                        role = "assistant",
                        content = "教务课表自动同步提示：$expiredMsg。"
                    )
                )
            }
            return@withContext Result.failure(IllegalStateException(expiredMsg))
        }

        val htmlBody = pageFetch.htmlBody
        val cleanText = pageFetch.cleanText

        // 1. 优先尝试正方新教务原生课表 JSON 接口
        if (targetUrl.contains("jwglxt/kbcx/xskbcx", ignoreCase = true)) {
            val zfCourses = tryFetchZfSoftCourses(targetUrl, htmlBody, latestCookie)
            if (!zfCourses.isNullOrEmpty()) {
                if (isAuto && !appPreferences.getConfig().autoSyncCoursesEnabled) return@withContext Result.success("已停止自动同步")
                scheduleRepository.replaceAllCourses(zfCourses)
                val successMsg = "${nowLabel()} 同步成功（${zfCourses.size} 门课·正方原生）"
                appPreferences.setLastCourseSyncInfo(successMsg)
                return@withContext Result.success(successMsg)
            }
        }

        // 2. 回退到 HTML 文本 + AI 解析
        val aiCourses = aiOrchestrator.parseCoursesFromRawText(cleanText).getOrElse { err ->
            val msg = "AI 解析课表失败：${err.message}"
            appPreferences.setLastCourseSyncInfo("${nowLabel()} $msg")
            return@withContext Result.failure(err)
        }

        if (aiCourses.isEmpty()) {
            val msg = "未从教务页面提取到课程，已保留原有课表"
            appPreferences.setLastCourseSyncInfo("${nowLabel()} $msg")
            return@withContext Result.failure(IllegalStateException(msg))
        }

        if (isAuto && !appPreferences.getConfig().autoSyncCoursesEnabled) return@withContext Result.success("已停止自动同步")
        scheduleRepository.replaceAllCourses(aiCourses)
        val successMsg = "${nowLabel()} 同步成功（${aiCourses.size} 门课）"
        appPreferences.setLastCourseSyncInfo(successMsg)
        Result.success(successMsg)
    }

    private data class SchedulePageFetch(
        val htmlBody: String,
        val cleanText: String,
        val updatedCookie: String,
        val looksLikeLogin: Boolean
    )

    private suspend fun fetchSchedulePage(
        targetUrl: String,
        cookie: String
    ): Result<SchedulePageFetch> {
        currentCoroutineContext().ensureActive()
        val request = Request.Builder()
            .url(targetUrl)
            .header("Cookie", cookie)
            .header("User-Agent", MOBILE_UA)
            .get()
            .build()

        val response = try {
            client.newCall(request).execute()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }

        var latestCookie = cookie
        val htmlBody: String
        val finalUrl: String

        try {
            response.use { resp ->
                finalUrl = resp.request.url.toString()
                val setCookies = resp.headers("Set-Cookie")
                if (setCookies.isNotEmpty()) {
                    latestCookie = mergeCookies(latestCookie, setCookies)
                    appPreferences.saveSchoolSession(cookie = latestCookie)
                }
                if (!resp.isSuccessful) {
                    return Result.failure(IllegalStateException("教务服务器返回 HTTP ${resp.code}"))
                }
                htmlBody = resp.body?.readTextWithSizeLimit().orEmpty()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(IllegalStateException("教务页面读取失败：${e.message ?: "网络异常"}", e))
        }

        val cleanText = stripHtml(htmlBody)
        val looksLikeLogin = finalUrl.contains("login", ignoreCase = true) ||
            (cleanText.contains("用户登录") && !cleanText.contains("星期一") && !cleanText.contains("课表")) ||
            cleanText.length < 30

        return Result.success(
            SchedulePageFetch(
                htmlBody = htmlBody,
                cleanText = cleanText,
                updatedCookie = latestCookie,
                looksLikeLogin = looksLikeLogin
            )
        )
    }

    private fun resolveOriginOrNull(url: String): String? {
        val httpUrl = url.toHttpUrlOrNull() ?: return null
        if (!httpUrl.isHttps || !httpUrl.username.isEmpty() || !httpUrl.password.isEmpty()) return null
        val defaultPort = httpUrl.port == 443
        return if (defaultPort) {
            "${httpUrl.scheme}://${httpUrl.host}"
        } else {
            "${httpUrl.scheme}://${httpUrl.host}:${httpUrl.port}"
        }
    }

    /**
     * Reads a school response with a hard byte cap. [ResponseBody.string] would
     * buffer an unbounded response before the app has a chance to reject it.
     */
    private fun ResponseBody.readTextWithSizeLimit(): String {
        val declared = contentLength()
        if (declared > MAX_RESPONSE_BYTES) throw java.io.IOException("教务服务器返回内容过大")
        val bounded = Buffer()
        val source = source()
        var remaining = MAX_RESPONSE_BYTES + 1L
        while (remaining > 0) {
            val read = source.read(bounded, minOf(8_192L, remaining))
            if (read == -1L) break
            remaining -= read
        }
        if (bounded.size > MAX_RESPONSE_BYTES) throw java.io.IOException("教务服务器返回内容过大")
        return bounded.readUtf8()
    }

    private fun encryptZfPassword(password: String, modulusB64: String, exponentB64: String): String {
        val modBytes = Base64.decode(modulusB64, Base64.DEFAULT)
        val expBytes = Base64.decode(exponentB64, Base64.DEFAULT)
        val pubSpec = RSAPublicKeySpec(BigInteger(1, modBytes), BigInteger(1, expBytes))
        val pubKey = KeyFactory.getInstance("RSA").generatePublic(pubSpec)
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, pubKey)
        val encrypted = cipher.doFinal(password.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(encrypted, Base64.NO_WRAP)
    }

    /**
     * 供 WebView 导入页直接调用的正方新教务极速原生提取（< 0.5 秒，无需 AI）
     */
    suspend fun fetchZfSoftCoursesDirectly(
        currentUrl: String,
        cookie: String,
        overrideXnm: String? = null,
        overrideXqm: String? = null
    ): Result<List<CourseEntity>> = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        allowedSchoolBaseUrl = currentUrl
        if (cookie.isBlank()) {
            return@withContext Result.failure(IllegalStateException("未检测到登录 Cookie，请先完成教务登录"))
        }
        val httpUrl = currentUrl.toHttpUrlOrNull()
            ?: return@withContext Result.failure(IllegalArgumentException("无效的教务网址"))
        if (!httpUrl.isHttps) {
            return@withContext Result.failure(IllegalArgumentException("教务网址必须使用 HTTPS"))
        }
        val origin = "${httpUrl.scheme}://${httpUrl.host}:${httpUrl.port}"
        val refererUrl = "$origin/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N253508&layout=default"

        val (xnm, xqm) = if (!overrideXnm.isNullOrBlank() && !overrideXqm.isNullOrBlank()) {
            overrideXnm to overrideXqm
        } else {
            val indexHtml = try {
                client.newCall(
                    Request.Builder()
                        .url(refererUrl)
                        .header("Cookie", cookie)
                        .get()
                        .build()
                ).execute().use { it.body?.readTextWithSizeLimit().orEmpty() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ""
            }
            extractOrGuessSemester(indexHtml)
        }

        val apiUrl = "$origin/jwglxt/kbcx/xskbcx_cxXsgrkb.html?gnmkdm=N253508"
        val formBody = FormBody.Builder()
            .add("xnm", xnm)
            .add("xqm", xqm)
            .add("kzlx", "ck")
            .add("xsdm", "")
            .build()

        val req = Request.Builder()
            .url(apiUrl)
            .header("Cookie", cookie)
            .header("Referer", refererUrl)
            .header("X-Requested-With", "XMLHttpRequest")
            .post(formBody)
            .build()

        val respBody = try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException("教务接口返回 HTTP ${resp.code}"))
                }
                resp.body?.readTextWithSizeLimit().orEmpty()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (err: Exception) {
            return@withContext Result.failure(IllegalStateException("请求正方课表接口失败：${err.message}", err))
        }

        if (respBody.contains("用户登录") || respBody.trimStart().startsWith("<")) {
            return@withContext Result.failure(IllegalStateException("登录状态已失效，请重新登录教务系统"))
        }

        val courses = parseZfSoftKbList(respBody)
            ?: return@withContext Result.failure(IllegalStateException("正方接口未返回 kbList 课表数据"))
        if (courses.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("当前学期（$xnm）课表为空"))
        }
        Result.success(courses)
    }

    /**
     * 请求正方新教务个人课表 JSON 接口：/jwglxt/kbcx/xskbcx_cxXsgrkb.html?gnmkdm=N253508
     */
    private fun tryFetchZfSoftCourses(
        refererUrl: String,
        indexHtml: String,
        cookie: String
    ): List<CourseEntity>? {
        val httpUrl = refererUrl.toHttpUrlOrNull() ?: return null
        val apiUrl = "${httpUrl.scheme}://${httpUrl.host}:${httpUrl.port}/jwglxt/kbcx/xskbcx_cxXsgrkb.html?gnmkdm=N253508"

        val (xnm, xqm) = extractOrGuessSemester(indexHtml)
        val formBody = FormBody.Builder()
            .add("xnm", xnm)
            .add("xqm", xqm)
            .add("kzlx", "ck")
            .add("xsdm", "")
            .build()

        val req = Request.Builder()
            .url(apiUrl)
            .header("Cookie", cookie)
            .header("Referer", refererUrl)
            .header("X-Requested-With", "XMLHttpRequest")
            .post(formBody)
            .build()

        val respBody = runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.readTextWithSizeLimit()
            }
        }.getOrNull() ?: return null

        return parseZfSoftKbList(respBody)
    }

    private fun parseZfSoftKbList(jsonStr: String): List<CourseEntity>? {
        val root = runCatching { json.parseToJsonElement(jsonStr).jsonObject }.getOrNull() ?: return null
        val kbList: JsonArray = root["kbList"]?.let {
            runCatching { it.jsonArray }.getOrNull()
        } ?: return null

        val result = mutableListOf<CourseEntity>()
        for (item in kbList) {
            val obj = runCatching { item.jsonObject }.getOrNull() ?: continue
            val name = obj.str("kcmc")?.takeIf { it.isNotBlank() } ?: continue
            val dow = obj.str("xqj")?.toIntOrNull()?.coerceIn(1, 7) ?: continue
            val jcs = obj.str("jcs")?.takeIf { it.isNotBlank() } ?: obj.str("jcor").orEmpty()
            val (startTime, endTime) = mapSectionsToTime(jcs)
            val cdmc = obj.str("cdmc").orEmpty()
            val teacher = obj.str("xm").orEmpty()
            val location = listOf(cdmc, teacher).filter { it.isNotBlank() }.joinToString(" · ")
            val zcd = obj.str("zcd").orEmpty() // 如 "1-5周,7-16周(双)"
            val weekSegments = zcd.split(",").map { it.trim() }.filter { it.isNotBlank() }
                .ifEmpty { listOf("1-20周") }

            for (seg in weekSegments) {
                val (startWeek, endWeek, weekType) = parseWeeks(seg)
                result.add(
                    CourseEntity(
                        courseName = name,
                        dayOfWeek = dow,
                        startTime = startTime,
                        endTime = endTime,
                        location = location,
                        startWeek = startWeek,
                        endWeek = endWeek,
                        weekType = weekType
                    )
                )
            }
        }
        return result.distinctBy {
            listOf(it.courseName, it.dayOfWeek, it.startTime, it.endTime, it.startWeek, it.endWeek, it.weekType)
        }
    }

    private fun extractOrGuessSemester(html: String): Pair<String, String> {
        val xnmMatch = Regex("name=\"xnm\"[^>]*>.*?<option[^>]*selected[^>]*value=\"(\\d{4})\"", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.getOrNull(1)
        val xqmMatch = Regex("name=\"xqm\"[^>]*>.*?<option[^>]*selected[^>]*value=\"(\\d+)\"", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.getOrNull(1)
        if (!xnmMatch.isNullOrBlank() && !xqmMatch.isNullOrBlank()) {
            return xnmMatch to xqmMatch
        }
        val now = LocalDate.now()
        return when (now.monthValue) {
            in 9..12 -> now.year.toString() to "3"
            1 -> (now.year - 1).toString() to "3"
            else -> (now.year - 1).toString() to "12"
        }
    }

    private fun mapSectionsToTime(jcs: String): Pair<String, String> {
        val nums = Regex("\\d+").findAll(jcs).mapNotNull { it.value.toIntOrNull() }.toList()
        val startSec = nums.firstOrNull() ?: 1
        val endSec = nums.lastOrNull() ?: (startSec + 1)
        val startMap = mapOf(
            1 to "08:10", 2 to "09:00", 3 to "10:05", 4 to "10:55",
            5 to "14:30", 6 to "15:20", 7 to "16:20", 8 to "17:10",
            9 to "19:30", 10 to "20:20", 11 to "21:10"
        )
        val endMap = mapOf(
            1 to "08:50", 2 to "09:40", 3 to "10:50", 4 to "11:40",
            5 to "15:15", 6 to "16:05", 7 to "17:05", 8 to "17:55",
            9 to "20:15", 10 to "21:05", 11 to "21:55"
        )
        return (startMap[startSec] ?: "08:10") to (endMap[endSec] ?: "09:40")
    }

    private fun parseWeeks(zcd: String): Triple<Int, Int, Int> {
        val nums = Regex("\\d+").findAll(zcd).mapNotNull { it.value.toIntOrNull() }.toList()
        val start = nums.firstOrNull() ?: 1
        val end = nums.lastOrNull() ?: 20
        val weekType = when {
            zcd.contains("单") -> 1
            zcd.contains("双") -> 2
            else -> 0
        }
        return Triple(start, end.coerceAtLeast(start), weekType)
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()

    private fun nowLabel(): String = LocalDateTime.now().format(timeFormatter)

    private fun stripHtml(html: String): String {
        return html
            .replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<style[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace(Regex("[ \\t\\x0B\\f\\r]+"), " ")
            .replace(Regex("\\n\\s*\\n+"), "\n")
            .trim()
    }

    private fun mergeCookies(existing: String, setCookieHeaders: List<String>): String {
        val map = linkedMapOf<String, String>()
        existing.split(";").forEach { part ->
            val kv = part.trim().split("=", limit = 2)
            if (kv.size == 2 && kv[0].isNotBlank()) {
                map[kv[0].trim()] = kv[1].trim()
            }
        }
        setCookieHeaders.forEach { header ->
            val firstPart = header.substringBefore(";").trim()
            val kv = firstPart.split("=", limit = 2)
            if (kv.size == 2 && kv[0].isNotBlank()) {
                map[kv[0].trim()] = kv[1].trim()
            }
        }
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun buildSchoolOkHttpClient(followRedirects: Boolean = true): OkHttpClient {
        return OkHttpClient.Builder()
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                if (!sameHttpsOrigin(request.url.toString(), allowedSchoolBaseUrl)) {
                    throw java.io.IOException("已阻止向非教务站点发送登录信息")
                }
                chain.proceed(request)
            }
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(followRedirects)
            .followSslRedirects(false)
            .build()
    }
}
