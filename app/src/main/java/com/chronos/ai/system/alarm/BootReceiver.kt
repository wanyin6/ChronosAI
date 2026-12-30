package com.chronos.ai.system.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.chronos.ai.ChronosApp
import com.chronos.ai.system.worker.DailyBriefingWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 开机自启与系统时间变更广播接收器：
 * 自动恢复所有未触发的精确闹钟，并在开启 Root 保活时重新应用 Doze 白名单。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED, android.app.AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> Unit
            else -> return
        }
        val pendingResult = goAsync()
        val app = context.applicationContext as? ChronosApp ?: run {
            pendingResult.finish()
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            try {
                AlarmGuard.start(context)
                val container = app.container
                container.alarmScheduler.rescheduleAllPendingAlarms()
                DailyBriefingWorker.scheduleNextBriefing(context)
                val config = container.appPreferences.getConfig()
                if (config.rootKeepAliveEnabled) {
                    container.rootManager.applyKeepAliveOptimizations(context.packageName)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
