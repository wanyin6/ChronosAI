package com.chronos.ai.data.local.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import com.chronos.ai.data.local.security.LocalSecretStore
import com.chronos.ai.data.local.security.sameHttpsOrigin
import com.chronos.ai.data.local.security.schoolOrigin
import com.chronos.ai.data.local.security.schoolSessionMatches
import com.chronos.ai.data.local.security.validSchoolSchedule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import com.chronos.ai.data.remote.requireSecureCloudUrl

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "chronos_settings")

/**
 * BYOK 模型与全局系统配置快照
 */
data class AppConfig(
    val apiBaseUrl: String = DEFAULT_BASE_URL,
    val apiKey: String = "",
    val modelName: String = DEFAULT_MODEL,
    val customSystemPrompt: String = "",
    val semesterStartDate: String = defaultSemesterMonday(),
    val rootKeepAliveEnabled: Boolean = false,
    val lastRolloverDate: String = "",
    val schoolPortalUrl: String = "",
    val schoolCookie: String = "",
    val courseScheduleUrl: String = "",
    val autoSyncCoursesEnabled: Boolean = true,
    val lastCourseSyncInfo: String = "",
    val useLocalModel: Boolean = true,
    /** Mask personal data locally before any cloud/search request; defaults on even for upgraded installs. */
    val redactCloudPersonalData: Boolean = true,
    val cloudPrivacyCustomTerms: String = "",
    val selectedLocalModelId: String = com.chronos.ai.ai.local.FAST_MODEL,
    val webSearchEnabled: Boolean = false,
    val relayCompatibility: Boolean = false,
    val noAlarmBeforeFirstClassEnd: Boolean = true,
    val weekendEarliestAlarmTime: String = "11:00",
    val whaleWidgetEnabled: Boolean = true,
    val dailyBriefingEnabled: Boolean = true,
    val lastDailyBriefingDate: String = ""
) {
    companion object {
        const val DEFAULT_BASE_URL = "https://api.openai.com/v1/"
        const val DEFAULT_MODEL = "gpt-4o-mini"
        const val DEFAULT_COURSE_SCHEDULE_URL =
            "https://zfjw.fjlzy.com/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N253508&layout=default"

        /**
         * 默认开学第一周的周一（若用户尚未配置，则取当前所在周的周一）
         */
        fun defaultSemesterMonday(): String {
            return LocalDate.now()
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                .toString()
        }
    }
}

/**
 * 基于 Jetpack DataStore 的本地配置存储
 */
class AppPreferences(private val context: Context) {
    private val secretStore by lazy { LocalSecretStore(context) }

    private fun readSecret(
        prefs: Preferences,
        encryptedKey: Preferences.Key<String>,
        legacyKey: Preferences.Key<String>
    ): String {
        val encrypted = prefs[encryptedKey]
        if (!encrypted.isNullOrBlank()) {
            secretStore.decryptSecret(encrypted)?.let { return it }
        }
        return prefs[legacyKey].orEmpty()
    }

    /**
     * One-way, non-destructive migration of old plaintext settings. Call from an IO coroutine.
     * It never overwrites a credential saved by a newer version and retains the legacy value
     * when Android Keystore is temporarily unavailable.
     */
    suspend fun migrateLegacySecrets() {
        val snapshot = context.dataStore.data.first()
        val rawKey = snapshot[Keys.API_KEY]?.trim().orEmpty()
        val rawCookie = snapshot[Keys.SCHOOL_COOKIE]?.trim().orEmpty()
        if (rawKey.isBlank() && rawCookie.isBlank()) return
        val (encryptedKey, encryptedCookie) = withContext(Dispatchers.IO) {
            rawKey.takeIf { it.isNotBlank() }?.let(secretStore::encryptSecret) to
                rawCookie.takeIf { it.isNotBlank() }?.let(secretStore::encryptSecret)
        }
        if ((rawKey.isNotBlank() && encryptedKey == null) ||
            (rawCookie.isNotBlank() && encryptedCookie == null)) return
        context.dataStore.edit { prefs ->
            if (encryptedKey != null && prefs[Keys.API_KEY_ENC].isNullOrBlank() &&
                prefs[Keys.API_KEY]?.trim() == rawKey) {
                prefs[Keys.API_KEY_ENC] = encryptedKey
                prefs.remove(Keys.API_KEY)
            }
            if (encryptedCookie != null && prefs[Keys.SCHOOL_COOKIE_ENC].isNullOrBlank() &&
                prefs[Keys.SCHOOL_COOKIE]?.trim() == rawCookie) {
                prefs[Keys.SCHOOL_COOKIE_ENC] = encryptedCookie
                prefs.remove(Keys.SCHOOL_COOKIE)
            }
        }
    }

