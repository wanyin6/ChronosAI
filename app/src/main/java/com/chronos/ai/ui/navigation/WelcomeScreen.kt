package com.chronos.ai.ui.navigation

import android.app.ActivityManager
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chronos.ai.ai.local.FAST_MODEL
import com.chronos.ai.R
import com.chronos.ai.di.AppContainer
import kotlinx.coroutines.launch

@Composable
fun WelcomeScreen(container: AppContainer, notify: () -> Unit, finish: (ChronosTab?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = container.localModelManager
    val state by manager.downloadState.collectAsStateWithLifecycle()
    var model by rememberSaveable { mutableStateOf(state.downloadingModelId ?: FAST_MODEL) }
    val options = listOf(manager.findSpec(FAST_MODEL), manager.findSpec("qwen2.5-1.5b"))
    val required = if (model == FAST_MODEL) 620_000_000L else 1_300_000_000L
    val ready = remember(model, state) { manager.isModelDownloaded(model) }
    val memory = remember { ActivityManager.MemoryInfo().apply {
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(this)
    } }
    val free = remember(model, state.downloadingModelId) { manager.getModelFile(model).parentFile?.usableSpace ?: 0L }
    val supported = android.os.Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "x86_64" }
    var step by rememberSaveable { mutableIntStateOf(0) }
    Dialog({ finish(null) }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 22.dp, vertical = 12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("CHRONOS    /    0" + (step+1) + "   —   03", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    TextButton({ finish(null) }) { Text("跳过") }
                }
                key(step) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        com.chronos.ai.ui.theme.Horizon(
                            listOf("欢迎使用","本地助手","你的第一天")[step],
                            listOf("把时间留给\n重要的事","你的手机，\n你的助手","从一件小事开始")[step],
                            listOf("生活、学习与工作，共用一本日程。","无需密钥，模型按需下载。","计划可以随时调整。")[step],step==1)
                        when (step) {
                            0 -> {
                                Text("备考、工作，或只是记得去取快递。没有课表也能使用全部日程功能。")
                                Hint("设定目标", "说出想做到的事，比如考四级。助手会看你的日程，告诉你每天练什么。")
                                Hint("管理轻重缓急", "把考试标成重要，取件标成次要。时间冲突时，已有安排会被保留。")
                                Hint("先用日程也可以", "目标规划、待办和课表都能离线使用，无需账号或模型。")
                            }
                            1 -> {
                                Text("设备内存 %.1f GB   ·   存储可用 %.1f GB".format(memory.totalMem / 1e9, free / 1e9))
                                options.forEach { spec ->
                                    val selected = spec.id == model
                                    Surface(onClick = { model = spec.id }, enabled = state.downloadingModelId == null,
                                        shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth(),
                                        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
                                        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            RadioButton(selected, onClick = null)
                                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text(spec.displayName, style = MaterialTheme.typography.titleMedium)
                                                Text(spec.sizeLabel + " · " + spec.description, style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                    }
                                }
                                if (!supported || memory.totalMem < (if (model == FAST_MODEL) 3_500_000_000L else 5_500_000_000L) || free < required && !ready)
                                    Text("当前设备可能不适合本地推理，建议先使用日程功能。")
                                if (state.downloadingModelId != null) {
                                    LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
                                    Text(when {
                                        state.verifying -> "下载完成，正在校验模型文件…"
                                        state.errorMessage != null -> state.errorMessage.orEmpty()
                                        state.totalMb == 0L -> "正在连接或接收模型，已下载 ${state.downloadedMb} MB"
                                        else -> "正在下载 ${(state.progress * 100).toInt()}%，可继续下一步。下载进度在设置中查看。"
                                    })
                                } else {
                                    Button(onClick = { scope.launch {
                                        container.appPreferences.setSelectedLocalModelId(model)
                                        container.appPreferences.setUseLocalModel(true)
                                        if (!ready) manager.startDownload(model)
                                        else step = 2
                                    } }, enabled = supported && (ready || free >= required)) {
                                        Text(if (ready) "启用已下载的模型" else "下载并启用 ${manager.findSpec(model).sizeLabel}")
                                    }
                                    state.errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                }
                                TextButton({ finish(ChronosTab.Settings) }) { Text("其他模型与云端设置") }
                            }
                            else -> {
                                Hint("今日 → 制定目标", "选择准备四级、汇报或面试，填写目标日期。先看每日安排，满意再保存。")
                                Hint("今日 → ＋", "添加工作会议或取件提醒，填好时间和时长。点任务的提醒按钮设置闹钟。")
                                OutlinedButton(notify) { Text("允许接收提醒通知") }
                                TextButton({ finish(ChronosTab.ScheduleSettings) }) { Text("我有课表，去导入") }
                            }
                        }
                        Button(
                            onClick = { if (step < 2) step++ else finish(ChronosTab.Today) },
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).heightIn(min = 56.dp)
                        ) {
                            Text(listOf("检查设备环境", "继续使用日程", "进入今日")[step])
                        }
                        Spacer(Modifier.height(28.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun Hint(title: String, detail: String) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Text(detail, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
