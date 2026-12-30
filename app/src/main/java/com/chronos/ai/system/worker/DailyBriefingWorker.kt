package com.chronos.ai.system.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.chronos.ai.ChronosApp
import com.chronos.ai.MainActivity
import com.chronos.ai.data.local.entity.TaskStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * 每日「今日日程简报」本地定时通知 Worker：
 * 严格遵守防打扰规则（有课日第一节课下课后 / 无课日或周末配置的静默时间之后），
 * 推送当日剩余课程、待办任务与 48 小时内临近 DDL 汇总。
 */
class DailyBriefingWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? ChronosApp ?: return Result.failure()
        return try {
            val config = app.container.appPreferences.getConfig()
            if (!config.dailyBriefingEnabled) {
                return Result.success()
            }

            val today = LocalDate.now()
            val todayIso = today.toString()
            if (config.lastDailyBriefingDate == todayIso) {
                enqueueForDate(applicationContext, app, today.plusDays(1))
                return Result.success()
            }

            val nowMillis = System.currentTimeMillis()
            val earliestAllowed = app.container.scheduleRepository.getEarliestAllowedAlarmMillis(today)
            if (earliestAllowed != null && nowMillis < earliestAllowed) {
                // 尚未到今日允许响铃/推送时间，顺延至防打扰结束后 1 分钟执行
                val delayMs = (earliestAllowed - nowMillis + 60_000L).coerceAtLeast(60_000L)
                enqueueWithDelay(applicationContext, delayMs)
                return Result.success()
            }

            postBriefingNotification(applicationContext, app)
            app.container.appPreferences.setLastDailyBriefingDate(todayIso)
            enqueueForDate(applicationContext, app, today.plusDays(1))
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "chronos_daily_briefing"
        private const val CHANNEL_ID = "chronos_daily_briefing_channel"
        private const val NOTIFICATION_ID = 30_001

        fun scheduleNextBriefing(context: Context) {
            val app = context.applicationContext as? ChronosApp ?: return
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val config = app.container.appPreferences.getConfig()
                    if (!config.dailyBriefingEnabled) {
                        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
                        return@launch
                    }
                    val today = LocalDate.now()
                    val nowTime = LocalTime.now()
                    val targetDate = if (config.lastDailyBriefingDate == today.toString() || nowTime.hour >= 21) {
                        today.plusDays(1)
                    } else {
                        today
                    }
                    enqueueForDate(context, app, targetDate)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Scheduling is best-effort; a later worker run will retry.
                }
            }
        }

        fun cancelScheduledBriefing(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
        }

        /**
         * 立即发送一条今日简报通知（供设置页手动预览，不修改当日自动推送记录）
         */
        suspend fun sendBriefingNow(context: Context): String {
            val app = context.applicationContext as? ChronosApp ?: return "应用未初始化"
            return postBriefingNotification(context, app)
        }

        private suspend fun enqueueForDate(context: Context, app: ChronosApp, targetDate: LocalDate) {
            val nowMillis = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            val defaultMorningMillis = targetDate.atTime(LocalTime.of(8, 30))
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
            val earliestAllowed = app.container.scheduleRepository.getEarliestAllowedAlarmMillis(targetDate)
            val targetMillis = (earliestAllowed ?: defaultMorningMillis) + 60_000L
            val delayMillis = (targetMillis - nowMillis).coerceAtLeast(60_000L)
            enqueueWithDelay(context, delayMillis)
        }

        private fun enqueueWithDelay(context: Context, delayMillis: Long) {
            val request = OneTimeWorkRequestBuilder<DailyBriefingWorker>()
                .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }

        private suspend fun postBriefingNotification(context: Context, app: ChronosApp): String {
            val today = LocalDate.now()
            val todayIso = today.toString()
            val nowTime = LocalTime.now()
            val nowMillis = System.currentTimeMillis()

            val snapshot = app.container.scheduleRepository
                .getScheduleAndTasksInRange(todayIso, todayIso)
                .firstOrNull()

            val remainingCourses = snapshot?.courses.orEmpty().filter { course ->
                val end = runCatching { LocalTime.parse(course.endTime) }.getOrNull()
                end == null || end.isAfter(nowTime)
            }
            val todoTasks = snapshot?.tasks.orEmpty().filter { it.status == TaskStatus.TODO }
            val urgentDdls = app.container.scheduleRepository.getTodoTasksWithDeadline()
                .filter { task ->
                    val ddl = task.deadline ?: return@filter false
                    ddl <= nowMillis + 48 * 60 * 60 * 1000L
                }
                .sortedBy { it.deadline }

            val title = "今日日程简报 · 剩 ${remainingCourses.size} 节课 / ${todoTasks.size} 项待办"
            val summaryLines = mutableListOf<String>()

            if (remainingCourses.isNotEmpty()) {
                val coursePreview = remainingCourses.take(3).joinToString("、") {
                    "${it.startTime} ${it.courseName}"
                }
                val suffix = if (remainingCourses.size > 3) " 等${remainingCourses.size}节" else ""
                summaryLines.add("课程：$coursePreview$suffix")
            } else {
                summaryLines.add("课程：今日剩余无课")
            }

            if (todoTasks.isNotEmpty()) {
                val taskPreview = todoTasks.take(3).joinToString("、") { it.title }
                val suffix = if (todoTasks.size > 3) " 等${todoTasks.size}项" else ""
                summaryLines.add("待办：$taskPreview$suffix")
            } else {
                summaryLines.add("待办：今日待办已全部完成")
            }

            if (urgentDdls.isNotEmpty()) {
                val ddlPreview = urgentDdls.take(2).joinToString("、") { task ->
                    val diffHours = ((task.deadline ?: nowMillis) - nowMillis) / (1000 * 60 * 60)
                    val label = if (diffHours < 0) "已超期${abs(diffHours)}h" else "剩${diffHours}h"
                    "${task.title}($label)"
                }
                summaryLines.add("临近 DDL：$ddlPreview")
            }

            val bodyText = summaryLines.joinToString("\n")
            val shortText = summaryLines.firstOrNull().orEmpty()

            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            ensureChannel(manager)

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
                    .setContentTitle("今日日程简报")
                    .setContentText("解锁后查看日程")
                    .build())
                .setContentTitle(title)
                .setContentText(shortText)
                .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()

            manager.notify(NOTIFICATION_ID, notification)
            return "已发送今日日程简报通知"
        }

        private fun ensureChannel(manager: NotificationManager) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "每日日程简报",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "在防打扰时间结束后，汇总推送今日剩余课程、待办与临近 DDL"
            }
            manager.createNotificationChannel(channel)
        }
    }
}