    private object Keys {
        val API_BASE_URL = stringPreferencesKey("api_base_url")
        val API_KEY = stringPreferencesKey("api_key")
        val API_KEY_ENC = stringPreferencesKey("api_key_enc")
        val MODEL_NAME = stringPreferencesKey("model_name")
        val CUSTOM_SYSTEM_PROMPT = stringPreferencesKey("custom_system_prompt")
        val SEMESTER_START_DATE = stringPreferencesKey("semester_start_date")
        val ROOT_KEEP_ALIVE_ENABLED = booleanPreferencesKey("root_keep_alive_enabled")
        val LAST_ROLLOVER_DATE = stringPreferencesKey("last_rollover_date")
        val SCHOOL_PORTAL_URL = stringPreferencesKey("school_portal_url")
        val SCHOOL_SESSION_ORIGIN = stringPreferencesKey("school_session_origin")
        val SCHOOL_COOKIE = stringPreferencesKey("school_cookie")
        val SCHOOL_COOKIE_ENC = stringPreferencesKey("school_cookie_enc")
        val COURSE_SCHEDULE_URL = stringPreferencesKey("course_schedule_url")
        val AUTO_SYNC_COURSES_ENABLED = booleanPreferencesKey("auto_sync_courses_enabled")
        val LAST_COURSE_SYNC_INFO = stringPreferencesKey("last_course_sync_info")
        val USE_LOCAL_MODEL = booleanPreferencesKey("use_local_model")
        val REDACT_CLOUD_PERSONAL_DATA = booleanPreferencesKey("redact_cloud_personal_data")
        val CLOUD_PRIVACY_CUSTOM_TERMS = stringPreferencesKey("cloud_privacy_custom_terms")
        val SELECTED_LOCAL_MODEL_ID = stringPreferencesKey("selected_local_model_id")
        val RELAY_COMPATIBILITY = booleanPreferencesKey("relay_compatibility")
        val WEB_SEARCH_ENABLED = booleanPreferencesKey("web_search_enabled")
        val NO_ALARM_BEFORE_FIRST_CLASS_END = booleanPreferencesKey("no_alarm_before_first_class_end")
        val WEEKEND_EARLIEST_ALARM_TIME = stringPreferencesKey("weekend_earliest_alarm_time")
        val WHALE_WIDGET_ENABLED = booleanPreferencesKey("whale_widget_enabled")
        val DAILY_BRIEFING_ENABLED = booleanPreferencesKey("daily_briefing_enabled")
        val LAST_DAILY_BRIEFING_DATE = stringPreferencesKey("last_daily_briefing_date")
    }

