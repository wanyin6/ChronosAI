package com.chronos.ai.ui.schedule

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chronos.ai.BuildConfig
import com.chronos.ai.ai.local.LocalModelManager
import com.chronos.ai.data.local.entity.CourseEntity
import java.time.LocalDate
import java.time.temporal.ChronoUnit

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleSettingsScreen(
    viewModel: ScheduleSettingsViewModel,
    settingsOnly: Boolean,
    showWelcome: () -> Unit,
    requestNotifications: () -> Unit,
    onOpenCourseImport: (() -> Unit)? = null
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    var showAddCourseDialog by remember { mutableStateOf(false) }
    var showSchoolAccountDialog by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        uri?.let { viewModel.exportBackupToUri(it) }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.importBackupFromUri(it) }
    }

    LaunchedEffect(uiState.toastMessage) {
        uiState.toastMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (settingsOnly) "设置" else "我的课表", fontWeight = FontWeight.Bold) },
                actions = {
                    if (settingsOnly) {
                        TextButton(onClick = requestNotifications) { Text("通知权限") }
                        TextButton(onClick = showWelcome) { Text("使用指南") }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (!settingsOnly) {
                WeeklyCoursesTab(
                    courses = uiState.courses,
                    semesterStartDate = uiState.config.semesterStartDate,
                    autoSyncEnabled = uiState.config.autoSyncCoursesEnabled,
                    hasCookie = uiState.config.schoolCookie.isNotBlank() && uiState.config.courseScheduleUrl.isNotBlank(),
                    savedStudentIdMasked = uiState.savedStudentIdMasked,
                    lastSyncInfo = uiState.config.lastCourseSyncInfo,
                    isSyncing = uiState.isSyncingCourses,
                    onToggleAutoSync = viewModel::setAutoSyncCoursesEnabled,
                    onSyncNow = viewModel::syncCoursesNow,
                    onOpenSchoolAccount = {
                        viewModel.clearSchoolAccountError()
                        showSchoolAccountDialog = true
                    },
                    onAddManual = { showAddCourseDialog = true },
                    onImportClick = {
                        if (onOpenCourseImport != null) {
                            onOpenCourseImport()
                        }
                    },
                    onDeleteCourse = { viewModel.deleteCourse(it) }
                )
            } else {
                SettingsTab(
                    uiState = uiState,
                    onSaveByok = viewModel::saveByokSettings,
                    onTestConnection = viewModel::testConnection,
                    onSaveSemesterDate = viewModel::saveSemesterStartDate,
                    onSaveAlarmQuietRules = viewModel::saveAlarmQuietRules,
                    onSetDailyBriefingEnabled = viewModel::setDailyBriefingEnabled,
                    onPreviewDailyBriefing = viewModel::sendDailyBriefingPreview,
                    onToggleRoot = viewModel::setRootKeepAliveEnabled,
                    onTestAlarm = viewModel::triggerTestStrongAlarm,
                    onRunRollover = viewModel::runRolloverNow,
                    onFetchModels = viewModel::fetchModels,
                    onClearAvailableModels = viewModel::clearAvailableModels,
                    onSetUseLocalModel = viewModel::setUseLocalModel,
                    onSetWhaleWidgetEnabled = viewModel::setWhaleWidgetEnabled,
                    onSelectLocalModel = viewModel::selectLocalModel,
                    onDownloadLocalModel = viewModel::downloadLocalModel,
                    onCancelDownload = viewModel::cancelLocalModelDownload,
                    onDeleteLocalModel = viewModel::deleteLocalModel,
                    onExportBackup = {
                        exportBackupLauncher.launch("chronos-backup-${LocalDate.now()}.json")
                    },
                    onImportBackup = {
                        importBackupLauncher.launch(arrayOf("application/json", "*/*"))
                    }
                )
            }
        }
    }

    if (showAddCourseDialog) {
        AddCourseDialog(
            onDismiss = { showAddCourseDialog = false },
            onConfirm = { name, dow, start, end, loc, sw, ew ->
                viewModel.addCourse(name, dow, start, end, loc, sw, ew)
                showAddCourseDialog = false
            }
        )
    }

    if (showSchoolAccountDialog) {
        SchoolAccountDialog(
            initialStudentId = uiState.savedStudentId,
            savedStudentIdMasked = uiState.savedStudentIdMasked,
            isSaving = uiState.isSavingSchoolAccount,
            errorMessage = uiState.schoolAccountError,
            onDismiss = {
                if (!uiState.isSavingSchoolAccount) {
                    viewModel.clearSchoolAccountError()
                    showSchoolAccountDialog = false
                }
            },
            onSaveAndVerify = { sid, pwd ->
                viewModel.saveSchoolAccountAndSync(sid, pwd) {
                    showSchoolAccountDialog = false
                }
            },
            onClearCredentials = {
                viewModel.clearSchoolAccount()
                showSchoolAccountDialog = false
            }
        )
    }
}

