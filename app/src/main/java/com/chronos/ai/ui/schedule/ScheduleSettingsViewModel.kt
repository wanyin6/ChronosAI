package com.chronos.ai.ui.schedule

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.chronos.ai.ai.AiOrchestrator
import com.chronos.ai.ai.local.LocalLlmEngine
import com.chronos.ai.ai.local.LocalModelManager
import com.chronos.ai.ai.local.ModelDownloadState
import com.chronos.ai.data.local.backup.LocalBackupManager
import com.chronos.ai.data.local.datastore.AppConfig
import com.chronos.ai.data.local.datastore.AppPreferences
import com.chronos.ai.data.local.entity.CourseEntity
import com.chronos.ai.data.local.security.SchoolCredentialStore
import com.chronos.ai.data.repository.ScheduleRepository
import com.chronos.ai.system.alarm.AlarmScheduler
import com.chronos.ai.system.alarm.SystemAlarmScheduler
import com.chronos.ai.system.root.RootManager
import com.chronos.ai.system.worker.CourseSyncEngine
import com.chronos.ai.system.worker.DailyBriefingWorker
import com.chronos.ai.system.worker.DailyCourseSyncWorker
import com.chronos.ai.system.worker.RolloverEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

data class ScheduleSettingsUiState(
    val courses: List<CourseEntity> = emptyList(),
    val config: AppConfig = AppConfig(),
    val isTestingConnection: Boolean = false,
    val testResultMessage: String? = null,
    val toastMessage: String? = null,
    val hasRootAccess: Boolean? = null,
    val isSyncingCourses: Boolean = false,
    val availableModels: List<String> = emptyList(),
    val isFetchingModels: Boolean = false,
    val downloadState: ModelDownloadState = ModelDownloadState(),
    val downloadedModelIds: Set<String> = emptySet(),
    val savedStudentId: String = "",
    val savedStudentIdMasked: String? = null,
    val isSavingSchoolAccount: Boolean = false,
    val schoolAccountError: String? = null
)

