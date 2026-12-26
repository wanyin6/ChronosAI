package com.chronos.ai.ui.schedule

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.http.SslError
import android.view.ViewGroup
import android.webkit.CookieManager
import com.chronos.ai.data.local.security.isSchoolUrl
import com.chronos.ai.data.local.security.sameHttpsOrigin
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.chronos.ai.ai.AiOrchestrator
import com.chronos.ai.ai.CourseImportParser
import com.chronos.ai.data.local.datastore.AppConfig
import com.chronos.ai.data.local.datastore.AppPreferences
import com.chronos.ai.data.local.entity.CourseEntity
import com.chronos.ai.data.local.security.SchoolCredentialStore
import com.chronos.ai.data.remote.OpenAiClientFactory
import com.chronos.ai.data.repository.ScheduleRepository
import com.chronos.ai.system.worker.CourseSyncEngine
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val DEFAULT_JWGL_URL = "https://zfjw.fjlzy.com/jwglxt/xtgl/login_slogin.html"

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CourseImportScreen(
    aiOrchestrator: AiOrchestrator,
    courseImportParser: CourseImportParser,
    courseSyncEngine: CourseSyncEngine,
    scheduleRepository: ScheduleRepository,
    appPreferences: AppPreferences,
    schoolCredentialStore: SchoolCredentialStore,
    initialPortalUrl: String,
    initialCookie: String,
    onBack: () -> Unit
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(2) }
    var warnings by remember { mutableStateOf(emptyList<String>()) }
    var saving by remember { mutableStateOf(false) }
    var urlInput by rememberSaveable { mutableStateOf(initialPortalUrl.ifBlank { DEFAULT_JWGL_URL }) }
    var allowedSchoolUrl by rememberSaveable {
        mutableStateOf(initialPortalUrl.ifBlank { DEFAULT_JWGL_URL })
    }
    var rawTextInput by rememberSaveable { mutableStateOf("") }
    var isParsing by remember { mutableStateOf(false) }
    var loadProgress by remember { mutableIntStateOf(100) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var autoFillHint by remember { mutableStateOf<String?>(null) }
    var sslWarningShown by remember { mutableStateOf(false) }
    var parsedCourses by remember { mutableStateOf<List<CourseEntity>?>(null) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var autoRedirectedToSchedule by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val icsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isParsing = true
            val content = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }
            }.getOrNull()
            if (content.isNullOrBlank()) {
                statusMessage = "读取 .ics 文件失败"
            } else {
                val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { courseImportParser.parseIcs(content) }
                if (result.isEmpty()) {
                    statusMessage = "未在 .ics 文件中解析到有效课程事件"
                } else {
                    parsedCourses = result
                }
            }
            isParsing = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("教务课表导入", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            TabRow(selectedTabIndex = selectedTab) {
                listOf("原校正方", "文本 / ICS", "多校通用").forEachIndexed { i, label ->
                    Tab(selected = selectedTab == i, enabled = !isParsing, onClick = {
                        selectedTab = i
                        statusMessage = null
                        warnings = emptyList()
                    }, text = { Text(label) })
                }
            }

            if (isParsing) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("正在解析课表数据...", style = MaterialTheme.typography.bodySmall)
                }
            }

            statusMessage?.let { msg ->
                Text(
                    text = msg,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }

            if (sslWarningShown && selectedTab == 0) {
                Text(
                    text = "无法验证教务网站证书，已停止加载。请检查网络和系统时间。",
                    color = MaterialTheme.colorScheme.secondary,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                )
            }

            autoFillHint?.takeIf { selectedTab == 0 }?.let { hint ->
                Text(
                    text = hint,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                )
            }

            if (selectedTab == 2) {
                UniversityImport { result ->
                    warnings = result.warnings
                    parsedCourses = result.courses
                }
            } else if (selectedTab == 0) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(
                        onClick = { webViewRef?.goBack() },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "网页后退", modifier = Modifier.size(18.dp))
                    }
                    IconButton(
                        onClick = { webViewRef?.reload() },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新", modifier = Modifier.size(18.dp))
                    }
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = { Text("教务系统网址") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        val target = if (urlInput.startsWith("http")) urlInput else "https://$urlInput"
                        if (!sameHttpsOrigin(target, target)) {
                            statusMessage = "仅支持学校 HTTPS 教务站点"
                            return@Button
                        }
                        urlInput = target
                        allowedSchoolUrl = target
                        statusMessage = null
                        scope.launch { appPreferences.setSchoolPortalUrl(target) }
                        webViewRef?.loadUrl(target)
                    }) {
                        Text("打开")
                    }
                }

                if (loadProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { loadProgress / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                    )
                }

                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                allowFileAccess = false
                                allowContentAccess = false
                                javaScriptCanOpenWindowsAutomatically = true
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                setSupportZoom(true)
                                builtInZoomControls = true
                                displayZoomControls = false
                                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            }
                            val cookieManager = CookieManager.getInstance()
                            cookieManager.setAcceptCookie(true)
                            cookieManager.setAcceptThirdPartyCookies(this, false)
                            if (initialCookie.isNotBlank() && sameHttpsOrigin(urlInput, allowedSchoolUrl)) {
                                initialCookie.split(";").forEach { item ->
                                    val trimmed = item.trim()
                                    if (trimmed.isNotBlank()) {
                                        cookieManager.setCookie(urlInput, trimmed)
                                    }
                                }
                                cookieManager.flush()
                            }

                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    loadProgress = newProgress
                                }
                            }

                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean = request?.isForMainFrame == true &&
                                    !sameHttpsOrigin(request.url.toString(), allowedSchoolUrl)

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    statusMessage = null
                                    if (!url.isNullOrBlank()) {
                                        urlInput = url
                                    }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    loadProgress = 100
                                    if (!url.isNullOrBlank() && sameHttpsOrigin(url, allowedSchoolUrl) && view?.url == url) {
                                        CookieManager.getInstance().flush()
                                        val latestCookie = CookieManager.getInstance().getCookie(url).orEmpty()
                                        scope.launch {
                                            appPreferences.setSchoolPortalUrl(url)
                                            if (latestCookie.isNotBlank()) {
                                                appPreferences.saveSchoolSession(cookie = latestCookie)
                                            }
                                        }
                                        // 登录页：在 IO 线程解密后，仅在原校正方登录页注入本地保存的凭据。
                                        if (url.contains("login", ignoreCase = true)) {
                                            scope.launch {
                                                val saved = withContext(Dispatchers.IO) {
                                                    schoolCredentialStore.loadCredentials()
                                                }
                                                if (view?.url != url) return@launch
                                                val jsSid = JSONObject.quote(saved?.studentId.orEmpty())
                                                val jsPwd = JSONObject.quote(saved?.password.orEmpty())
                                                val credScript = """
                                                    (function() {
                                                        if (location.origin !== 'https://zfjw.fjlzy.com' || !location.pathname.includes('login')) return;
                                                        var sid = $jsSid;
                                                        var pwd = $jsPwd;
                                                        var uEl = document.getElementById('yhm') || document.querySelector('input[name="yhm"]');
                                                        var pEl = document.getElementById('mm') || document.querySelector('input[name="mm"]:not([type="hidden"])');
                                                        if (uEl && pEl && sid && pwd) {
                                                            uEl.value = sid;
                                                            pEl.value = pwd;
                                                            uEl.dispatchEvent(new Event('input', { bubbles: true }));
                                                            pEl.dispatchEvent(new Event('input', { bubbles: true }));
                                                            uEl.dispatchEvent(new Event('change', { bubbles: true }));
                                                            pEl.dispatchEvent(new Event('change', { bubbles: true }));
                                                        }
                                                    })();
                                                """.trimIndent()
                                                view?.evaluateJavascript(credScript, null)
                                                autoFillHint = if (saved != null) {
                                                    "已自动填充本地加密保存的账号密码（仅存本机），直接点登录即可。"
                                                } else {
                                                    "如需自动续期，请在课表设置中保存教务账号。"
                                                }
                                            }
                                        } else {
                                            autoFillHint = null
                                        }
                                        // 正方教务登录成功后自动直达个人课表页，免去手动点菜单
                                        if (!autoRedirectedToSchedule && url.contains("index_initMenu", ignoreCase = true)) {
                                            autoRedirectedToSchedule = true
                                            view?.loadUrl(AppConfig.DEFAULT_COURSE_SCHEDULE_URL)
                                        }
                                    }
                                }

                                @SuppressLint("WebViewClientOnReceivedSslError")
                                override fun onReceivedSslError(
                                    view: WebView?,
                                    handler: SslErrorHandler?,
                                    error: SslError?
                                ) {
                                    // 证书异常时禁止登录
                                    sslWarningShown = true
                                    handler?.cancel()
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        statusMessage = "页面加载失败：${error?.description ?: "请检查网络或校园网连接"}"
                                    }
                                }
                            }

                            loadUrl(urlInput.takeIf(::isSchoolUrl) ?: DEFAULT_JWGL_URL)
                            webViewRef = this
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            urlInput = AppConfig.DEFAULT_COURSE_SCHEDULE_URL
                            webViewRef?.loadUrl(AppConfig.DEFAULT_COURSE_SCHEDULE_URL)
                        },
                        enabled = !isParsing
                    ) {
                        Text("直达课表页")
                    }
                    Button(
                        onClick = {
                            val wv = webViewRef ?: return@Button
                            isParsing = true
                            statusMessage = null
                            CookieManager.getInstance().flush()
                            val currentUrl = wv.url ?: urlInput
                            val cookie = CookieManager.getInstance().getCookie(currentUrl).orEmpty()

                            // 1. 优先尝试正方新教务原生 JSON 极速提取（0 AI 等待）
                            if (currentUrl.contains("jwglxt", ignoreCase = true)) {
                                val semJs = "(function(){var x=document.getElementById('xnm');var q=document.getElementById('xqm');return (x?x.value:'')+'|'+(q?q.value:'');})();"
                                wv.evaluateJavascript(semJs) { semRaw ->
                                    scope.launch {
                                        val cleanSem = semRaw?.trim('"').orEmpty()
                                        val parts = cleanSem.split("|")
                                        val xnm = parts.getOrNull(0)?.takeIf { it.length == 4 }
                                        val xqm = parts.getOrNull(1)?.takeIf { it.isNotBlank() }

                                        courseSyncEngine.fetchZfSoftCoursesDirectly(
                                            currentUrl = currentUrl,
                                            cookie = cookie,
                                            overrideXnm = xnm,
                                            overrideXqm = xqm
                                        ).fold(
                                            onSuccess = { parsedCourses = it },
                                            onFailure = { statusMessage = it.message }
                                        )
                                        isParsing = false
                                    }
                                }
                            } else {
                                // 2. 非正方教务系统：回退到网页文本 + AI 解析
                                val extractScript = """
                                    (function() {
                                        function collectText(doc) {
                                            if (!doc || !doc.body) return "";
                                            var text = doc.body.innerText || "";
                                            var frames = doc.querySelectorAll("iframe, frame");
                                            for (var i = 0; i < frames.length; i++) {
                                                try {
                                                    var childDoc = frames[i].contentDocument || frames[i].contentWindow.document;
                                                    var sub = collectText(childDoc);
                                                    if (sub) text += "\n" + sub;
                                                } catch (e) {}
                                            }
                                            return text;
                                        }
                                        return collectText(document);
                                    })();
                                """.trimIndent()
                                wv.evaluateJavascript(extractScript) { raw ->
                                    scope.launch {
                                        val unescaped = raw?.let {
                                            runCatching { OpenAiClientFactory.json.decodeFromString<String>(it) }.getOrNull()
                                        } ?: raw?.trim('"').orEmpty()

                                        if (unescaped.trim().length < 20) {
                                            statusMessage = "未提取到有效网页文本，请确认已登录并打开课表页"
                                            isParsing = false
                                            return@launch
                                        }
                                        aiOrchestrator.parseCoursesFromRawText(unescaped).fold(
                                            onSuccess = { parsedCourses = it },
                                            onFailure = { statusMessage = it.message }
                                        )
                                        isParsing = false
                                    }
                                }
                            }
                        },
                        enabled = !isParsing,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("一键极速提取课表")
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = { icsLauncher.launch(arrayOf("text/calendar", "*/*")) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("选择本地 .ics 课表文件")
                    }

                    OutlinedTextField(
                        value = rawTextInput,
                        onValueChange = { rawTextInput = it },
                        label = { Text("或直接粘贴教务课表文本") },
                        minLines = 8,
                        maxLines = 14,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )

                    Button(
                        onClick = {
                            if (rawTextInput.isBlank()) return@Button
                            scope.launch {
                                isParsing = true
                                statusMessage = null
                                aiOrchestrator.parseCoursesFromRawText(rawTextInput).fold(
                                    onSuccess = { parsedCourses = it },
                                    onFailure = { statusMessage = it.message }
                                )
                                isParsing = false
                            }
                        },
                        enabled = rawTextInput.isNotBlank() && !isParsing,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("使用 AI 解析粘贴文本")
                    }
                }
            }
        }
    }

    parsedCourses?.let { preview ->
        AlertDialog(
            onDismissRequest = { if (!saving) parsedCourses = null },
            title = { Text("核对课表 · ${preview.size} 条上课记录") },
            text = {
                LazyColumn(modifier = Modifier.height(220.dp)) {
                    item {
                        Text("确认后将替换现有课表。" + if (selectedTab != 0) "为避免被原校课表覆盖，将关闭教务自动同步。" else "")
                        if (warnings.isNotEmpty()) Text("有 ${warnings.size} 处未导入，请检查后再决定是否覆盖。\n" +
                            warnings.take(4).joinToString("\n"), color = MaterialTheme.colorScheme.error)
                    }
                    items(preview) { c ->
                        Text(
                            text = "• ${c.courseName} (周${c.dayOfWeek} ${c.startTime}-${c.endTime} ${c.location}) · ${c.startWeek}–${c.endWeek}周${listOf("", "（单）", "（双）").getOrElse(c.weekType) { "" }}",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(vertical = 3.dp)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !saving && preview.isNotEmpty(), onClick = {
                    saving = true
                    scope.launch {
                        try {
                            if (selectedTab != 0) {
                                appPreferences.setAutoSyncCoursesEnabled(false)
                            } else {
                                val url = webViewRef?.url
                                if (url != null && sameHttpsOrigin(url, allowedSchoolUrl)) {
                                    appPreferences.saveSchoolSession(
                                        cookie = CookieManager.getInstance().getCookie(url).orEmpty(),
                                        scheduleUrl = url.takeIf { it.contains("xskbcx", true) } ?: AppConfig.DEFAULT_COURSE_SCHEDULE_URL
                                    )
                                }
                            }
                            scheduleRepository.replaceAllCourses(preview)
                            parsedCourses = null
                            onBack()
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) {
                            parsedCourses = null
                            statusMessage = "保存失败，请检查存储空间和同步设置"
                        } finally { saving = false }
                    }
                }) {
                    Text("覆盖现有课表")
                }
            },
            dismissButton = {
                TextButton(enabled = !saving, onClick = { parsedCourses = null }) {
                    Text("取消")
                }
            }
        )
    }
}
