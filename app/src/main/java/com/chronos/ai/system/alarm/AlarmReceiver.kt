package com.chronos.ai.system.alarm

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.chronos.ai.MainActivity

/**
 * 闹钟广播接收器：
 * 普通提醒只发通知。仅用户选择的强提醒允许在锁屏时唤醒。
 */
class AlarmReceiver : BroadcastReceiver() {

    companion object {
        const val CHANNEL_ID = "chronos_strong_alarm_channel"
        const val REMINDER_CHANNEL_ID = "chronos_task_reminders"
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
            val isStrong = intent.getBooleanExtra(SystemAlarmScheduler.EXTRA_IS_STRONG_ALARM, false)
            val deadline = intent.getLongExtra(SystemAlarmScheduler.EXTRA_DEADLINE, -1L)

            val notificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            ensureChannel(notificationManager)

            val activityIntent = Intent(context, if (isStrong) FullScreenAlarmActivity::class.java else MainActivity::class.java).apply {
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
            val contentIntent = PendingIntent.getActivity(
                context,
                notifId,
                activityIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val channel = if (isStrong) CHANNEL_ID else REMINDER_CHANNEL_ID
            val publicNotification = NotificationCompat.Builder(context, channel)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(if (isStrong) "Chronos 强提醒" else "Chronos 待办提醒")
                .setContentText("解锁后查看任务详情")
                .build()
            val notification = NotificationCompat.Builder(context, channel)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(if (isStrong) "DDL 强提醒：$title" else "待办提醒：$title")
                .setContentText(desc.ifBlank { "点击查看详情或完成打卡" })
                .setPriority(if (isStrong) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(if (isStrong) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicNotification)
                .setAutoCancel(true)
                .apply { if (isStrong) setFullScreenIntent(contentIntent, true) }
                .setContentIntent(contentIntent)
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
        val channel = NotificationChannel(
            CHANNEL_ID,
            "DDL 与强提醒闹钟",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "用于任务截止日期和定时强提醒的全屏闹钟通知"
            enableVibration(true)
            lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
        }
        manager.createNotificationChannel(channel)
        manager.createNotificationChannel(NotificationChannel(
            REMINDER_CHANNEL_ID, "待办提醒", NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "普通待办的到期通知，不弹出全屏闹钟"
            lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
        })
    }
}
