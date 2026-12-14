package com.chronos.ai

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.chronos.ai.ai.ChatAttachment
import com.chronos.ai.di.AppContainer
import com.chronos.ai.di.SharedIncomingPayload
import com.chronos.ai.ui.navigation.ChronosMainScreen
import com.chronos.ai.ui.theme.ChronosTheme
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 授权与否均不影响主流程，强闹钟仍可通过 FullScreenIntent 降级 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val container = (application as ChronosApp).container
        com.chronos.ai.system.alarm.AlarmGuard.start(this)
        handleShareIntent(intent, container)

        // 每日首次打开 APP 时自动扫描昨日未完成任务并执行智能流转，并兜底恢复未来精确闹钟
        lifecycleScope.launch {
            container.alarmScheduler.rescheduleAllPendingAlarms()
            container.rolloverEngine.runDailyRolloverIfNeeded(force = false)
        }

        setContent {
            ChronosTheme {
                ChronosMainScreen(container = container, requestNotifications = ::requestNotificationPermissionIfNeeded)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val container = (application as ChronosApp).container
        handleShareIntent(intent, container)
    }

    private fun handleShareIntent(intent: Intent?, container: AppContainer) {
        if (intent?.action != Intent.ACTION_SEND) return
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf { it.isNotBlank() }
        val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }

        intent.action = ""
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val attachment = streamUri?.takeIf { it.scheme == "content" }?.let { uri ->
                runCatching {
                    val mime = contentResolver.getType(uri).orEmpty().ifBlank { "application/octet-stream" }
                    var displayName = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                    runCatching {
                        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { cursor ->
                                if (cursor.moveToFirst()) {
                                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                    if (idx >= 0) {
                                        cursor.getString(idx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                                    }
                                }
                            }
                    }
                    val isImg = mime.startsWith("image/", ignoreCase = true)
                    val extFromName = displayName?.substringAfterLast('.', "")?.takeIf { it.isNotBlank() && it.length <= 8 && it.all(Char::isLetterOrDigit) }
                    val ext = extFromName ?: when {
                        mime.contains("png", ignoreCase = true) -> "png"
                        mime.contains("webp", ignoreCase = true) -> "webp"
                        isImg -> "jpg"
                        mime.contains("pdf", ignoreCase = true) -> "pdf"
                        mime.contains("spreadsheetml", ignoreCase = true) -> "xlsx"
                        mime.contains("wordprocessingml", ignoreCase = true) -> "docx"
                        mime.contains("presentationml", ignoreCase = true) -> "pptx"
                        mime.startsWith("text/", ignoreCase = true) -> "txt"
                        else -> "bin"
                    }
                    val finalName = displayName ?: if (isImg) "外部分享图片.$ext" else "外部分享文件.$ext"
                    val dir = File(cacheDir, "shared_incoming").apply { mkdirs() }
                    val destFile = File(dir, "share_${System.currentTimeMillis()}.$ext")
                    contentResolver.openInputStream(uri)?.use { input ->
                        destFile.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (destFile.exists() && destFile.length() > 0L) {
                        ChatAttachment(
                            uriString = Uri.fromFile(destFile).toString(),
                            displayName = finalName,
                            mimeType = mime,
                            isImage = isImg
                        )
                    } else null
                }.getOrNull()
            }
    
            if (sharedText != null || attachment != null) {
                container.postIncomingShare(
                    SharedIncomingPayload(
                        id = System.currentTimeMillis(),
                        text = sharedText,
                        attachment = attachment
                    )
                )
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
