package com.chronos.ai.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.chronos.ai.data.local.datastore.AppConfig
import com.chronos.ai.di.AppContainer
import com.chronos.ai.ui.chat.ChatScreen
import com.chronos.ai.ui.chat.ChatViewModel
import com.chronos.ai.ui.components.WhaleBalanceWidget
import com.chronos.ai.ui.schedule.CourseImportScreen
import com.chronos.ai.ui.schedule.ScheduleSettingsScreen
import com.chronos.ai.ui.schedule.ScheduleSettingsViewModel
import com.chronos.ai.ui.today.TodayScreen
import com.chronos.ai.ui.today.TodayViewModel
import com.chronos.ai.ui.school.LearningSchoolScreen
import com.chronos.ai.ui.school.LearningSchoolViewModel
import kotlinx.coroutines.launch

private const val ROUTE_COURSE_IMPORT = "course_import"

sealed class ChronosTab(
    val route: String,
    val label: String,
    val icon: ImageVector
) {
    data object School : ChronosTab("school", "学校", Icons.Default.School)
    data object Chat : ChronosTab("chat", "对话", Icons.AutoMirrored.Filled.Chat)
    data object Today : ChronosTab("today", "今日", Icons.Default.Today)
    data object ScheduleSettings : ChronosTab("schedule_settings", "课表", Icons.Default.DateRange)
    data object Settings : ChronosTab("settings", "设置", Icons.Default.Settings)
}

