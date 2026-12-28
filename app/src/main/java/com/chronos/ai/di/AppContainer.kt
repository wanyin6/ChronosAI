package com.chronos.ai.di

import android.content.Context
import com.chronos.ai.ai.AiOrchestrator
import com.chronos.ai.ai.AttachmentProcessor
import com.chronos.ai.ai.ChatAttachment
import com.chronos.ai.ai.CloudUsageTracker
import com.chronos.ai.ai.CourseImportParser
import com.chronos.ai.ai.PrivacyRedactor
import com.chronos.ai.ai.ToolExecutor
import com.chronos.ai.ai.WebSearchClient
import com.chronos.ai.ai.local.LocalLlmEngine
import com.chronos.ai.ai.local.LocalModelManager
import com.chronos.ai.ai.local.LocalScheduleAgent
import com.chronos.ai.data.local.ChronosDatabase
import com.chronos.ai.data.local.backup.LocalBackupManager
import com.chronos.ai.data.local.datastore.AppPreferences
import com.chronos.ai.data.local.security.LocalSecretStore
import com.chronos.ai.data.remote.OpenAiApiService
import com.chronos.ai.data.remote.OpenAiClientFactory
import com.chronos.ai.data.repository.ScheduleRepository
import com.chronos.ai.system.alarm.AlarmScheduler
import com.chronos.ai.system.alarm.SystemAlarmScheduler
import com.chronos.ai.system.root.RootManager
import com.chronos.ai.system.widget.ChronosScheduleWidgetProvider
import com.chronos.ai.system.worker.CourseSyncEngine
import com.chronos.ai.system.worker.RolloverEngine
import com.chronos.ai.school.LearningMaterialWorkspace
import com.chronos.ai.school.LearningModelGateway
import com.chronos.ai.school.LearningResearchService
import com.chronos.ai.school.LearningSchoolEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SharedIncomingPayload(
    val id: Long = System.currentTimeMillis(),
    val text: String? = null,
    val attachment: ChatAttachment? = null
)

/**
 * 轻量级应用依赖注入容器（零反射、编译快）
 * 统一管理数据库、配置存储、网络客户端、仓库与 AI 编排器。
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    private val _incomingShare = MutableStateFlow<SharedIncomingPayload?>(null)
    val incomingShare: StateFlow<SharedIncomingPayload?> = _incomingShare.asStateFlow()

    fun postIncomingShare(payload: SharedIncomingPayload) {
        _incomingShare.value = payload
    }

    fun consumeIncomingShare(id: Long) {
        if (_incomingShare.value?.id == id) {
            _incomingShare.value = null
        }
    }

    val database: ChronosDatabase by lazy {
        ChronosDatabase.create(appContext)
    }

    val appPreferences: AppPreferences by lazy {
        AppPreferences(appContext)
    }

    val localSecretStore: LocalSecretStore by lazy {
        LocalSecretStore(appContext)
    }

    val localBackupManager: LocalBackupManager by lazy {
        LocalBackupManager(
            database = database,
            courseDao = database.courseDao(),
            taskDao = database.taskDao(),
            chatMessageDao = database.chatMessageDao(),
            scheduleRepository = scheduleRepository,
            alarmScheduler = alarmScheduler,
            learningWorkspace = learningMaterialWorkspace
        )
    }

    val openAiApiService: OpenAiApiService by lazy {
        OpenAiClientFactory.createService()
    }

    val balanceApiService: OpenAiApiService by lazy {
        OpenAiClientFactory.createService(OpenAiClientFactory.createBalanceOkHttpClient())
    }

    val alarmScheduler: AlarmScheduler by lazy {
        SystemAlarmScheduler(appContext, database.taskDao())
    }

    val rootManager: RootManager by lazy {
        RootManager()
    }

    val courseImportParser: CourseImportParser by lazy {
        CourseImportParser()
    }

    val scheduleRepository: ScheduleRepository by lazy {
        ScheduleRepository(
            courseDao = database.courseDao(),
            taskDao = database.taskDao(),
            appPreferences = appPreferences,
            alarmScheduler = alarmScheduler,
            onDataChanged = { ChronosScheduleWidgetProvider.requestUpdate(appContext) }
        )
    }

    val webSearchClient: WebSearchClient by lazy {
        WebSearchClient(privacyForSearch = {
            // Personal searches are blocked locally while masking is on. Public queries such as exam dates
            // still work; the callback only tells WebSearchClient whether protection is enabled.
            appPreferences.getConfig().takeIf { it.redactCloudPersonalData }?.let { config ->
                PrivacyRedactor(
                    customTerms = PrivacyRedactor.normalizeTermsText(config.cloudPrivacyCustomTerms),
                    enabled = true
                )
            }
        })
    }

    val toolExecutor: ToolExecutor by lazy {
        ToolExecutor(
            workspace = attachmentProcessor.workspace,
            scheduleRepository = scheduleRepository,
            webSearchClient = webSearchClient
        )
    }

    val localModelManager: LocalModelManager by lazy {
        LocalModelManager(appContext)
    }

    val localLlmEngine: LocalLlmEngine by lazy {
        LocalLlmEngine()
    }

    val localScheduleAgent: LocalScheduleAgent by lazy {
        LocalScheduleAgent(
            localModelManager = localModelManager,
            localLlmEngine = localLlmEngine,
            scheduleRepository = scheduleRepository,
            chatMessageDao = database.chatMessageDao(),
            toolExecutor = toolExecutor,
            appPreferences = appPreferences,
            webSearchClient = webSearchClient
        )
    }

    val attachmentProcessor: AttachmentProcessor by lazy {
        AttachmentProcessor(appContext)
    }

    val learningMaterialWorkspace: LearningMaterialWorkspace by lazy {
        LearningMaterialWorkspace(appContext, attachmentProcessor)
    }

    val learningModelGateway: LearningModelGateway by lazy {
        LearningModelGateway(appPreferences, aiOrchestrator, localModelManager, localLlmEngine)
    }

    val learningResearchService: LearningResearchService by lazy {
        LearningResearchService(webSearchClient, learningMaterialWorkspace)
    }

    val learningSchoolEngine: LearningSchoolEngine by lazy {
        LearningSchoolEngine(
            dao = database.learningDao(),
            schedule = scheduleRepository,
            gateway = learningModelGateway,
            research = learningResearchService,
            workspace = learningMaterialWorkspace,
            preferences = appPreferences
        )
    }

    val cloudUsageTracker: CloudUsageTracker by lazy {
        CloudUsageTracker(
            context = appContext,
            apiService = balanceApiService,
            appPreferences = appPreferences
        )
    }

    val aiOrchestrator: AiOrchestrator by lazy {
        AiOrchestrator(
            apiService = openAiApiService,
            appPreferences = appPreferences,
            chatMessageDao = database.chatMessageDao(),
            scheduleRepository = scheduleRepository,
            toolExecutor = toolExecutor,
            localScheduleAgent = localScheduleAgent,
            attachmentProcessor = attachmentProcessor,
            cloudUsageTracker = cloudUsageTracker
        )
    }

    val rolloverEngine: RolloverEngine by lazy {
        RolloverEngine(
            scheduleRepository = scheduleRepository,
            chatMessageDao = database.chatMessageDao(),
            appPreferences = appPreferences,
            aiOrchestrator = aiOrchestrator
        )
    }

    val courseSyncEngine: CourseSyncEngine by lazy {
        CourseSyncEngine(
            appPreferences = appPreferences,
            scheduleRepository = scheduleRepository,
            aiOrchestrator = aiOrchestrator,
            chatMessageDao = database.chatMessageDao()
        )
    }
}
