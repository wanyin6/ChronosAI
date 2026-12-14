package com.chronos.ai.ui.schedule

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.chronos.ai.ChronosApp
import com.chronos.ai.ai.UniversityTable
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.util.zip.ZipFile

private fun readTables(context: Context, uri: Uri): List<List<List<String>>> {
    val tmp = File.createTempFile("courses", ".tmp", context.cacheDir)
    try {
        requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
            tmp.outputStream().use { out ->
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    require(total <= 8388608) { "文件超过 8 MB，请只导出个人课表" }
                    out.write(buffer,0,n)
                }
            }
        }
        val magic = tmp.inputStream().use { it.read() * 256 + it.read() }
        require(magic != 0xd0cf) { "旧版 XLS 请另存为 XLSX 或 CSV" }
        if (magic != 0x504b) {
            val bytes = tmp.readBytes()
            val text = runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }
                .getOrElse { bytes.toString(charset("GB18030")) }
            return listOf(UniversityTable.rows(text))
        }
        val parser = (context.applicationContext as ChronosApp).container.attachmentProcessor
        return ZipFile(tmp).use { zip ->
            var budget = 12L * 1024 * 1024
            fun data(name: String): ByteArray? {
                val entry = zip.getEntry(name) ?: return null
                require(entry.size in 0L..budget) { "工作簿内容过大，请只保留课表页" }
                budget -= entry.size
                return ByteArray(entry.size.toInt()).also { bytes ->
                    java.io.DataInputStream(zip.getInputStream(entry)).use { it.readFully(bytes) }
                }
            }
            val strings = data("xl/sharedStrings.xml")?.let(parser::parseXlsxSharedStrings).orEmpty()
            val sheets = zip.entries().asSequence().map { it.name }
                .filter { it.matches(Regex("""xl/worksheets/sheet\d+\.xml""")) }.toList()
            require(sheets.size in 1..24) { "请选择包含 1–24 张工作表的 XLSX" }
            sheets.map { name ->
                val rows = mutableListOf<List<String>>()
                parser.parseXlsxSheetRows(requireNotNull(data(name)),strings,emptySet(),false) { rows.add(it) }
                rows
            }
        }
    } finally { tmp.delete() }
}

