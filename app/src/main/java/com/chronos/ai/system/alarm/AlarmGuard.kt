package com.chronos.ai.system.alarm

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.chronos.ai.ChronosApp
import com.chronos.ai.MainActivity
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import java.text.DateFormat
import java.util.Date

class AlarmGuard : Service() {
    companion object {
        fun prefs(c: Context) = c.getSharedPreferences("alarm_guard", Context.MODE_PRIVATE)
        fun start(c: Context) {
            if (prefs(c).getBoolean("enabled", true)) {
                runCatching { c.startForegroundService(Intent(c, AlarmGuard::class.java)) }
                    .onFailure { android.util.Log.w("AlarmGuard", "系统限制启动前台服务", it) }
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!prefs(this).getBoolean("enabled", true)) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)!!
        val channel = "alarm_guard"
        manager.createNotificationChannel(NotificationChannel(channel, "闹钟守护", NotificationManager.IMPORTANCE_LOW))
        val builder = Notification.Builder(this, channel)
            .setContentTitle("Chronos · 闹钟守护")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setOnlyAlertOnce(true).setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        startForeground(719, builder.setContentText("正在检查提醒").build())
        scope.launch {
            (application as ChronosApp).container.database.taskDao().observeAlarmTimes().distinctUntilChanged().collectLatest { times ->
                while (isActive) {
                    val now = System.currentTimeMillis()
                    val next = times.firstOrNull { it > now }
                    val label = next?.let { "下次提醒 " + DateFormat.getDateTimeInstance(2, 3).format(Date(it)) } ?: "暂无待响铃提醒"
                    manager.notify(719, builder.setContentText(label).build())
                    if (next == null) break
                    delay((next - now).coerceAtMost(3600000L))
                }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

@Composable
fun AlarmSettings() {
    val c = LocalContext.current
    val pkg = Uri.parse("package:" + c.packageName)
    val prefs = AlarmGuard.prefs(c)
    var enabled by remember { mutableStateOf(prefs.getBoolean("enabled", true)) }
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }
    Text("后台闹钟", style = MaterialTheme.typography.titleMedium)
    TextButton(onClick = {
        enabled = !enabled
        prefs.edit().putBoolean("enabled", enabled).apply()
        if (enabled) AlarmGuard.start(c) else c.stopService(Intent(c, AlarmGuard::class.java))
    }) { Text(if (enabled) "已启用常驻守护 · 点击关闭" else "开启常驻守护") }
    val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
    fun open(intent: Intent) {
        if (runCatching { c.startActivity(intent) }.isFailure) runCatching { c.startActivity(details) }
    }
    key(refresh) {
        val nm = c.getSystemService(NotificationManager::class.java)!!
        val battery = c.getSystemService(PowerManager::class.java)!!.isIgnoringBatteryOptimizations(c.packageName)
        TextButton(onClick = { open(if (battery) details else Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg)) }) {
            Text(if (battery) "电池优化已豁免" else "允许忽略电池优化")
        }
        TextButton(onClick = { open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)) }) {
            Text(if (nm.areNotificationsEnabled()) "通知已开启 · 检查锁屏显示" else "开启通知和锁屏显示")
        }
        if (Build.VERSION.SDK_INT >= 31) {
            val exact = c.getSystemService(AlarmManager::class.java)!!.canScheduleExactAlarms()
            TextButton(onClick = { open(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg)) }) {
                Text(if (exact) "精确闹钟已授权" else "授权精确闹钟")
            }
        }
        if (Build.VERSION.SDK_INT >= 34) {
            TextButton(onClick = { open(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg)) }) {
                Text(if (nm.canUseFullScreenIntent()) "全屏提醒已授权" else "允许全屏提醒")
            }
        }
    }
    TextButton(onClick = { open(details) }) { Text("应用详情 · 手动检查自启动、后台弹窗和锁屏权限") }
}
