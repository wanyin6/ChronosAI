package com.chronos.ai

import android.app.Application
import com.chronos.ai.di.AppContainer
import com.chronos.ai.system.worker.DailyBriefingWorker
import com.chronos.ai.system.worker.DailyCourseSyncWorker
import com.chronos.ai.system.worker.DailyRolloverWorker
import com.topjohnwu.superuser.Shell

/**
 * Chronos AI 应用入口
 */
class ChronosApp : Application() {

    companion object {
        init {
            Shell.enableVerboseLogging = BuildConfig.DEBUG
            Shell.setDefaultBuilder(
                Shell.Builder.create()
                    .setFlags(Shell.FLAG_REDIRECT_STDERR)
                    .setTimeout(10)
            )
        }
    }

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        DailyRolloverWorker.scheduleDailyWork(this)
        DailyCourseSyncWorker.scheduleDailySync(this)
        DailyBriefingWorker.scheduleNextBriefing(this)
    }
}
