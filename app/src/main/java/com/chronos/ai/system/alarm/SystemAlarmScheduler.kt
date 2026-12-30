package com.chronos.ai.system.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.chronos.ai.MainActivity
import com.chronos.ai.data.local.dao.TaskDao
import com.chronos.ai.data.local.entity.TaskEntity

/**
 * 基于 Android AlarmManager 的系统级精确闹钟调度器
 */
class SystemAlarmScheduler(
    private val context: Context,
    private val taskDao: TaskDao
) : AlarmScheduler {

    private val alarmManager: AlarmManager =
        context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    companion object {
        const val EXTRA_TASK_ID = "extra_task_id"
        const val EXTRA_TASK_TITLE = "extra_task_title"
        const val EXTRA_TASK_DESC = "extra_task_desc"
        const val EXTRA_IS_STRONG_ALARM = "extra_is_strong_alarm"
        const val EXTRA_DEADLINE = "extra_deadline"
        private const val TEST_ALARM_REQUEST_CODE = 999_999
    }

    override fun scheduleAlarm(task: TaskEntity): Boolean {
        val triggerAt = task.alarmTime ?: return false
        if (triggerAt <= System.currentTimeMillis()) return false

        val intent = Intent(context, AlarmReceiver::class.java).apply {
            putExtra(EXTRA_TASK_ID, task.id)
            putExtra(EXTRA_TASK_TITLE, task.title)
            putExtra(EXTRA_TASK_DESC, task.description)
            putExtra(EXTRA_IS_STRONG_ALARM, task.isStrongAlarm)
            putExtra(EXTRA_DEADLINE, task.deadline ?: -1L)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            task.id.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return scheduleExactInternal(triggerAt, pendingIntent, task.isStrongAlarm)
    }

    /**
     * 预约一条延迟 N 秒触发的测试全屏强闹钟（设置页使用）
     */
    fun scheduleTestStrongAlarm(delaySeconds: Long = 5L): Boolean {
        val triggerAt = System.currentTimeMillis() + delaySeconds * 1000L
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            putExtra(EXTRA_TASK_ID, -1L)
            putExtra(EXTRA_TASK_TITLE, "Chronos AI 强提醒测试闹钟")
            putExtra(EXTRA_TASK_DESC, "如果你在锁屏或后台看到了这个全屏弹窗并听到响铃，说明强提醒通道工作正常！")
            putExtra(EXTRA_IS_STRONG_ALARM, true)
            putExtra(EXTRA_DEADLINE, triggerAt + 3600_000L)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            TEST_ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return scheduleExactInternal(triggerAt, pendingIntent, true)
    }

    override fun cancelAlarm(taskId: Long) {
        val intent = Intent(context, AlarmReceiver::class.java)
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            taskId.toInt(),
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pendingIntent != null) {
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
        }
    }

    override suspend fun rescheduleAllPendingAlarms() {
        val pendingTasks = taskDao.getPendingAlarmTasks(System.currentTimeMillis())
        pendingTasks.forEach { scheduleAlarm(it) }
    }

    private fun scheduleExactInternal(triggerAtMillis: Long, operation: PendingIntent, strong: Boolean): Boolean {
        return try {
            val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                alarmManager.canScheduleExactAlarms()
            } else {
                true
            }

            if (canExact && strong) {
                val showIntent = PendingIntent.getActivity(
                    context,
                    0,
                    Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                alarmManager.setAlarmClock(
                    AlarmManager.AlarmClockInfo(triggerAtMillis, showIntent),
                    operation
                )
            } else if (canExact) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, operation)
            } else {
                // 无精确闹钟权限时优雅降级，避免 SecurityException
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    operation
                )
            }
            true
        } catch (_: SecurityException) {
            // Permission can be revoked between canScheduleExactAlarms and setAlarmClock.
            runCatching {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, operation)
            }.isSuccess
        }
    }
}