    val configFlow: Flow<AppConfig> = context.dataStore.data.map { prefs ->
        val apiKeyValue = readSecret(prefs, Keys.API_KEY_ENC, Keys.API_KEY)
        val portal = prefs[Keys.SCHOOL_PORTAL_URL]
        val schedule = prefs[Keys.COURSE_SCHEDULE_URL]
        val cookieValue = if (schoolSessionMatches(portal, schedule, prefs[Keys.SCHOOL_SESSION_ORIGIN])) {
            readSecret(prefs, Keys.SCHOOL_COOKIE_ENC, Keys.SCHOOL_COOKIE)
        } else ""
        AppConfig(
            apiBaseUrl = prefs[Keys.API_BASE_URL]?.takeIf { it.isNotBlank() } ?: AppConfig.DEFAULT_BASE_URL,
            apiKey = apiKeyValue,
            modelName = prefs[Keys.MODEL_NAME]?.takeIf { it.isNotBlank() } ?: AppConfig.DEFAULT_MODEL,
            customSystemPrompt = prefs[Keys.CUSTOM_SYSTEM_PROMPT] ?: "",
            semesterStartDate = prefs[Keys.SEMESTER_START_DATE]?.takeIf { it.isNotBlank() }
                ?: AppConfig.defaultSemesterMonday(),
            rootKeepAliveEnabled = prefs[Keys.ROOT_KEEP_ALIVE_ENABLED] ?: false,
            lastRolloverDate = prefs[Keys.LAST_ROLLOVER_DATE] ?: "",
            schoolPortalUrl = prefs[Keys.SCHOOL_PORTAL_URL] ?: "",
            schoolCookie = cookieValue,
            courseScheduleUrl = validSchoolSchedule(portal, schedule),
            autoSyncCoursesEnabled = prefs[Keys.AUTO_SYNC_COURSES_ENABLED] ?: true,
            lastCourseSyncInfo = prefs[Keys.LAST_COURSE_SYNC_INFO] ?: "",
            useLocalModel = prefs[Keys.USE_LOCAL_MODEL] ?: apiKeyValue.isBlank(),
            redactCloudPersonalData = prefs[Keys.REDACT_CLOUD_PERSONAL_DATA] ?: true,
            cloudPrivacyCustomTerms = prefs[Keys.CLOUD_PRIVACY_CUSTOM_TERMS] ?: "",
            selectedLocalModelId = prefs[Keys.SELECTED_LOCAL_MODEL_ID]?.takeIf { it.isNotBlank() }
                ?: com.chronos.ai.ai.local.FAST_MODEL,
            relayCompatibility = prefs[Keys.RELAY_COMPATIBILITY] ?: false,
            webSearchEnabled = prefs[Keys.WEB_SEARCH_ENABLED] ?: false,
            noAlarmBeforeFirstClassEnd = prefs[Keys.NO_ALARM_BEFORE_FIRST_CLASS_END] ?: true,
            weekendEarliestAlarmTime = prefs[Keys.WEEKEND_EARLIEST_ALARM_TIME]?.takeIf { it.isNotBlank() }
                ?: "11:00",
            whaleWidgetEnabled = prefs[Keys.WHALE_WIDGET_ENABLED] ?: true,
            dailyBriefingEnabled = prefs[Keys.DAILY_BRIEFING_ENABLED] ?: true,
            lastDailyBriefingDate = prefs[Keys.LAST_DAILY_BRIEFING_DATE] ?: ""
        )
    }.flowOn(Dispatchers.IO)

    suspend fun getConfig(): AppConfig = configFlow.first()

    suspend fun updateByokSettings(
        baseUrl: String,
        apiKey: String,
        modelName: String,
        customSystemPrompt: String
    ) {
        val cleanUrl = requireSecureCloudUrl(baseUrl)
        val cleanKey = apiKey.trim()
        val encrypted = if (cleanKey.isBlank()) null else {
            withContext(Dispatchers.IO) { secretStore.encryptSecret(cleanKey) }
                ?: throw IllegalStateException("系统安全存储暂时不可用，API Key 未保存")
        }
        context.dataStore.edit { prefs ->
            prefs[Keys.API_BASE_URL] = cleanUrl
            if (encrypted == null) {
                prefs.remove(Keys.API_KEY_ENC)
                prefs.remove(Keys.API_KEY)
            } else {
                prefs[Keys.API_KEY_ENC] = encrypted
                prefs.remove(Keys.API_KEY)
            }
            prefs[Keys.MODEL_NAME] = modelName.trim()
            prefs[Keys.CUSTOM_SYSTEM_PROMPT] = customSystemPrompt.trim()
        }
    }