class ScheduleSettingsViewModel(
    private val scheduleRepository: ScheduleRepository,
    private val appPreferences: AppPreferences,
    private val aiOrchestrator: AiOrchestrator,
    private val rootManager: RootManager,
    private val alarmScheduler: AlarmScheduler,
    private val rolloverEngine: RolloverEngine,
    private val courseSyncEngine: CourseSyncEngine,
    private val schoolCredentialStore: SchoolCredentialStore,
    private val localBackupManager: LocalBackupManager,
    private val localModelManager: LocalModelManager,
    private val localLlmEngine: LocalLlmEngine,
    private val appContext: Context
) : ViewModel() {

    private val isTestingFlow = MutableStateFlow(false)
    private val testResultFlow = MutableStateFlow<String?>(null)
    private val toastFlow = MutableStateFlow<String?>(null)
    private val rootAccessFlow = MutableStateFlow<Boolean?>(null)
    private val isSyncingCoursesFlow = MutableStateFlow(false)
    private val availableModelsFlow = MutableStateFlow<List<String>>(emptyList())
    private val isFetchingModelsFlow = MutableStateFlow(false)
    private val isSavingSchoolAccountFlow = MutableStateFlow(false)
    private val schoolAccountErrorFlow = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch {
            rootAccessFlow.value = rootManager.checkRootAccess()
        }
        schoolCredentialStore.refreshMaskedStudentIdAsync(viewModelScope)
    }

    private val baseState = combine(
        scheduleRepository.observeAllCourses(), appPreferences.configFlow, isTestingFlow,
        testResultFlow, toastFlow
    ) { courses, config, testing, result, toast ->
        ScheduleSettingsUiState(courses, config, testing, result, toast)
    }

    private val connectionState = combine(
        baseState, rootAccessFlow, isSyncingCoursesFlow, availableModelsFlow, isFetchingModelsFlow
    ) { state, root, syncing, models, fetching ->
        state.copy(hasRootAccess = root, isSyncingCourses = syncing, availableModels = models,
            isFetchingModels = fetching)
    }

    private val account = schoolCredentialStore.maskedStudentIdFlow.map { masked ->
        // The collector is already on IO, so pre-filling the student id for
        // editing never touches Keystore from a Compose frame.
        masked to withContext(Dispatchers.IO) {
            schoolCredentialStore.getSavedStudentId().orEmpty()
        }
    }.flowOn(kotlinx.coroutines.Dispatchers.IO)

    private val modelRevision = MutableStateFlow(0)
    private val downloaded = combine(
        localModelManager.downloadState.map { it.downloadingModelId }.distinctUntilChanged(), modelRevision
    ) { _, _ ->
            LocalModelManager.AVAILABLE_MODELS.filter { localModelManager.isModelDownloaded(it.id) }
                .map { it.id }.toSet()
        }.flowOn(kotlinx.coroutines.Dispatchers.IO)

    private val modelState = combine(connectionState, localModelManager.downloadState, downloaded) { state, dl, ids ->
        state.copy(downloadState = dl, downloadedModelIds = ids)
    }

    val uiState: StateFlow<ScheduleSettingsUiState> = combine(
        modelState, account, isSavingSchoolAccountFlow, schoolAccountErrorFlow
    ) { state, user, saving, error ->
        state.copy(savedStudentId = user.second, savedStudentIdMasked = user.first,
            isSavingSchoolAccount = saving, schoolAccountError = error)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ScheduleSettingsUiState()
    )

    fun addCourse(
        name: String,
        dayOfWeek: Int,
        startTime: String,
        endTime: String,
        location: String,
        startWeek: Int,
        endWeek: Int
    ) {
        if (name.isBlank()) return
        viewModelScope.launch {
            scheduleRepository.addCourse(
                CourseEntity(
                    courseName = name.trim(),
                    dayOfWeek = dayOfWeek.coerceIn(1, 7),
                    startTime = startTime.trim(),
                    endTime = endTime.trim(),
                    location = location.trim(),
                    startWeek = startWeek.coerceAtLeast(1),
                    endWeek = endWeek.coerceAtLeast(startWeek)
                )
            )
            toastFlow.value = "已添加课程：$name"
        }
    }

    fun deleteCourse(courseId: Long) {
        viewModelScope.launch {
            scheduleRepository.deleteCourse(courseId)
        }
    }

    fun saveByokSettings(
        baseUrl: String,
        apiKey: String,
        modelName: String,
        customSystemPrompt: String
    ) {
        viewModelScope.launch {
            runCatching {
                appPreferences.updateByokSettings(baseUrl, apiKey, modelName, customSystemPrompt)
            }.onSuccess {
                toastFlow.value = "模型配置已保存（API Key 已加密）"
            }.onFailure { err ->
                toastFlow.value = "未保存：${err.message ?: "配置无效"}"
            }
        }
    }

    fun saveSemesterStartDate(dateIso: String) {
        viewModelScope.launch {
            appPreferences.updateSemesterStartDate(dateIso)
            toastFlow.value = "开学第一周日期已更新"
        }
    }

    fun saveAlarmQuietRules(noAlarmBeforeFirstClassEnd: Boolean, weekendEarliest: String) {
        viewModelScope.launch {
            appPreferences.updateAlarmQuietRules(noAlarmBeforeFirstClassEnd, weekendEarliest)
            DailyBriefingWorker.scheduleNextBriefing(appContext)
            toastFlow.value = "防打扰闹钟规则已保存"
        }
    }

    fun setDailyBriefingEnabled(enabled: Boolean) {
        viewModelScope.launch {
            appPreferences.setDailyBriefingEnabled(enabled)
            if (enabled) {
                DailyBriefingWorker.scheduleNextBriefing(appContext)
                toastFlow.value = "已开启今日日程简报（将在防打扰时间后推送）"
            } else {
                DailyBriefingWorker.cancelScheduledBriefing(appContext)
                toastFlow.value = "已关闭今日日程简报通知"
            }
        }
    }

    fun sendDailyBriefingPreview() {
        viewModelScope.launch {
            toastFlow.value = DailyBriefingWorker.sendBriefingNow(appContext)
        }
    }

    fun testConnection(baseUrl: String, apiKey: String, modelName: String) {
        if (isTestingFlow.value) return
        viewModelScope.launch {
            isTestingFlow.value = true
            testResultFlow.value = "正在测试连通性..."
            try {
                val result = aiOrchestrator.testConnection(baseUrl, apiKey, modelName)
                testResultFlow.value = result.fold(
                    onSuccess = { reply -> "连接成功：$reply" },
                    onFailure = { err -> "连接失败：${err.message}" }
                )
            } finally {
                isTestingFlow.value = false
            }
        }
    }

    fun setRootKeepAliveEnabled(enabled: Boolean) {
        viewModelScope.launch {
            appPreferences.setRootKeepAliveEnabled(enabled)
            if (enabled) {
                val hasRoot = rootManager.checkRootAccess()
                rootAccessFlow.value = hasRoot
                val msg = rootManager.applyKeepAliveOptimizations(appContext.packageName)
                    .getOrElse { "Root 执行异常：${it.message}" }
                toastFlow.value = msg
            } else {
                toastFlow.value = "已关闭 Root 保活"
            }
        }
    }

    fun triggerTestStrongAlarm() {
        val scheduled = (alarmScheduler as? SystemAlarmScheduler)?.scheduleTestStrongAlarm(5L) ?: false
        toastFlow.value = if (scheduled) {
            "已预约 5 秒后的全屏强闹钟，请锁屏或切到后台体验"
        } else {
            "闹钟预约失败，请检查系统精确闹钟权限"
        }
    }

    fun runRolloverNow() {
        viewModelScope.launch {
            toastFlow.value = "正在执行未完成任务智能流转..."
            val summary = rolloverEngine.runDailyRolloverIfNeeded(force = true)
            toastFlow.value = summary
        }
    }

    fun setAutoSyncCoursesEnabled(enabled: Boolean) {
        viewModelScope.launch {
            appPreferences.setAutoSyncCoursesEnabled(enabled)
            if (enabled) DailyCourseSyncWorker.scheduleDailySync(appContext)
            else DailyCourseSyncWorker.cancelDailySync(appContext)
            toastFlow.value = if (enabled) "已开启每日自动同步课表（每天 07:00）" else "已关闭每日自动同步课表"
        }
    }

    fun syncCoursesNow() {
        if (isSyncingCoursesFlow.value) return
        viewModelScope.launch {
            isSyncingCoursesFlow.value = true
            try {
                val result = courseSyncEngine.syncCoursesNow(isAuto = false)
                toastFlow.value = result.fold(
                    onSuccess = { it },
                    onFailure = { it.message ?: "同步失败" }
                )
            } finally {
                isSyncingCoursesFlow.value = false
            }
        }
    }

    fun saveSchoolAccountAndSync(studentId: String, password: String, onSuccess: () -> Unit) {
        if (isSavingSchoolAccountFlow.value) return
        viewModelScope.launch {
            isSavingSchoolAccountFlow.value = true
            schoolAccountErrorFlow.value = null
            try {
                val res = courseSyncEngine.verifySaveCredentialsAndSync(studentId, password)
                res.fold(
                    onSuccess = { msg ->
                        schoolCredentialStore.refreshMaskedStudentIdAsync(viewModelScope)
                        toastFlow.value = msg
                        onSuccess()
                    },
                    onFailure = { err ->
                        schoolAccountErrorFlow.value = err.message ?: "验证失败，请检查学号密码"
                    }
                )
            } finally {
                isSavingSchoolAccountFlow.value = false
            }
        }
    }

    fun clearSchoolAccount() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            schoolCredentialStore.clearCredentials()
        }
        schoolAccountErrorFlow.value = null
        toastFlow.value = "已彻底清除本机加密保存的教务账号与密码"
    }

    fun clearSchoolAccountError() {
        schoolAccountErrorFlow.value = null
    }

    fun exportBackupToUri(uri: Uri) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val jsonText = localBackupManager.exportBackupJson()
                appContext.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
                    it.write(jsonText)
                } ?: error("无法写入目标文件")
            }.fold(
                onSuccess = { toastFlow.value = "本地数据已成功导出为 JSON 备份" },
                onFailure = { toastFlow.value = "导出失败：${it.message}" }
            )
        }
    }

    fun importBackupFromUri(uri: Uri) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            var readError: String? = null
            val raw = runCatching {
                appContext.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                    val buffer = CharArray(8_192)
                    val out = StringBuilder()
                    var total = 0
                    while (true) {
                        val count = reader.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > 45_000_000) error("备份文件超过 45 MB 安全上限")
                        out.append(buffer, 0, count)
                    }
                    out.toString()
                }
            }.onFailure { readError = it.message }.getOrNull()
            if (raw.isNullOrBlank()) {
                toastFlow.value = readError?.let { "读取备份文件失败：$it" }
                    ?: "读取备份文件失败或内容为空"
                return@launch
            }
            localBackupManager.importBackupJson(raw).fold(
                onSuccess = { msg -> toastFlow.value = msg },
                onFailure = { err -> toastFlow.value = "恢复失败：${err.message}" }
            )
        }
    }

    fun fetchModels(baseUrl: String, apiKey: String) {
        if (isFetchingModelsFlow.value) return
        viewModelScope.launch {
            isFetchingModelsFlow.value = true
            aiOrchestrator.fetchAvailableModels(baseUrl, apiKey).fold(
                onSuccess = { models ->
                    availableModelsFlow.value = models
                    toastFlow.value = "已获取 ${models.size} 个可用模型"
                },
                onFailure = { err ->
                    toastFlow.value = err.message ?: "获取模型列表失败"
                }
            )
            isFetchingModelsFlow.value = false
        }
    }

    fun setUseLocalModel(useLocal: Boolean) {
        viewModelScope.launch {
            appPreferences.setUseLocalModel(useLocal)
            if (!useLocal) {
                localLlmEngine.release()
            }
            toastFlow.value = if (useLocal) "已切换为「本地离线 AI」模式" else "已切换为「云端 API (BYOK)」模式"
        }
    }

    fun setWhaleWidgetEnabled(enabled: Boolean) {
        viewModelScope.launch {
            appPreferences.setWhaleWidgetEnabled(enabled)
            toastFlow.value = if (enabled) "已开启云端猫猫观察挂件" else "已关闭云端猫猫观察挂件"
        }
    }

    fun selectLocalModel(modelId: String) {
        viewModelScope.launch {
            appPreferences.setSelectedLocalModelId(modelId)
        }
    }

    fun downloadLocalModel(modelId: String) {
        localModelManager.startDownload(modelId)
    }

    fun cancelLocalModelDownload() {
        localModelManager.cancelDownload()
    }

    fun deleteLocalModel(modelId: String) {
        viewModelScope.launch {
            localLlmEngine.release()
            if (localModelManager.deleteModel(modelId)) {
                modelRevision.value++
                toastFlow.value = "已删除本地模型文件"
            } else toastFlow.value = "删除失败，请确认下载已停止"
        }
    }

    fun clearAvailableModels() {
        availableModelsFlow.value = emptyList()
    }

    fun clearMessage() {
        toastFlow.value = null
    }

    class Factory(
        private val scheduleRepository: ScheduleRepository,
        private val appPreferences: AppPreferences,
        private val aiOrchestrator: AiOrchestrator,
        private val rootManager: RootManager,
        private val alarmScheduler: AlarmScheduler,
        private val rolloverEngine: RolloverEngine,
        private val courseSyncEngine: CourseSyncEngine,
        private val schoolCredentialStore: SchoolCredentialStore,
        private val localBackupManager: LocalBackupManager,
        private val localModelManager: LocalModelManager,
        private val localLlmEngine: LocalLlmEngine,
        private val appContext: Context
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ScheduleSettingsViewModel(
                scheduleRepository,
                appPreferences,
                aiOrchestrator,
                rootManager,
                alarmScheduler,
                rolloverEngine,
                courseSyncEngine,
                schoolCredentialStore,
                localBackupManager,
                localModelManager,
                localLlmEngine,
                appContext
            ) as T
        }
    }
}
