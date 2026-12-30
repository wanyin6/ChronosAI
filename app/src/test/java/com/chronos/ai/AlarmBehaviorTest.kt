package com.chronos.ai

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.chronos.ai.data.local.entity.TaskEntity
import com.chronos.ai.di.AppContainer
import com.chronos.ai.system.alarm.AlarmReceiver
import com.chronos.ai.system.alarm.FullScreenAlarmActivity
import com.chronos.ai.system.alarm.SystemAlarmScheduler
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AlarmBehaviorTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun notify(strong: Boolean): Notification {
        val manager = app.getSystemService(NotificationManager::class.java)
        shadowOf(manager).setNotificationsEnabled(true)
        AlarmReceiver().onReceive(app, Intent().apply {
            putExtra(SystemAlarmScheduler.EXTRA_IS_STRONG_ALARM, strong)
            putExtra(SystemAlarmScheduler.EXTRA_TASK_ID, 32L)
            putExtra(SystemAlarmScheduler.EXTRA_TASK_TITLE, "模拟私密任务")
            putExtra(SystemAlarmScheduler.EXTRA_TASK_DESC, "测试备注")
        })
        return requireNotNull(shadowOf(manager).getNotification(AlarmReceiver.NOTIFICATION_ID_BASE + 32)).also {
            assertEquals(Notification.VISIBILITY_PRIVATE, it.visibility)
            assertFalse(it.publicVersion.extras.getString(Notification.EXTRA_TITLE).orEmpty().contains("私密"))
            assertFalse(it.publicVersion.extras.getString(Notification.EXTRA_TEXT).orEmpty().contains("备注"))
        }
    }

    @Test fun normalNotificationDoesNotOpenAnAlarmOrRevealDetails() {
        val notification = notify(false)
        assertEquals(AlarmReceiver.REMINDER_CHANNEL_ID, notification.channelId)
        assertNull(notification.fullScreenIntent)
        assertEquals(MainActivity::class.java.name, shadowOf(notification.contentIntent).savedIntent.component?.className)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun strongNotificationAloneGetsFullscreenIntent() {
        val notification = notify(true)
        assertEquals(AlarmReceiver.CHANNEL_ID, notification.channelId)
        assertNotNull(notification.fullScreenIntent)
        assertEquals(FullScreenAlarmActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
    }

    @Test fun onlyStrongRemindersShowAlarmClockAndBothCancelWhenPermissionChanges() {
        val scheduler = AppContainer(app).alarmScheduler
        val manager = app.getSystemService(AlarmManager::class.java)
        val task = TaskEntity(id = 42, title = "测试", scheduledDate = "2026-10-02", alarmTime = System.currentTimeMillis() + 90_000)
        val baseline = shadowOf(manager).scheduledAlarms.size
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        assertTrue(scheduler.scheduleAlarm(task))
        assertNull(manager.nextAlarmClock)
        assertTrue(scheduler.scheduleAlarm(task.copy(isStrongAlarm = true)))
        assertNotNull(manager.nextAlarmClock)
        assertEquals(baseline + 1, shadowOf(manager).scheduledAlarms.size)
        scheduler.cancelAlarm(42)
        assertEquals(baseline, shadowOf(manager).scheduledAlarms.size)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        assertTrue(scheduler.scheduleAlarm(task))
        assertNull(manager.nextAlarmClock)
        scheduler.cancelAlarm(42)
        assertEquals(baseline, shadowOf(manager).scheduledAlarms.size)
    }
}
