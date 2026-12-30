package com.chronos.ai.system.alarm

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.chronos.ai.ChronosApp
import com.chronos.ai.ui.theme.ChronosTheme
import com.chronos.ai.ui.theme.RedlineColor
import kotlinx.coroutines.launch

/**
 * 锁屏亮屏全屏强提醒闹钟 Activity
 */
class FullScreenAlarmActivity : ComponentActivity() {

    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private var taskId: Long = -1L
    private val hideDetails = androidx.compose.runtime.mutableStateOf(true)
    private val keyguard get() = getSystemService(KeyguardManager::class.java)

    override fun onResume() {
        super.onResume()
        hideDetails.value = keyguard.isKeyguardLocked
    }

    override fun onPause() {
        hideDetails.value = true
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableLockScreenWake()

        taskId = intent.getLongExtra(SystemAlarmScheduler.EXTRA_TASK_ID, -1L)
        val title = intent.getStringExtra(SystemAlarmScheduler.EXTRA_TASK_TITLE) ?: "待办提醒"
        val desc = intent.getStringExtra(SystemAlarmScheduler.EXTRA_TASK_DESC) ?: ""

        startAlarmSoundAndVibration()

        val container = (application as ChronosApp).container

        setContent {
            ChronosTheme(darkTheme = true) {
                FullScreenAlarmContent(
                    title = if (hideDetails.value) "有一项任务需要处理" else title,
                    description = if (hideDetails.value) "解锁后查看内容或确认完成" else desc,
                    locked = hideDetails.value,
                    onMarkDone = mark@{
                        if (keyguard.isKeyguardLocked || hideDetails.value) {
                            keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                                override fun onDismissSucceeded() { hideDetails.value = keyguard.isKeyguardLocked }
                            })
                            return@mark
                        }
                        lifecycleScope.launch {
                            if (taskId > 0) {
                                container.scheduleRepository.completeFromAlarm(taskId)
                            }
                            stopAndFinish()
                        }
                    },
                    onSnooze10Min = {
                        lifecycleScope.launch {
                            val nextTrigger = System.currentTimeMillis() + 10 * 60 * 1000L
                            if (taskId > 0) {
                                container.scheduleRepository.setTaskAlarm(taskId, nextTrigger, true)
                            } else {
                                (container.alarmScheduler as? SystemAlarmScheduler)
                                    ?.scheduleTestStrongAlarm(10 * 60L)
                            }
                            stopAndFinish()
                        }
                    },
                    onDismiss = { stopAndFinish() }
                )
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recreate()
    }

    private fun enableLockScreenWake() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun startAlarmSoundAndVibration() {
        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ringtone = RingtoneManager.getRingtone(applicationContext, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    isLooping = true
                }
                play()
            }
        }

        runCatching {
            vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            val pattern = longArrayOf(0, 800, 400, 800)
            vibrator?.vibrate(VibrationEffect.createWaveform(pattern, 0))
        }
    }

    private fun stopAndFinish() {
        stopAlarmSoundAndVibration()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notifId = if (taskId > 0) (AlarmReceiver.NOTIFICATION_ID_BASE + taskId.toInt()) else AlarmReceiver.NOTIFICATION_ID_BASE
        nm.cancel(notifId)
        finish()
    }

    private fun stopAlarmSoundAndVibration() {
        runCatching { ringtone?.stop() }
        runCatching { vibrator?.cancel() }
    }

    override fun onDestroy() {
        stopAlarmSoundAndVibration()
        super.onDestroy()
    }
}

@Composable
private fun FullScreenAlarmContent(
    title: String,
    description: String,
    locked: Boolean,
    onMarkDone: () -> Unit,
    onSnooze10Min: () -> Unit,
    onDismiss: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF140D12))
            .padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Default.Alarm,
            contentDescription = null,
            tint = RedlineColor,
            modifier = Modifier.size(72.dp)
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = "DDL 强提醒闹钟",
            style = MaterialTheme.typography.labelLarge,
            color = RedlineColor,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            textAlign = TextAlign.Center
        )
        if (description.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.78f),
                textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(48.dp))
        Button(
            onClick = onMarkDone,
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
        ) {
            Icon(Icons.Default.Check, contentDescription = null)
            Spacer(Modifier.size(8.dp))
            Text(if (locked) "解锁查看任务" else "已完成（打卡并关闭）", fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = onSnooze10Min,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
        ) {
            Icon(Icons.Default.Snooze, contentDescription = null)
            Spacer(Modifier.size(8.dp))
            Text("10 分钟后再提醒")
        }
        Spacer(Modifier.height(16.dp))
        TextButton(onClick = onDismiss) {
            Icon(Icons.Default.Close, contentDescription = null, tint = Color.White.copy(alpha = 0.7f))
            Spacer(Modifier.size(6.dp))
            Text("仅关闭闹钟", color = Color.White.copy(alpha = 0.7f))
        }
    }
}
