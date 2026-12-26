package com.chronos.ai.system.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.chronos.ai.ChronosApp
import kotlinx.coroutines.CancellationException
import java.time.Duration
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

/**
 * 每日定时后台流转 Worker（每天凌晨 00:30 左右执行）
 */
class DailyRolloverWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? ChronosApp ?: return Result.failure()
        return try {
            app.container.rolloverEngine.runDailyRolloverIfNeeded(force = false)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "chronos_daily_rollover"

        fun scheduleDailyWork(context: Context) {
            val now = LocalDateTime.now()
            val nextRun = now.toLocalDate().plusDays(1).atTime(0, 30)
            val initialDelayMinutes = Duration.between(now, nextRun).toMinutes().coerceAtLeast(15L)

            val request = PeriodicWorkRequestBuilder<DailyRolloverWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(initialDelayMinutes, TimeUnit.MINUTES)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