@Composable
internal fun UniversityImport(onPreview: (UniversityTable.Result) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("university_periods",Context.MODE_PRIVATE) }
    var periods by remember { mutableStateOf(prefs.getString("periods",null) ?: UniversityTable.STANDARD) }
    var end by remember { mutableStateOf(prefs.getInt("weeks",20).toString()) }
    var editing by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var web by remember { mutableStateOf(false) }
    var choices by remember { mutableStateOf<List<UniversityTable.Result>>(emptyList()) }
    val scope = rememberCoroutineScope()
    fun parse(source: () -> List<List<List<String>>>) {
        if (busy) return
        val hours = periods
        val weeks = end.toIntOrNull() ?: 0
        busy = true
        error = ""
        scope.launch {
            try {
                val results = withContext(Dispatchers.IO) {
                    val tables = source()
                    tables.map { UniversityTable.parse(it,hours,weeks) }
                }
                val valid = results.filter { it.courses.isNotEmpty() }.distinct()
                if (valid.isEmpty()) error = results.flatMap { it.warnings }.take(3).joinToString("\n")
                    .ifEmpty { "未找到可识别的课表，请打开个人课表页，或复制表格导入" }
                else {
                    prefs.edit().putString("periods",hours).putInt("weeks",weeks).apply()
                    if (valid.size == 1) onPreview(valid.first()) else choices = valid
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "解析未成功，请检查表头和作息" }
            finally { busy = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) parse { readTables(context,uri) }
    }
    if (choices.isNotEmpty()) {
        AlertDialog(onDismissRequest = { choices = emptyList() }, title = { Text("选择一张课表") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    choices.forEachIndexed { i, table ->
                        TextButton(onClick = { choices = emptyList(); onPreview(table) }) {
                            Text("表 " + (i+1) + " · " + table.courses.size + " 条 · " + table.courses.take(2).joinToString { it.courseName })
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = { choices = emptyList() }) { Text("取消") } })
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp))
    if (web) {
        UniversityBrowser({ web = false; error = "" }) { raw ->
            parse {
                Json.parseToJsonElement(raw).jsonArray.map { table ->
                    table.jsonArray.map { row -> row.jsonArray.map { it.jsonPrimitive.content } }
                }
            }
        }
    } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("多校通用导入", style = MaterialTheme.typography.titleLarge)
        Text("直接读取课表，不调用 AI。请先核对本校节次，已有具体时间的课程按原时间导入。")
        OutlinedButton(onClick = { editing = !editing }) {
            Text(if (editing) "收起作息设置" else "调整本校作息 · 首节 " + periods.substringBefore(" ").take(11))
        }
        if (editing) {
            Text("每节一个起止时间，用空格或换行分隔。节次从 1 开始，最多 30 节。")
            Row {
                TextButton(onClick = { periods = UniversityTable.STANDARD }) { Text("08:00 示例") }
                TextButton(onClick = { periods = UniversityTable.ORIGINAL }) { Text("08:10 示例") }
            }
            OutlinedTextField(periods,{ periods = it },label = { Text("本校作息") },modifier = Modifier.fillMaxWidth())
            OutlinedTextField(end,{ end = it },label = { Text("缺少周次时的默认结束周") },singleLine = true)
        }
        Text("未注明周次时按第 1–" + end + " 周处理。请在设置中核对开学日期。")
        Button(onClick = { picker.launch(arrayOf("*/*")) },enabled = !busy,modifier = Modifier.fillMaxWidth()) {
            Text("选择 XLSX、CSV 或 TSV")
        }
        OutlinedButton(onClick = { web = true; error = "" },enabled = !busy,modifier = Modifier.fillMaxWidth()) {
            Text("在学校官网登录并读取表格")
        }
        Text("也可复制整张表，保留表头。支持周一至周日分列的矩阵，或以下明细格式。")
        Text("课程名称,星期,节次,周次,教室\n高等数学,周一,1-2,1-16周(单),A101",style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(text,{ text = it },label = { Text("粘贴表格") },minLines = 3,maxLines = 8,modifier = Modifier.fillMaxWidth())
        Button(onClick = { val raw = text; parse { listOf(UniversityTable.rows(raw)) } },enabled = !busy && text.isNotBlank()) {
            Text("本地解析并预览")
        }
    }
}

// Read visible tables only, after a user gesture. No login form access or JS bridge.
private const val TABLES = """
(function() {
  const result = [];
  let budget = 300000;
  function visit(doc, depth) {
    if (!doc || depth > 3 || budget <= 0) return;
    for (const table of doc.querySelectorAll('table')) {
      if (result.length >= 32 || budget <= 0) return;
      if (!table.getClientRects().length || table.rows.length > 2000 || table.querySelector('table')) continue;
      const rows = [], spans = [];
      for (const tr of table.rows) {
        const row = [];
        let j = 0;
        for (const cell of tr.cells) {
          while (spans[j] > 0) { row[j] = ''; j++; }
          if (j >= 128) break;
          let value = cell.innerText.trim();
          if (value.length > 4096) value = value.slice(0,4097);
          // Expand a vertically merged course only when the first column is a single period.
          const period = (tr.cells[0]?.innerText || '').trim().match(/^第?(\d{1,2})节?$/);
          if (j > 0 && period && cell.rowSpan > 1 && value && !/\d节/.test(value)) {
            const first = Number(period[1]);
            value += '\n第' + first + '-' + (first + cell.rowSpan - 1) + '节';
          }
          budget -= value.length + 10;
          if (budget < 0) return;
          row[j] = value;
          for (let k = 0; k < Math.min(cell.colSpan,32); k++) {
            spans[j+k] = cell.rowSpan;
            if (k) row[j+k] = '';
          }
          j += Math.min(cell.colSpan,32);
        }
        for (let k = 0; k < spans.length; k++) if (spans[k]) spans[k]--;
        rows.push(row);
      }
      if (rows.length) result.push(rows);
    }
    for (const frame of doc.querySelectorAll('iframe,frame')) {
      try { visit(frame.contentDocument,depth+1); } catch (_) {}
    }
  }
  visit(document,0);
  return result;
})()
"""

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun UniversityBrowser(close: () -> Unit, collect: (String) -> Unit) {
    var input by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var current by remember { mutableStateOf("") }
    var warning by remember { mutableStateOf("") }
    var browser by remember { mutableStateOf<WebView?>(null) }
    fun secure(value: String?) = value?.toHttpUrlOrNull()?.let { it.isHttps && it.username.isEmpty() && it.password.isEmpty() } == true
    Column(Modifier.fillMaxSize().padding(8.dp)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton(onClick = close) { Text("返回") }
            OutlinedTextField(input,{input=it},singleLine=true,label={Text("学校官网 HTTPS 地址")},modifier=Modifier.weight(1f))
            TextButton(onClick = {
                val url = input.trim().let { if ("://" in it) it else "https://$it" }
                if (secure(url)) { warning = ""; address = url; browser?.loadUrl(url) }
                else warning = "请输入有效的 HTTPS 地址"
            }) { Text("打开") }
        }
        if (warning.isNotBlank()) Text(warning,color=MaterialTheme.colorScheme.error)
        Text(if (current.isEmpty()) "请核对学校官方域名后手动登录，不使用已保存的教务账号。仅支持 HTML 表格，若无法登录请改用文件导入。"
            else "当前站点 " + current.toHttpUrlOrNull()?.host.orEmpty(),style=MaterialTheme.typography.bodySmall)
        if (address.isNotEmpty()) {
            AndroidView(modifier = Modifier.weight(1f).fillMaxWidth(),factory = { ctx ->
                WebView(ctx).apply {
                    browser = this
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.setSupportZoom(true)
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this,false)
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) =
                            !secure(request?.url?.toString())
                        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? =
                            if (secure(request?.url?.toString())) null
                            else WebResourceResponse("text/plain","UTF-8",null)
                        override fun onPageStarted(view: WebView?,url: String?,icon: android.graphics.Bitmap?) {
                            current = url.orEmpty()
                        }
                        override fun onReceivedSslError(view: WebView?,handler: SslErrorHandler?,error: android.net.http.SslError?) {
                            handler?.cancel()
                            warning = "证书无法验证，已拒绝连接"
                        }
                    }
                    loadUrl(address)
                }
            },onRelease = { it.stopLoading(); it.destroy(); browser = null },update = {})
            Row {
                TextButton(onClick = { browser?.goBack() }) { Text("网页后退") }
                Button(onClick = { browser?.takeIf { secure(it.url) }?.evaluateJavascript(TABLES,collect) }) {
                    Text("读取当前课表")
                }
            }
        }
    }
}