    suspend fun updateSemesterStartDate(dateIso: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.SEMESTER_START_DATE] = dateIso.trim()
        }
    }

    suspend fun setRootKeepAliveEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.ROOT_KEEP_ALIVE_ENABLED] = enabled
        }
    }

    suspend fun setLastRolloverDate(dateIso: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.LAST_ROLLOVER_DATE] = dateIso
        }
    }

    suspend fun setSchoolPortalUrl(url: String) {
        val origin = requireNotNull(schoolOrigin(url)) { "请填写有效的 HTTPS 教务入口" }
        context.dataStore.edit { prefs ->
            val previous = prefs[Keys.SCHOOL_PORTAL_URL].orEmpty().ifBlank { AppConfig.DEFAULT_COURSE_SCHEDULE_URL }
            if (!sameHttpsOrigin(origin, previous) ||
                !schoolSessionMatches(previous, prefs[Keys.COURSE_SCHEDULE_URL], prefs[Keys.SCHOOL_SESSION_ORIGIN])) {
                prefs.remove(Keys.SCHOOL_COOKIE_ENC)
                prefs.remove(Keys.SCHOOL_COOKIE)
                prefs.remove(Keys.SCHOOL_SESSION_ORIGIN)
                prefs.remove(Keys.COURSE_SCHEDULE_URL)
                prefs.remove(Keys.LAST_COURSE_SYNC_INFO)
            }
            prefs[Keys.SCHOOL_PORTAL_URL] = url.trim()
        }
    }

    suspend fun saveSchoolSession(originUrl: String, cookie: String, scheduleUrl: String? = null) {
        val origin = requireNotNull(schoolOrigin(originUrl)) { "教务入口无效" }
        require(scheduleUrl == null || sameHttpsOrigin(scheduleUrl, origin)) { "课表不属于当前学校" }
        val cleanCookie = cookie.trim()
        require(cleanCookie.none { it.isISOControl() }) { "登录会话格式异常，请重新登录" }
        val encrypted = if (cleanCookie.isBlank()) null else {
            withContext(Dispatchers.IO) { secretStore.encryptSecret(cleanCookie) }
                ?: throw IllegalStateException("系统安全存储暂时不可用，教务 Cookie 未保存")
        }
        context.dataStore.edit { prefs ->
            val portal = prefs[Keys.SCHOOL_PORTAL_URL].orEmpty().ifBlank { AppConfig.DEFAULT_COURSE_SCHEDULE_URL }
            check(sameHttpsOrigin(origin, portal)) { "已切换学校，旧登录会话未保存" }
            if (encrypted != null) {
                prefs[Keys.SCHOOL_SESSION_ORIGIN] = origin
                prefs[Keys.SCHOOL_COOKIE_ENC] = encrypted
                prefs.remove(Keys.SCHOOL_COOKIE)
            } else {
                prefs.remove(Keys.SCHOOL_COOKIE)
                prefs.remove(Keys.SCHOOL_COOKIE_ENC)
                prefs.remove(Keys.SCHOOL_SESSION_ORIGIN)
            }
            if (!scheduleUrl.isNullOrBlank()) {
                prefs[Keys.COURSE_SCHEDULE_URL] = scheduleUrl.trim()
            }
        }
    }

    suspend fun setAutoSyncCoursesEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.AUTO_SYNC_COURSES_ENABLED] = enabled
        }
    }

    suspend fun setLastCourseSyncInfo(info: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.LAST_COURSE_SYNC_INFO] = info
        }
    }

    suspend fun setUseLocalModel(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.USE_LOCAL_MODEL] = enabled
        }
    }

    suspend fun setCloudRedactionEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.REDACT_CLOUD_PERSONAL_DATA] = enabled }
    }

    suspend fun setCloudPrivacyCustomTerms(terms: String) {
        val clean = com.chronos.ai.ai.PrivacyRedactor.normalizeTermsText(terms).joinToString("\n")
        context.dataStore.edit { prefs -> prefs[Keys.CLOUD_PRIVACY_CUSTOM_TERMS] = clean }
    }

    suspend fun setSelectedLocalModelId(modelId: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.SELECTED_LOCAL_MODEL_ID] = modelId
        }
    }

    suspend fun setRelayCompatibility(enabled: Boolean) {
        context.dataStore.edit { it[Keys.RELAY_COMPATIBILITY] = enabled }
    }

    suspend fun setWebSearchEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.WEB_SEARCH_ENABLED] = enabled
        }
    }

    suspend fun updateAlarmQuietRules(
        noAlarmBeforeFirstClassEnd: Boolean,
        weekendEarliestAlarmTime: String
    ) {
        context.dataStore.edit { prefs ->
            prefs[Keys.NO_ALARM_BEFORE_FIRST_CLASS_END] = noAlarmBeforeFirstClassEnd
            prefs[Keys.WEEKEND_EARLIEST_ALARM_TIME] = weekendEarliestAlarmTime.trim().ifBlank { "11:00" }
        }
    }

    suspend fun setWhaleWidgetEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.WHALE_WIDGET_ENABLED] = enabled
        }
    }

    suspend fun setDailyBriefingEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.DAILY_BRIEFING_ENABLED] = enabled
        }
    }

    suspend fun setLastDailyBriefingDate(dateIso: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.LAST_DAILY_BRIEFING_DATE] = dateIso
        }
    }
}
