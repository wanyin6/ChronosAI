package com.chronos.ai.system.worker

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.chronos.ai.ChronosApp
import kotlinx.coroutines.CancellationException
import java.time.Duration
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

/**
 * 每日定时后台同步教务课表 Worker（每天早上 07:00 左右执行，需联网）
 */
class DailyCourseSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? ChronosApp ?: return Result.failure()
        val config = try {
            app.container.appPreferences.getConfig()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
        if (!config.autoSyncCoursesEnabled) return Result.success()
        if (config.schoolCookie.isBlank()) {
            val hasSaved = try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    app.container.schoolCredentialStore.hasSavedCredentials()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return Result.success()
            }
            if (!hasSaved) return Result.success()
        }
        val sync = try {
            app.container.courseSyncEngine.syncCoursesNow(isAuto = true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
        if (sync.isSuccess) return Result.success()
        val message = sync.exceptionOrNull()?.message.orEmpty()
        val permanent = listOf("验证码", "密码", "账号", "HTTPS", "主机", "未配置").any { it in message }
        return if (!permanent && runAttemptCount < 2) Result.retry() else Result.success()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "chronos_daily_course_sync"

        fun cancelDailySync(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
        }

        fun scheduleDailySync(context: Context) {
            val now = LocalDateTime.now()
            var nextRun = now.toLocalDate().atTime(7, 0)
            if (!nextRun.isAfter(now)) {
                nextRun = nextRun.plusDays(1)
            }
            val initialDelayMinutes = Duration.between(now, nextRun).toMinutes().coerceAtLeast(15L)

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<DailyCourseSyncWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(initialDelayMinutes, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
