package com.chronos.ai

import android.app.Application
import com.chronos.ai.di.AppContainer
import com.chronos.ai.system.worker.DailyBriefingWorker
import com.chronos.ai.system.worker.DailyCourseSyncWorker
import com.chronos.ai.system.worker.DailyRolloverWorker
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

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

    private val maintenanceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        maintenanceScope.launch {
            runCatching { container.appPreferences.migrateLegacySecrets() }
        }
        // Warm the masked account label off the main thread. The credentials
        // themselves remain in Keystore-backed storage and are never exposed.
        container.schoolCredentialStore.refreshMaskedStudentIdAsync(maintenanceScope)
        DailyRolloverWorker.scheduleDailyWork(this)
        DailyCourseSyncWorker.scheduleDailySync(this)
        DailyBriefingWorker.scheduleNextBriefing(this)
    }
}
