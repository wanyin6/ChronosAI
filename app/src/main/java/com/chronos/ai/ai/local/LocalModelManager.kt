package com.chronos.ai.ai.local

import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

const val FAST_MODEL = "qwen2.5-0.5b"

data class LocalModelSpec(
    val id: String,
    val displayName: String,
    val sizeLabel: String,
    val description: String,
    val fileName: String,
    val downloadUrl: String,
    val sha256: String? = null,
    val expectedBytes: Long? = null
)

data class ModelDownloadState(
    val downloadingModelId: String? = null,
    val progress: Float = 0f,
    val verifying: Boolean = false,
    val downloadedMb: Long = 0L,
    val totalMb: Long = 0L,
    val errorMessage: String? = null
)

/**
 * 端侧离线模型管理器：
 * 支持 HTTP Range 断点续传、网络抖动自动重试（最多 5 次）与锁屏防休眠。
 */
class LocalModelManager(private val context: Context) {

    companion object {
        val AVAILABLE_MODELS: List<LocalModelSpec> = listOf(
            LocalModelSpec(
                id = FAST_MODEL,
                displayName = "极速 · Qwen2.5 0.5B",
                sizeLabel = "约 491 MB",
                description = "适合短问答和明确提醒，例如「明天下午三点提醒我取快递」。复杂计划请用「今日 → 制定目标」。",
                fileName = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
                downloadUrl = "https://modelscope.cn/models/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/master/qwen2.5-0.5b-instruct-q4_k_m.gguf",
                sha256 = "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db",
                expectedBytes = 491_400_032L
            ),
            LocalModelSpec(
                id = "qwen2.5-1.5b",
                displayName = "均衡 · Qwen2.5 1.5B",
                sizeLabel = "约 1.12 GB",
                description = "省内存、响应快，适合日常提醒与中等长度通知拆解（推荐 6GB+ 内存手机）",
                fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
                downloadUrl = "https://modelscope.cn/models/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/master/qwen2.5-1.5b-instruct-q4_k_m.gguf"
            ),
            LocalModelSpec(
                id = "qwen3-1.7b",
                displayName = "试用 · Qwen3 1.7B",
                sizeLabel = "约 1.8 GB",
                description = "高精度量化 Q8，关闭深度思考以缩短等待。建议 8 GB 以上内存，兼容性待实机验证。",
                fileName = "Qwen3-1.7B-Q8_0.gguf",
                downloadUrl = "https://modelscope.cn/models/Qwen/Qwen3-1.7B-GGUF/resolve/master/Qwen3-1.7B-Q8_0.gguf"
            ),
            LocalModelSpec(
                id = "qwen2.5-3b",
                displayName = "进阶 · Qwen2.5 3B",
                sizeLabel = "约 1.93 GB",
                description = "中文理解与复杂排期更强，适合 8GB+ 内存手机",
                fileName = "qwen2.5-3b-instruct-q4_k_m.gguf",
                downloadUrl = "https://modelscope.cn/models/Qwen/Qwen2.5-3B-Instruct-GGUF/resolve/master/qwen2.5-3b-instruct-q4_k_m.gguf"
            )
        )
        private const val MAX_AUTO_RETRIES = 5
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null

    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                val request = chain.request()
                if (!request.url.isHttps) throw java.io.IOException("模型下载必须使用 HTTPS")
                chain.proceed(request)
            }
            .build()
    }

    private val _downloadState = MutableStateFlow(ModelDownloadState())
    val downloadState: StateFlow<ModelDownloadState> = _downloadState.asStateFlow()

    private fun modelsDir(): File {
        val dir = context.getExternalFilesDir("models") ?: File(context.filesDir, "models")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun findSpec(modelId: String): LocalModelSpec =
        AVAILABLE_MODELS.find { it.id == modelId } ?: AVAILABLE_MODELS.first()

    fun getModelFile(modelId: String): File = File(modelsDir(), findSpec(modelId).fileName)

    private fun getPartFile(modelId: String): File = File(modelsDir(), "${findSpec(modelId).fileName}.part")

    fun isModelDownloaded(modelId: String): Boolean {
        val file = getModelFile(modelId)
        return file.exists() && file.length() > 50 * 1024 * 1024L
    }

    fun getPartialSizeMb(modelId: String): Long {
        val part = getPartFile(modelId)
        return if (part.exists()) part.length() / (1024 * 1024) else 0L
    }

    fun startDownload(modelId: String) {
        if (downloadJob?.isCompleted == false) return
        val spec = findSpec(modelId)
        val targetFile = getModelFile(modelId)
        val partFile = getPartFile(modelId)

        _downloadState.value = ModelDownloadState(downloadingModelId = spec.id)
        downloadJob = scope.launch {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            val wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ChronosAI:ModelDownload")
            wakeLock.acquire(30 * 60 * 1000L)

            try {
                var attempt = 0
                var completed = false
                var lastError: Exception? = null

                while (attempt <= MAX_AUTO_RETRIES && !completed) {
                    try {
                        downloadWithResume(spec, partFile)
                        completed = true
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        lastError = e
                        attempt++
                        if (attempt <= MAX_AUTO_RETRIES) {
                            val savedMb = partFile.length() / (1024 * 1024)
                            _downloadState.value = _downloadState.value.copy(
                                errorMessage = "网络波动，正在自动续传（第 $attempt/$MAX_AUTO_RETRIES 次，已保留 ${savedMb}MB）..."
                            )
                            delay(2_000L)
                        }
                    }
                }

                if (!completed) {
                    val savedMb = if (partFile.exists()) partFile.length() / (1024 * 1024) else 0L
                    _downloadState.value = ModelDownloadState(
                        errorMessage = "下载中断（已保留 ${savedMb}MB 进度，点一键下载可继续续传）：${lastError?.message}"
                    )
                    return@launch
                }

                ensureActive()
                val expectedBytes = spec.expectedBytes
                val actualBytes = partFile.length()
                check((expectedBytes == null && actualBytes > 50L * 1024 * 1024) ||
                    (expectedBytes != null && actualBytes == expectedBytes) ||
                    (spec.sha256 == null && actualBytes > 50L * 1024 * 1024)) {
                    "模型文件大小不完整，请继续下载或重新下载"
                }
                check(actualBytes > 8 && partFile.inputStream().use {
                    java.io.DataInputStream(it).readInt() == 0x47475546
                }) { "下载内容不是有效的 GGUF 模型，请清除下载后重试" }
                spec.sha256?.let { expected ->
                    _downloadState.value = _downloadState.value.copy(progress = 1f, verifying = true, errorMessage = null)
                    val digest = java.security.MessageDigest.getInstance("SHA-256")
                    partFile.inputStream().use { input ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            digest.update(buffer, 0, count)
                        }
                    }
                    if (digest.digest().joinToString("") { "%02x".format(it) } != expected) {
                        partFile.delete()
                        error("模型校验失败，请重新下载")
                    }
                }
                ensureActive()
                if (!partFile.renameTo(targetFile)) {
                    throw IllegalStateException("保存模型文件失败")
                }
                _downloadState.value = ModelDownloadState()
            } catch (_: CancellationException) {
                // 保留 .part 进度，方便下次继续
                val savedMb = if (partFile.exists()) partFile.length() / (1024 * 1024) else 0L
                _downloadState.value = ModelDownloadState(
                    errorMessage = if (savedMb > 0) "已暂停下载（已保留 ${savedMb}MB 进度）" else "已取消下载"
                )
            } catch (e: Exception) {
                val savedMb = if (partFile.exists()) partFile.length() / (1024 * 1024) else 0L
                _downloadState.value = ModelDownloadState(
                    errorMessage = "下载失败（已保留 ${savedMb}MB）：${e.message}"
                )
            } finally {
                if (wakeLock.isHeld) wakeLock.release()
            }
        }
    }

    private suspend fun downloadWithResume(spec: LocalModelSpec, partFile: File) {
        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        val reqBuilder = Request.Builder()
            .url(spec.downloadUrl)
            .header("User-Agent", "Mozilla/5.0 (Android 14; Mobile) ChronosAI/1.0")
            .get()

        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }

        downloadClient.newCall(reqBuilder.build()).execute().use { response ->
            if (response.code == 416) {
                if (existingBytes > 50 * 1024 * 1024L && response.header("Content-Range") == "bytes */$existingBytes") {
                    return
                } else {
                    partFile.delete()
                    throw IllegalStateException("续传偏移无效，正在重新下载")
                }
            }
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}")
            }

            val isAppend = response.code == 206 && existingBytes > 0L
            if (response.code == 206) {
                val range = response.header("Content-Range").orEmpty()
                check(range.startsWith("bytes $existingBytes-")) { "续传位置不匹配，已停止写入" }
            }
            val body = response.body ?: throw IllegalStateException("空响应体")
            val contentLen = body.contentLength()
            val totalBytes = if (contentLen > 0) {
                if (isAppend) existingBytes + contentLen else contentLen
            } else {
                -1L
            }
            var downloadedBytes = if (isAppend) existingBytes else 0L

            _downloadState.value = ModelDownloadState(
                downloadingModelId = spec.id,
                progress = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f,
                downloadedMb = downloadedBytes / (1024 * 1024),
                totalMb = if (totalBytes > 0) totalBytes / (1024 * 1024) else 0L
            )

            body.byteStream().use { input ->
                FileOutputStream(partFile, isAppend).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var lastUiUpdate = 0L
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloadedBytes += read

                        val now = System.currentTimeMillis()
                        if (now - lastUiUpdate > 300L) {
                            lastUiUpdate = now
                            val progress = if (totalBytes > 0) {
                                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                            } else {
                                0f
                            }
                            _downloadState.value = ModelDownloadState(
                                downloadingModelId = spec.id,
                                progress = progress,
                                downloadedMb = downloadedBytes / (1024 * 1024),
                                totalMb = if (totalBytes > 0) totalBytes / (1024 * 1024) else 0L
                            )
                        }
                    }
                }
            }
            check(totalBytes < 0 || downloadedBytes == totalBytes) { "模型文件未下载完整" }
            if (response.code == 206) {
                check(response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() == downloadedBytes) {
                    "文件尚未下载完成，请继续续传"
                }
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()

    }

    fun deleteModel(modelId: String): Boolean {
        if (downloadJob?.isCompleted == false) return false
        getPartFile(modelId).delete()
        val file = getModelFile(modelId)
        return if (file.exists()) file.delete() else false
    }
}
