package com.chronos.ai.system.alarm

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat

/**
 * 闹钟广播接收器：
 * 获取短时唤醒锁，发送高优先级 FullScreenIntent 通知，并直接拉起全屏锁屏提醒 Activity。
 */
class AlarmReceiver : BroadcastReceiver() {

    companion object {
        const val CHANNEL_ID = "chronos_strong_alarm_channel"
        const val NOTIFICATION_ID_BASE = 20_000
    }

    override fun onReceive(context: Context, intent: Intent) {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "ChronosAI:AlarmWakeLock"
        )
        wakeLock.acquire(15_000L)

        try {
            val taskId = intent.getLongExtra(SystemAlarmScheduler.EXTRA_TASK_ID, -1L)
            val title = intent.getStringExtra(SystemAlarmScheduler.EXTRA_TASK_TITLE) ?: "待办提醒"
            val desc = intent.getStringExtra(SystemAlarmScheduler.EXTRA_TASK_DESC) ?: ""
            val isStrong = intent.getBooleanExtra(SystemAlarmScheduler.EXTRA_IS_STRONG_ALARM, true)
            val deadline = intent.getLongExtra(SystemAlarmScheduler.EXTRA_DEADLINE, -1L)

            val notificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            ensureChannel(notificationManager)

            val activityIntent = Intent(context, FullScreenAlarmActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(SystemAlarmScheduler.EXTRA_TASK_ID, taskId)
                putExtra(SystemAlarmScheduler.EXTRA_TASK_TITLE, title)
                putExtra(SystemAlarmScheduler.EXTRA_TASK_DESC, desc)
                putExtra(SystemAlarmScheduler.EXTRA_IS_STRONG_ALARM, isStrong)
                putExtra(SystemAlarmScheduler.EXTRA_DEADLINE, deadline)
            }

            val notifId = if (taskId > 0) (NOTIFICATION_ID_BASE + taskId.toInt()) else NOTIFICATION_ID_BASE
            val fullScreenPendingIntent = PendingIntent.getActivity(
                context,
                notifId,
                activityIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(if (isStrong) "DDL 强提醒：$title" else "待办提醒：$title")
                .setContentText(desc.ifBlank { "点击查看详情或完成打卡" })
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setFullScreenIntent(fullScreenPendingIntent, true)
                .setContentIntent(fullScreenPendingIntent)
                .build()

            if (notificationManager.areNotificationsEnabled()) {
                runCatching { notificationManager.notify(notifId, notification) }
            }

            if (isStrong) {
                runCatching { context.startActivity(activityIntent) }
            }
        } finally {
            if (wakeLock.isHeld) {
                wakeLock.release()
            }
        }
    }

    private fun ensureChannel(manager: NotificationManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "DDL 与强提醒闹钟",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "用于任务截止日期和定时强提醒的全屏闹钟通知"
                enableVibration(true)
                setBypassDnd(true)
            }
            manager.createNotificationChannel(channel)
        }
    }
}