@Composable
fun ChronosMainScreen(container: AppContainer, requestNotifications: () -> Unit) {
    val ctx = LocalContext.current
    val intro = remember { ctx.getSharedPreferences("welcome", 0) }
    var welcome by rememberSaveable { mutableStateOf(!intro.getBoolean("seen", false)) }
    val navController = rememberNavController()
    val tabs = listOf(ChronosTab.School, ChronosTab.Today, ChronosTab.Chat, ChronosTab.ScheduleSettings, ChronosTab.Settings)
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val showBottomBar = currentRoute != ROUTE_COURSE_IMPORT
    val appConfig by container.appPreferences.configFlow.collectAsStateWithLifecycle(initialValue = AppConfig())
    val cloudUsage by container.cloudUsageTracker.state.collectAsStateWithLifecycle()
    val incomingShare by container.incomingShare.collectAsStateWithLifecycle()
    val allChatMessages by container.aiOrchestrator.observeChatMessages().collectAsStateWithLifecycle(initialValue = emptyList())
    val streamingText by container.aiOrchestrator.streamingContent.collectAsStateWithLifecycle()
    val contextUsage = container.aiOrchestrator.estimateContextUsage(
        allMessages = allChatMessages,
        modelName = appConfig.modelName,
        lastPromptTokens = cloudUsage.lastContextInputTokens,
        lastCompletionTokens = cloudUsage.lastContextOutputTokens,
        lastTurnTimestamp = cloudUsage.lastTurnTimestamp
    )
    var plan by rememberSaveable { mutableStateOf<String?>(null) }
    plan?.let { com.chronos.ai.ui.today.GoalDialog(container, it) { plan = null } }
    val scope = rememberCoroutineScope()

    LaunchedEffect(appConfig.apiBaseUrl, appConfig.apiKey, appConfig.useLocalModel) {
        if (!appConfig.useLocalModel && appConfig.apiKey.isNotBlank()) {
            container.cloudUsageTracker.refreshBalance()
        }
    }

    val navigateToTab: (ChronosTab) -> Unit = { tab ->
        navController.navigate(tab.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    LaunchedEffect(incomingShare, currentRoute == null) {
        if (incomingShare != null && currentRoute != null && currentRoute != ChronosTab.Chat.route) {
            welcome = false
            navigateToTab(ChronosTab.Chat)
        }
    }

    if (welcome && incomingShare == null && currentRoute != null) {
        WelcomeScreen(container, requestNotifications) { target ->
            if (target != null) navigateToTab(target)
            intro.edit().putBoolean("seen", true).apply()
            welcome = false
        }
    }
    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            bottomBar = {
                if (showBottomBar) {
                    NavigationBar {
                        tabs.forEach { tab ->
                            NavigationBarItem(
                                selected = currentRoute == tab.route,
                                onClick = { navigateToTab(tab) },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            NavHost(
                navController = navController,
                startDestination = ChronosTab.School.route,
                modifier = Modifier.padding(innerPadding)
            ) {
                composable(ChronosTab.School.route) {
                    val vm: LearningSchoolViewModel = viewModel(
                        factory = LearningSchoolViewModel.Factory(container.learningSchoolEngine)
                    )
                    LearningSchoolScreen(viewModel = vm, onSetup = { navigateToTab(ChronosTab.Settings) })
                }
                composable(ChronosTab.Chat.route) {
                    val vm: ChatViewModel = viewModel(
                        factory = ChatViewModel.Factory(
                            aiOrchestrator = container.aiOrchestrator,
                            scheduleRepository = container.scheduleRepository,
                            appPreferences = container.appPreferences,
                            attachmentProcessor = container.attachmentProcessor,
                            cloudUsageTracker = container.cloudUsageTracker
                        )
                    )
                    ChatScreen(
                        onPlan = { plan = it },
                        onSetup = { navigateToTab(ChronosTab.Settings) },
                        viewModel = vm,
                        incomingShare = incomingShare,
                        onConsumeIncomingShare = { container.consumeIncomingShare(it) },
                        onNavigateToToday = { navigateToTab(ChronosTab.Today) },
                        onOpenCourseImport = { navController.navigate(ROUTE_COURSE_IMPORT) }
                    )
                }
                composable(ChronosTab.Today.route) {
                    val vm: TodayViewModel = viewModel(
                        factory = TodayViewModel.Factory(
                            scheduleRepository = container.scheduleRepository
                        )
                    )
                    TodayScreen(viewModel = vm, container = container, onPlan = { plan = "" })
                }
                listOf(ChronosTab.ScheduleSettings, ChronosTab.Settings).forEach { destination ->
                composable(destination.route) {
                    val ctx = LocalContext.current.applicationContext
                    val vm: ScheduleSettingsViewModel = viewModel(
                        factory = ScheduleSettingsViewModel.Factory(
                            scheduleRepository = container.scheduleRepository,
                            appPreferences = container.appPreferences,
                            aiOrchestrator = container.aiOrchestrator,
                            rootManager = container.rootManager,
                            alarmScheduler = container.alarmScheduler,
                            rolloverEngine = container.rolloverEngine,
                            courseSyncEngine = container.courseSyncEngine,
                            localBackupManager = container.localBackupManager,
                            localModelManager = container.localModelManager,
                            localLlmEngine = container.localLlmEngine,
                            appContext = ctx
                        )
                    )
                    ScheduleSettingsScreen(
                        settingsOnly = destination == ChronosTab.Settings,
                        showWelcome = { welcome = true },
                        requestNotifications = requestNotifications,
                        viewModel = vm,
                        onOpenCourseImport = { navController.navigate(ROUTE_COURSE_IMPORT) }
                    )
                }
                }
                composable(ROUTE_COURSE_IMPORT) {
                    val config by container.appPreferences.configFlow.collectAsStateWithLifecycle(initialValue = AppConfig())
                    CourseImportScreen(
                        aiOrchestrator = container.aiOrchestrator,
                        courseImportParser = container.courseImportParser,
                        courseSyncEngine = container.courseSyncEngine,
                        scheduleRepository = container.scheduleRepository,
                        appPreferences = container.appPreferences,
                        initialPortalUrl = config.schoolPortalUrl,
                        initialCookie = config.schoolCookie,
                        onBack = { navController.popBackStack() }
                    )
                }
            }
        }

        if (!appConfig.useLocalModel && appConfig.apiKey.isNotBlank() && appConfig.whaleWidgetEnabled && showBottomBar) {
            WhaleBalanceWidget(
                usageState = cloudUsage,
                onRefreshBalance = {
                    scope.launch { container.cloudUsageTracker.refreshBalance() }
                },
                contextUsage = contextUsage,
                isAiGenerating = streamingText.isNotBlank(),
                onHandoffSession = {
                    scope.launch { container.aiOrchestrator.performSessionHandoff(isAuto = false) }
                }
            )
        }
    }
}
