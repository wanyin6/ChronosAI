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
import com.chronos.ai.R
import com.chronos.ai.di.AppContainer
import kotlinx.coroutines.launch

@Composable
fun WelcomeScreen(container: AppContainer, notify: () -> Unit, finish: (ChronosTab?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = container.localModelManager
    val state by manager.downloadState.collectAsStateWithLifecycle()
    val model = "qwen2.5-1.5b"
    val ready = remember(state) { manager.isModelDownloaded(model) }
    val memory = remember { ActivityManager.MemoryInfo().apply {
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(this)
    } }
    val free = remember(state.downloadingModelId) { manager.getModelFile(model).parentFile?.usableSpace ?: 0L }
    val supported = android.os.Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "x86_64" }
    var step by rememberSaveable { mutableIntStateOf(0) }
    Dialog({ finish(null) }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().padding(22.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("CHRONOS    /    0" + (step+1) + "   —   03", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    TextButton({ finish(null) }) { Text("跳过") }
                }
                key(step) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Row(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(Color(0xFF48399D),Color(0xFF7562D3))), RoundedCornerShape(28.dp)).padding(20.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text(listOf("把时间留给重要的事","让 AI 在手机上运行","从第一件小事开始")[step],
                                Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.headlineSmall)
                            Image(painterResource(R.drawable.neko_idle), null, Modifier.size(86.dp))
                        }
                        when (step) {
                            0 -> {
                                Text("备考、工作，或只是记得去取快递。没有课表也能使用全部日程功能。")
                                Hint("设定目标", "填入截止日和剩余工作量，按日历里的空闲时间分配每天的目标。")
                                Hint("管理轻重缓急", "把考试标成重要，取件标成次要。时间冲突时，已有安排会被保留。")
                                Hint("先用日程也可以", "目标规划、待办和课表都能离线使用，无需账号或模型。")
                            }
                            1 -> {
                                Text("设备内存 %.1f GB   ·   存储可用 %.1f GB".format(memory.totalMem / 1e9, free / 1e9))
                                Hint("轻量 · Qwen2.5 1.5B", "约 1.05 GB，建议在 Wi-Fi 下下载。模型在本机处理文字，可在设置中更换。")
                                if (!supported || memory.totalMem < 5_500_000_000L || free < 1_300_000_000L && !ready)
                                    Text("当前设备可能不适合本地推理，建议先使用日程功能。")
                                if (state.downloadingModelId != null) {
                                    LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
                                    Text("下载中，可继续下一步。下载进度在设置中查看。")
                                } else {
                                    Button(onClick = { scope.launch {
                                        container.appPreferences.setSelectedLocalModelId(model)
                                        container.appPreferences.setUseLocalModel(true)
                                        if (!ready) manager.startDownload(model)
                                        else step = 2
                                    } }, enabled = supported && (ready || free >= 1_300_000_000L)) {
                                        Text(if (ready) "启用已下载的轻量模型" else "下载并选用轻量模型")
                                    }
                                    state.errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                }
                                TextButton({ finish(ChronosTab.Settings) }) { Text("其他模型与云端设置") }
                            }
                            else -> {
                                Hint("今日 → 制定目标", "例如选择四级词汇，输入考试日期、已掌握词数和每天可用时间。预览后再加入日程。")
                                Hint("今日 → ＋", "添加工作会议或取件提醒，填好时间和时长。点任务的提醒按钮设置闹钟。")
                                OutlinedButton(notify) { Text("允许接收提醒通知") }
                                TextButton({ finish(ChronosTab.ScheduleSettings) }) { Text("我有课表，去导入") }
                            }
                        }
                    }
                }
                Button({ if (step < 2) step++ else finish(ChronosTab.Today) }, Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 54.dp)) {
                    Text(listOf("检查设备环境", "继续使用日程", "进入今日")[step])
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
