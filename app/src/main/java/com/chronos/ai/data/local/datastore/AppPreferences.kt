package com.chronos.ai.data.local.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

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
    val selectedLocalModelId: String = com.chronos.ai.ai.local.FAST_MODEL,
    val webSearchEnabled: Boolean = false,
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

    private object Keys {
        val API_BASE_URL = stringPreferencesKey("api_base_url")
        val API_KEY = stringPreferencesKey("api_key")
        val MODEL_NAME = stringPreferencesKey("model_name")
        val CUSTOM_SYSTEM_PROMPT = stringPreferencesKey("custom_system_prompt")
        val SEMESTER_START_DATE = stringPreferencesKey("semester_start_date")
        val ROOT_KEEP_ALIVE_ENABLED = booleanPreferencesKey("root_keep_alive_enabled")
        val LAST_ROLLOVER_DATE = stringPreferencesKey("last_rollover_date")
        val SCHOOL_PORTAL_URL = stringPreferencesKey("school_portal_url")
        val SCHOOL_COOKIE = stringPreferencesKey("school_cookie")
        val COURSE_SCHEDULE_URL = stringPreferencesKey("course_schedule_url")
        val AUTO_SYNC_COURSES_ENABLED = booleanPreferencesKey("auto_sync_courses_enabled")
        val LAST_COURSE_SYNC_INFO = stringPreferencesKey("last_course_sync_info")
        val USE_LOCAL_MODEL = booleanPreferencesKey("use_local_model")
        val SELECTED_LOCAL_MODEL_ID = stringPreferencesKey("selected_local_model_id")
        val WEB_SEARCH_ENABLED = booleanPreferencesKey("web_search_enabled")
        val NO_ALARM_BEFORE_FIRST_CLASS_END = booleanPreferencesKey("no_alarm_before_first_class_end")
        val WEEKEND_EARLIEST_ALARM_TIME = stringPreferencesKey("weekend_earliest_alarm_time")
        val WHALE_WIDGET_ENABLED = booleanPreferencesKey("whale_widget_enabled")
        val DAILY_BRIEFING_ENABLED = booleanPreferencesKey("daily_briefing_enabled")
        val LAST_DAILY_BRIEFING_DATE = stringPreferencesKey("last_daily_briefing_date")
    }

    val configFlow: Flow<AppConfig> = context.dataStore.data.map { prefs ->
        AppConfig(
            apiBaseUrl = prefs[Keys.API_BASE_URL]?.takeIf { it.isNotBlank() } ?: AppConfig.DEFAULT_BASE_URL,
            apiKey = prefs[Keys.API_KEY] ?: "",
            modelName = prefs[Keys.MODEL_NAME]?.takeIf { it.isNotBlank() } ?: AppConfig.DEFAULT_MODEL,
            customSystemPrompt = prefs[Keys.CUSTOM_SYSTEM_PROMPT] ?: "",
            semesterStartDate = prefs[Keys.SEMESTER_START_DATE]?.takeIf { it.isNotBlank() }
                ?: AppConfig.defaultSemesterMonday(),
            rootKeepAliveEnabled = prefs[Keys.ROOT_KEEP_ALIVE_ENABLED] ?: false,
            lastRolloverDate = prefs[Keys.LAST_ROLLOVER_DATE] ?: "",
            schoolPortalUrl = prefs[Keys.SCHOOL_PORTAL_URL] ?: "",
            schoolCookie = prefs[Keys.SCHOOL_COOKIE] ?: "",
            courseScheduleUrl = prefs[Keys.COURSE_SCHEDULE_URL]?.takeIf { it.isNotBlank() }
                ?: AppConfig.DEFAULT_COURSE_SCHEDULE_URL,
            autoSyncCoursesEnabled = prefs[Keys.AUTO_SYNC_COURSES_ENABLED] ?: true,
            lastCourseSyncInfo = prefs[Keys.LAST_COURSE_SYNC_INFO] ?: "",
            useLocalModel = prefs[Keys.USE_LOCAL_MODEL] ?: prefs[Keys.API_KEY].isNullOrBlank(),
            selectedLocalModelId = prefs[Keys.SELECTED_LOCAL_MODEL_ID]?.takeIf { it.isNotBlank() }
                ?: com.chronos.ai.ai.local.FAST_MODEL,
            webSearchEnabled = prefs[Keys.WEB_SEARCH_ENABLED] ?: false,
            noAlarmBeforeFirstClassEnd = prefs[Keys.NO_ALARM_BEFORE_FIRST_CLASS_END] ?: true,
            weekendEarliestAlarmTime = prefs[Keys.WEEKEND_EARLIEST_ALARM_TIME]?.takeIf { it.isNotBlank() }
                ?: "11:00",
            whaleWidgetEnabled = prefs[Keys.WHALE_WIDGET_ENABLED] ?: true,
            dailyBriefingEnabled = prefs[Keys.DAILY_BRIEFING_ENABLED] ?: true,
            lastDailyBriefingDate = prefs[Keys.LAST_DAILY_BRIEFING_DATE] ?: ""
        )
    }

    suspend fun getConfig(): AppConfig = configFlow.first()

    suspend fun updateByokSettings(
        baseUrl: String,
        apiKey: String,
        modelName: String,
        customSystemPrompt: String
    ) {
        context.dataStore.edit { prefs ->
            prefs[Keys.API_BASE_URL] = baseUrl.trim()
            prefs[Keys.API_KEY] = apiKey.trim()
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
        context.dataStore.edit { prefs ->
            prefs[Keys.SCHOOL_PORTAL_URL] = url.trim()
        }
    }

    suspend fun saveSchoolSession(cookie: String, scheduleUrl: String? = null) {
        context.dataStore.edit { prefs ->
            if (cookie.isNotBlank()) {
                prefs[Keys.SCHOOL_COOKIE] = cookie.trim()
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

    suspend fun setSelectedLocalModelId(modelId: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.SELECTED_LOCAL_MODEL_ID] = modelId
        }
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