@Composable
private fun WeeklyCoursesTab(
    courses: List<CourseEntity>,
    semesterStartDate: String,
    autoSyncEnabled: Boolean,
    hasCookie: Boolean,
    savedStudentIdMasked: String?,
    lastSyncInfo: String,
    isSyncing: Boolean,
    onToggleAutoSync: (Boolean) -> Unit,
    onSyncNow: () -> Unit,
    onOpenSchoolAccount: () -> Unit,
    onAddManual: () -> Unit,
    onImportClick: () -> Unit,
    onDeleteCourse: (Long) -> Unit
) {
    val dayNames = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
    val today = remember { LocalDate.now() }
    val startMonday = remember(semesterStartDate) {
        runCatching { LocalDate.parse(semesterStartDate.trim()) }.getOrElse { today }
    }
    val currentWeek = remember(startMonday, today) {
        val days = ChronoUnit.DAYS.between(startMonday, today)
        if (days < 0) 1 else (days / 7).toInt() + 1
    }
    var viewingWeek by rememberSaveable(currentWeek) { mutableIntStateOf(currentWeek) }
    var isGridView by rememberSaveable { mutableStateOf(true) }
    var listOnlyThisWeek by rememberSaveable { mutableStateOf(true) }
    var selectedGridCourse by remember { mutableStateOf<CourseEntity?>(null) }

    val listFilteredCourses = remember(courses, viewingWeek, listOnlyThisWeek) {
        if (listOnlyThisWeek) courses.filter { it.isActiveInWeek(viewingWeek) } else courses
    }
    val grouped = listFilteredCourses.groupBy { it.dayOfWeek }

    Column(modifier = Modifier.fillMaxSize()) {
        // 自动同步状态条（支持本地加密账号自动续期）
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                !autoSyncEnabled -> "原校教务自动同步已关闭"
                                savedStudentIdMasked != null ->
                                    "已启用自动续期（$savedStudentIdMasked · 仅存本地）"
                                hasCookie ->
                                    "仅保存 Cookie（约 30 分钟失效）"
                                else ->
                                    "未配置教务自动同步"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (lastSyncInfo.isNotBlank()) {
                            Text(
                                text = "上次同步：$lastSyncInfo",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Switch(
                        checked = autoSyncEnabled,
                        onCheckedChange = onToggleAutoSync
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onOpenSchoolAccount,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = if (savedStudentIdMasked != null) Icons.Default.Lock else Icons.Default.Key,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (savedStudentIdMasked != null) "管理本地账号" else "账号自动续期",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    TextButton(onClick = onSyncNow, enabled = !isSyncing) {
                        if (isSyncing) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(4.dp))
                        }
                        Text("同步原校", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = onImportClick,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("课表导入")
            }
            Button(
                onClick = onAddManual,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("手动加课")
            }
        }

        if (courses.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = isGridView,
                    onClick = { isGridView = true },
                    label = { Text("网格课表", style = MaterialTheme.typography.labelSmall) },
                    leadingIcon = { Icon(Icons.Default.GridView, contentDescription = null, modifier = Modifier.size(16.dp)) }
                )
                FilterChip(
                    selected = !isGridView,
                    onClick = { isGridView = false },
                    label = { Text("列表视图", style = MaterialTheme.typography.labelSmall) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.ViewList, contentDescription = null, modifier = Modifier.size(16.dp)) }
                )
                if (!isGridView) {
                    FilterChip(
                        selected = listOnlyThisWeek,
                        onClick = { listOnlyThisWeek = !listOnlyThisWeek },
                        label = {
                            Text(
                                if (listOnlyThisWeek) "第${viewingWeek}周" else "全部周",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    )
                }
            }
        }

        if (courses.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("暂无课程数据", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "可点击右上“手动加课”录入，或点击“课表导入”选择多校通用导入。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else if (isGridView) {
            WeeklyCourseGrid(
                courses = courses,
                today = today,
                startMonday = startMonday,
                currentWeek = currentWeek,
                viewingWeek = viewingWeek,
                onChangeWeek = { viewingWeek = it.coerceIn(1, 52) },
                onCourseClick = { selectedGridCourse = it }
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                (1..7).forEach { dow ->
                    val dayCourses = grouped[dow].orEmpty()
                    if (dayCourses.isNotEmpty()) {
                        item(key = "header_$dow") {
                            Text(
                                text = dayNames[dow - 1],
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 6.dp)
                            )
                        }
                        items(dayCourses, key = { "course_${it.id}" }) { course ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = course.courseName,
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        val weekLabel = when (course.weekType) {
                                            1 -> "单周"
                                            2 -> "双周"
                                            else -> "全周"
                                        }
                                        Text(
                                            text = "${course.startTime}-${course.endTime} · ${course.location.ifBlank { "地点未填" }} · ${course.startWeek}-${course.endWeek}周($weekLabel)",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(onClick = { onDeleteCourse(course.id) }) {
                                        Icon(Icons.Default.DeleteOutline, contentDescription = "删除课程")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    selectedGridCourse?.let { course ->
        val weekLabel = when (course.weekType) {
            1 -> "单周"
            2 -> "双周"
            else -> "全周"
        }
        AlertDialog(
            onDismissRequest = { selectedGridCourse = null },
            title = { Text(course.courseName) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("时间：${dayNames[(course.dayOfWeek - 1).coerceIn(0, 6)]} ${course.startTime} - ${course.endTime}")
                    Text("地点：${course.location.ifBlank { "未填写" }}")
                    Text("周次：第 ${course.startWeek} - ${course.endWeek} 周 ($weekLabel)")
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedGridCourse = null }) { Text("关闭") }
            },
            dismissButton = {
                TextButton(onClick = {
                    onDeleteCourse(course.id)
                    selectedGridCourse = null
                }) {
                    Text("删除课程", color = MaterialTheme.colorScheme.error)
                }
            }
        )
    }
}

@Composable
private fun WeeklyCourseGrid(
    courses: List<CourseEntity>,
    today: LocalDate,
    startMonday: LocalDate,
    currentWeek: Int,
    viewingWeek: Int,
    onChangeWeek: (Int) -> Unit,
    onCourseClick: (CourseEntity) -> Unit
) {
    val weekCourses = remember(courses, viewingWeek) {
        courses.filter { it.isActiveInWeek(viewingWeek) }
    }
    var swipeAccum by remember { mutableFloatStateOf(0f) }

    val dayHeaders = listOf("一", "二", "三", "四", "五", "六", "日")
    val slots = remember(courses) { courses.map { it.startTime }.distinct().sorted() }
    val cells = remember(weekCourses) { weekCourses.groupBy { it.dayOfWeek to it.startTime } }
    val isDarkTheme = isSystemInDarkTheme()
    val palette = if (isDarkTheme) {
        listOf(
            Color(0xFF1E3A5F) to Color(0xFFBFDBFE),
            Color(0xFF14532D) to Color(0xFFBBF7D0),
            Color(0xFF713F12) to Color(0xFFFDE68A),
            Color(0xFF4C1D95) to Color(0xFFE9D5FF),
            Color(0xFF831843) to Color(0xFFFBCFE8),
            Color(0xFF164E63) to Color(0xFFA5F3FC)
        )
    } else {
        listOf(
            Color(0xFFDBEAFE) to Color(0xFF1E3A8A),
            Color(0xFFDCFCE7) to Color(0xFF14532D),
            Color(0xFFFEF3C7) to Color(0xFF78350F),
            Color(0xFFF3E8FF) to Color(0xFF581C87),
            Color(0xFFFFE4E6) to Color(0xFF881337),
            Color(0xFFCFFAFE) to Color(0xFF164E63)
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(viewingWeek) {
                detectHorizontalDragGestures(
                    onDragStart = { swipeAccum = 0f },
                    onHorizontalDrag = { _, dragAmount -> swipeAccum += dragAmount },
                    onDragEnd = {
                        if (swipeAccum > 100f && viewingWeek > 1) {
                            onChangeWeek(viewingWeek - 1)
                        } else if (swipeAccum < -100f && viewingWeek < 52) {
                            onChangeWeek(viewingWeek + 1)
                        }
                        swipeAccum = 0f
                    },
                    onDragCancel = { swipeAccum = 0f }
                )
            }
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        // 周次切换栏：默认聚焦当前教学周，支持前后翻周与一键回本周
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { onChangeWeek(viewingWeek - 1) },
                    enabled = viewingWeek > 1,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(Icons.Default.ChevronLeft, contentDescription = "上一周", modifier = Modifier.size(18.dp))
                }
                Text(
                    text = if (viewingWeek == currentWeek) {
                        "第 $viewingWeek 周（本周 · ${weekCourses.size}节）"
                    } else {
                        "第 $viewingWeek 周（${weekCourses.size}节）"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (viewingWeek == currentWeek) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                )
                IconButton(
                    onClick = { onChangeWeek(viewingWeek + 1) },
                    enabled = viewingWeek < 52,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(Icons.Default.ChevronRight, contentDescription = "下一周", modifier = Modifier.size(18.dp))
                }
            }
            if (viewingWeek != currentWeek) {
                TextButton(
                    onClick = { onChangeWeek(currentWeek) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Text("回本周", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        // 周一~周日表头（附带该周日期与今日高亮）
        val weekMonday = startMonday.plusWeeks((viewingWeek - 1).toLong())
        Row(modifier = Modifier.fillMaxWidth()) {
            Box(modifier = Modifier.width(38.dp))
            dayHeaders.forEachIndexed { index, d ->
                val colDate = weekMonday.plusDays(index.toLong())
                val isTodayCol = colDate == today
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(
                            if (isTodayCol) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                            else Color.Transparent
                        )
                        .padding(vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = d,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isTodayCol) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${colDate.monthValue}/${colDate.dayOfMonth}",
                        fontSize = 9.sp,
                        color = if (isTodayCol) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))

        slots.forEach { slotLabel ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = slotLabel,
                    fontSize = 9.sp,
                    lineHeight = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .width(38.dp)
                        .padding(top = 6.dp)
                )
                (1..7).forEach { dow ->
                    val cellCourses = cells[dow to slotLabel].orEmpty()
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 1.5.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        if (cellCourses.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(74.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f))
                            )
                        } else {
                            cellCourses.forEach { course ->
                                val colorPair = palette[Math.floorMod(course.courseName.hashCode(), palette.size)]
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(if (cellCourses.size == 1) 74.dp else 54.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(colorPair.first)
                                        .clickable { onCourseClick(course) }
                                        .padding(3.dp)
                                ) {
                                    Column {
                                        Text(
                                            text = course.courseName,
                                            color = colorPair.second,
                                            fontSize = 9.sp,
                                            lineHeight = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (course.location.isNotBlank()) {
                                            Text(
                                                text = "@${course.location.substringBefore(" · ")}",
                                                color = colorPair.second.copy(alpha = 0.8f),
                                                fontSize = 8.sp,
                                                lineHeight = 10.sp,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(72.dp))
    }
}

@Composable
private fun SettingsTab(
    uiState: ScheduleSettingsUiState,
    onSaveByok: (String, String, String, String) -> Unit,
    onTestConnection: (String, String, String) -> Unit,
    onSaveSemesterDate: (String) -> Unit,
    onSaveAlarmQuietRules: (Boolean, String) -> Unit,
    onSetDailyBriefingEnabled: (Boolean) -> Unit,
    onPreviewDailyBriefing: () -> Unit,
    onToggleRoot: (Boolean) -> Unit,
    onTestAlarm: () -> Unit,
    onRunRollover: () -> Unit,
    onFetchModels: (String, String) -> Unit,
    onClearAvailableModels: () -> Unit,
    onSetUseLocalModel: (Boolean) -> Unit,
    onSetWhaleWidgetEnabled: (Boolean) -> Unit,
    onSelectLocalModel: (String) -> Unit,
    onDownloadLocalModel: (String) -> Unit,
    onCancelDownload: () -> Unit,
    onDeleteLocalModel: (String) -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit
) {
    var baseUrl by remember(uiState.config.apiBaseUrl) { mutableStateOf(uiState.config.apiBaseUrl) }
    var apiKey by remember(uiState.config.apiKey) { mutableStateOf(uiState.config.apiKey) }
    var modelName by remember(uiState.config.modelName) { mutableStateOf(uiState.config.modelName) }
    var customPrompt by remember(uiState.config.customSystemPrompt) { mutableStateOf(uiState.config.customSystemPrompt) }
    var semesterDate by remember(uiState.config.semesterStartDate) { mutableStateOf(uiState.config.semesterStartDate) }
    var noAlarmBeforeClass by remember(uiState.config.noAlarmBeforeFirstClassEnd) {
        mutableStateOf(uiState.config.noAlarmBeforeFirstClassEnd)
    }
    var weekendEarliest by remember(uiState.config.weekendEarliestAlarmTime) {
        mutableStateOf(uiState.config.weekendEarliestAlarmTime)
    }
    var showApiKey by remember { mutableStateOf(false) }
    var section by rememberSaveable { mutableIntStateOf(0) }
    val scrolling = rememberScrollState()
    androidx.compose.runtime.LaunchedEffect(section) { scrolling.scrollTo(0) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrolling)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            listOf("助手","日程","提醒","数据").forEachIndexed { index, title ->
                FilterChip(section==index, { section=index }, { Text(title) })
            }
        }
        if (section == 0) {
        // 0. AI 引擎模式切换卡片
        Card(shape = RoundedCornerShape(16.dp)) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("选择 AI 助手", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(
                        selected = !uiState.config.useLocalModel,
                        onClick = { onSetUseLocalModel(false) },
                        label = { Text("云端服务") }
                    )
                    FilterChip(
                        selected = uiState.config.useLocalModel,
                        onClick = { onSetUseLocalModel(true) },
                        label = { Text("手机本地") }
                    )
                }
                Text(
                    text = if (uiState.config.useLocalModel) {
                        "在下方下载并选用一个模型。无需密钥，每次请说清任务和日期。开启联网搜索时可能向外部服务发送查询。"
                    } else {
                        "填写服务商提供的接口地址、API 密钥和模型名称。对话和相关日程将发送给该服务商，可能产生费用。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!uiState.config.useLocalModel) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("悬浮猫猫观察挂件", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "可拖拽贴边缩进，实时查看余额、上下文占用、缓存命中率并一键交接会话",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = uiState.config.whaleWidgetEnabled,
                            onCheckedChange = onSetWhaleWidgetEnabled
                        )
                    }
                }
            }
        }

        // 0.5 本地离线模型下载与管理（仅在启用本地模式时展开）
        if (uiState.config.useLocalModel) {
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("本地模型 · 建议使用 Wi-Fi 下载", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    val dlState = uiState.downloadState
                    dlState.errorMessage?.let { err ->
                        Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    LocalModelManager.AVAILABLE_MODELS.forEach { spec ->
                        val isSelected = uiState.config.selectedLocalModelId == spec.id
                        val isDownloaded = spec.id in uiState.downloadedModelIds
                        val isDownloadingThis = dlState.downloadingModelId == spec.id

                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                }
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(spec.displayName, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    Text(spec.sizeLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                                Text(spec.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                                if (isDownloadingThis) {
                                    LinearProgressIndicator(
                                        progress = { dlState.progress },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        val pct = (dlState.progress * 100).toInt()
                                        Text(
                                            text = when {
                                                dlState.verifying -> "正在校验模型文件…"
                                                dlState.totalMb == 0L -> "已接收 ${dlState.downloadedMb} MB"
                                                else -> "下载中 $pct% (${dlState.downloadedMb}/${dlState.totalMb} MB)"
                                            },
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                        TextButton(onClick = onCancelDownload) { Text("取消") }
                                    }
                                } else {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (isDownloaded) {
                                            Button(
                                                onClick = { onSelectLocalModel(spec.id) },
                                                enabled = !isSelected
                                            ) {
                                                Text(if (isSelected) "当前使用中" else "切换使用")
                                            }
                                            OutlinedButton(onClick = { onDeleteLocalModel(spec.id) }) {
                                                Text("删除")
                                            }
                                        } else {
                                            Button(
                                                onClick = {
                                                    onSelectLocalModel(spec.id)
                                                    onDownloadLocalModel(spec.id)
                                                },
                                                enabled = dlState.downloadingModelId == null
                                            ) {
                                                Text("一键下载")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        var advanced by rememberSaveable { mutableStateOf(false) }
        if (uiState.config.useLocalModel) TextButton({ advanced = !advanced }) { Text(if (advanced) "收起高级配置" else "高级配置与自定义提示词") }
        if (!uiState.config.useLocalModel || advanced)
        Card(shape = RoundedCornerShape(16.dp)) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("云端接口与提示词", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("API Base URL") },
                    placeholder = { Text("https://api.openai.com/v1/") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API Key") },
                    singleLine = true,
                    visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showApiKey = !showApiKey }) {
                            Icon(
                                imageVector = if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = "显示或隐藏 Key"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = modelName,
                        onValueChange = { modelName = it },
                        label = { Text("Model Name（需支持 Tool Use）") },
                        placeholder = { Text("gpt-4o-mini / deepseek-chat") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = { onFetchModels(baseUrl, apiKey) },
                        enabled = !uiState.isFetchingModels
                    ) {
                        if (uiState.isFetchingModels) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text("获取模型")
                        }
                    }
                }
                OutlinedTextField(
                    value = customPrompt,
                    onValueChange = { customPrompt = it },
                    label = { Text("自定义人设 / System Prompt（可选）") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { onSaveByok(baseUrl, apiKey, modelName, customPrompt) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("保存配置")
                    }
                    OutlinedButton(
                        onClick = { onTestConnection(baseUrl, apiKey, modelName) },
                        enabled = !uiState.isTestingConnection,
                        modifier = Modifier.weight(1f)
                    ) {
                        if (uiState.isTestingConnection) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text("测试连通性")
                    }
                }
                Text(
                    text = "地址须使用 HTTPS（本机调试可用 localhost）。API Key 仅在本机系统安全存储中保存，不会进入备份或课表。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                uiState.testResultMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (msg.startsWith("连接成功")) MaterialTheme.colorScheme.secondary
                        else MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        }
        if (section == 1) {
        // 2. 学期第一周日期
        Card(shape = RoundedCornerShape(16.dp)) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("学期教学周基准", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = semesterDate,
                        onValueChange = { semesterDate = it },
                        label = { Text("第1周周一 (YYYY-MM-DD)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = { onSaveSemesterDate(semesterDate) }) {
                        Text("保存")
                    }
                }
            }
        }

        }
        if (section == 2) {
        // 2.5 防打扰与闹钟规则
        Card(shape = RoundedCornerShape(16.dp)) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("防打扰与闹钟规则", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("第一节课下课前不响闹钟", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "早八→09:40 后允许响铃，早十→11:40 后允许响铃，避免吵到舍友。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = noAlarmBeforeClass,
                        onCheckedChange = {
                            noAlarmBeforeClass = it
                            onSaveAlarmQuietRules(it, weekendEarliest)
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = weekendEarliest,
                        onValueChange = { weekendEarliest = it },
                        label = { Text("无课日 / 周末最早闹钟 (HH:mm)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = { onSaveAlarmQuietRules(noAlarmBeforeClass, weekendEarliest) }) {
                        Text("保存")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("今日日程简报定时通知", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "在防打扰时间结束后，自动推送今日剩余课程、待办与 48h 内临近 DDL 汇总。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = uiState.config.dailyBriefingEnabled,
                        onCheckedChange = onSetDailyBriefingEnabled
                    )
                }
                OutlinedButton(
                    onClick = onPreviewDailyBriefing,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Notifications, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("立即预览今日日程简报")
                }
            }
        }


        Card(shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                com.chronos.ai.system.alarm.AlarmSettings()
            }
        }

        // 3. Root 保活与强闹钟设置
        Card(shape = RoundedCornerShape(16.dp)) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Root 权限保活与强提醒", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        val rootStatusLabel = when (uiState.hasRootAccess) {
                            true -> "（当前已授权 Root）"
                            false -> "（未检测到 Root，将降级运行）"
                            null -> "（检测中...）"
                        }
                        Text("启用 Root 系统级保活 $rootStatusLabel", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "自动加入 Doze 白名单；无 Root 时优雅降级为普通精确闹钟。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = uiState.config.rootKeepAliveEnabled,
                        onCheckedChange = onToggleRoot
                    )
                }
                OutlinedButton(
                    onClick = onTestAlarm,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Alarm, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("测试 5 秒后全屏强闹钟")
                }
                OutlinedButton(
                    onClick = onRunRollover,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("立即执行未完成任务智能流转")
                }
            }
        }

        }
        if (section == 3) {
        WorkspaceSettings()
        // 4. 本地 JSON 数据备份与恢复
        Card(shape = RoundedCornerShape(16.dp)) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("本地数据备份与恢复", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    text = "导出或恢复课表、待办与聊天记录 JSON（不包含 API Key、Cookie 与教务账号密码）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = onExportBackup,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Backup, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("导出 JSON")
                    }
                    Button(
                        onClick = onImportBackup,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("从 JSON 恢复")
                    }
                }
            }
        }

        }
        Text(
            text = "Chronos AI v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp, bottom = 72.dp)
        )
    }

    if (uiState.availableModels.isNotEmpty()) {
        ModelPickerDialog(
            models = uiState.availableModels,
            onSelect = { selected ->
                modelName = selected
                onClearAvailableModels()
            },
            onDismiss = onClearAvailableModels
        )
    }
}

@Composable
private fun ModelPickerDialog(
    models: List<String>,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(models, query) {
        if (query.isBlank()) models
        else models.filter { it.contains(query.trim(), ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择模型 (${filtered.size})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("搜索模型名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                LazyColumn(modifier = Modifier.height(260.dp)) {
                    items(filtered, key = { it }) { id ->
                        TextButton(
                            onClick = { onSelect(id) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = id,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@Composable
private fun SchoolAccountDialog(
    initialStudentId: String,
    savedStudentIdMasked: String?,
    isSaving: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onSaveAndVerify: (String, String) -> Unit,
    onClearCredentials: () -> Unit
) {
    var studentId by remember(initialStudentId) { mutableStateOf(initialStudentId) }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(8.dp))
                Text("原校正方账号自动续期")
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = "仅适用 zfjw.fjlzy.com。其他高校请使用多校通用导入。学号与密码仅通过 Android Keystore (AES-256) 硬件加密保存在本机，绝不上传至任何 AI 或第三方服务器；仅在 Cookie 过期时直连学校官方教务静默续期。",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }

                if (savedStudentIdMasked != null) {
                    Text(
                        text = "当前已保存本机账号：$savedStudentIdMasked（重新输入可覆盖）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                OutlinedTextField(
                    value = studentId,
                    onValueChange = { studentId = it },
                    label = { Text("教务学号") },
                    singleLine = true,
                    enabled = !isSaving,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("教务密码") },
                    singleLine = true,
                    enabled = !isSaving,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = "显示或隐藏密码"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                errorMessage?.let { err ->
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSaveAndVerify(studentId, password) },
                enabled = !isSaving && studentId.isNotBlank() && password.isNotBlank()
            ) {
                if (isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("验证中...")
                } else {
                    Text("验证并本地保存")
                }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (savedStudentIdMasked != null) {
                    TextButton(
                        onClick = onClearCredentials,
                        enabled = !isSaving
                    ) {
                        Text("清除本地账号", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    enabled = !isSaving
                ) {
                    Text("取消")
                }
            }
        }
    )
}

@Composable
private fun AddCourseDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, Int, String, String, String, Int, Int) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var dow by remember { mutableStateOf("1") }
    var startTime by remember { mutableStateOf("08:00") }
    var endTime by remember { mutableStateOf("09:40") }
    var location by remember { mutableStateOf("") }
    var startWeek by remember { mutableStateOf("1") }
    var endWeek by remember { mutableStateOf("16") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("手动添加课程") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("课程名称") }, singleLine = true)
                OutlinedTextField(value = dow, onValueChange = { dow = it }, label = { Text("星期几 (1-7)") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = startTime, onValueChange = { startTime = it }, label = { Text("开始 HH:mm") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = endTime, onValueChange = { endTime = it }, label = { Text("结束 HH:mm") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                OutlinedTextField(value = location, onValueChange = { location = it }, label = { Text("上课地点（可选）") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = startWeek, onValueChange = { startWeek = it }, label = { Text("起始周") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = endWeek, onValueChange = { endWeek = it }, label = { Text("结束周") }, singleLine = true, modifier = Modifier.weight(1f))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(
                        name,
                        dow.toIntOrNull() ?: 1,
                        startTime,
                        endTime,
                        location,
                        startWeek.toIntOrNull() ?: 1,
                        endWeek.toIntOrNull() ?: 16
                    )
                },
                enabled = name.isNotBlank()
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun WorkspaceSettings() {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as com.chronos.ai.ChronosApp
    val workspace = remember { app.container.attachmentProcessor.workspace }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var files by remember { mutableStateOf(emptyList<String>()) }
    var selected by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf(false) }
    LaunchedEffect(workspace, expanded) { files = workspace.fileNames() }
    Card(shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("AI 文件工作区", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("云端排期可按需读取已发送的文档。原件保存在本机，读取过的片段可能保留在聊天记录和 JSON 备份中。",
                style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "收起" else "管理文件（" + files.size + "）")
            }
            if (expanded) {
                if (failure) Text("文件删除失败，请重试")
                files.forEach { name ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, modifier = Modifier.weight(1f))
                        TextButton(onClick = { selected = name }) { Text("删除") }
                    }
                }
            }
        }
    }
    selected?.let { name ->
        AlertDialog(onDismissRequest = { selected = null },
            title = { Text("删除本机工作区副本？") },
            text = { Text(name + " 将从工作区移除，原始文件和历史对话不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    selected = null
                    scope.launch {
                        failure = !workspace.removeFile(name)
                        files = workspace.fileNames()
                    }
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { selected = null }) { Text("取消") } }
        )
    }
}
