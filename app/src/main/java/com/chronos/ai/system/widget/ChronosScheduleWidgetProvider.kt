package com.chronos.ai.system.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.chronos.ai.ChronosApp
import com.chronos.ai.MainActivity
import com.chronos.ai.R
import com.chronos.ai.data.local.entity.TaskPriority
import com.chronos.ai.data.local.entity.TaskStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime

class ChronosScheduleWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ChronosScheduleWidgetProvider::class.java))
            if (ids.isNotEmpty()) {
                onUpdate(context, manager, ids)
            }
        }
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val views = buildRemoteViews(context)
                for (widgetId in appWidgetIds) {
                    appWidgetManager.updateAppWidget(widgetId, views)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun buildRemoteViews(context: Context): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_chronos_today)
        val app = context.applicationContext as? ChronosApp
        val today = LocalDate.now()
        val now = LocalTime.now()
        val dowLabel = when (today.dayOfWeek) {
            DayOfWeek.MONDAY -> "周一"
            DayOfWeek.TUESDAY -> "周二"
            DayOfWeek.WEDNESDAY -> "周三"
            DayOfWeek.THURSDAY -> "周四"
            DayOfWeek.FRIDAY -> "周五"
            DayOfWeek.SATURDAY -> "周六"
            DayOfWeek.SUNDAY -> "周日"
        }

        if (app != null) {
            val snapshot = runCatching {
                app.container.scheduleRepository
                    .getScheduleAndTasksInRange(today.toString(), today.toString())
                    .firstOrNull()
            }.getOrNull()

            val weekNum = snapshot?.weekNumber ?: 1
            views.setTextViewText(R.id.widget_header_title, "${today.monthValue}/${today.dayOfMonth} $dowLabel · 第${weekNum}周")

            val tasks = snapshot?.tasks.orEmpty()
            val doneCount = tasks.count { it.status == TaskStatus.DONE }
            views.setTextViewText(R.id.widget_progress_badge, "待办 $doneCount/${tasks.size}")

            val courses = snapshot?.courses.orEmpty()
            val ongoing = courses.firstOrNull { c ->
                val s = runCatching { LocalTime.parse(c.startTime) }.getOrNull()
                val e = runCatching { LocalTime.parse(c.endTime) }.getOrNull()
                s != null && e != null && !now.isBefore(s) && now.isBefore(e)
            }
            val nextCourse = courses.firstOrNull { c ->
                val s = runCatching { LocalTime.parse(c.startTime) }.getOrNull()
                s != null && s.isAfter(now)
            }

            when {
                ongoing != null -> {
                    views.setTextViewText(
                        R.id.widget_course_status,
                        "上课中：${ongoing.courseName} (${ongoing.startTime}-${ongoing.endTime})"
                    )
                    views.setTextViewText(
                        R.id.widget_course_location,
                        ongoing.location.ifBlank { "地点未填" }
                    )
                    views.setViewVisibility(R.id.widget_course_location, View.VISIBLE)
                }
                nextCourse != null -> {
                    val start = LocalTime.parse(nextCourse.startTime)
                    val mins = Duration.between(now, start).toMinutes().coerceAtLeast(1)
                    val cd = if (mins < 60) "${mins}分后" else "${mins / 60}h${mins % 60}m后"
                    views.setTextViewText(
                        R.id.widget_course_status,
                        "下节($cd)：${nextCourse.courseName} ${nextCourse.startTime}"
                    )
                    views.setTextViewText(
                        R.id.widget_course_location,
                        nextCourse.location.ifBlank { "地点未填" }
                    )
                    views.setViewVisibility(R.id.widget_course_location, View.VISIBLE)
                }
                courses.isNotEmpty() -> {
                    views.setTextViewText(R.id.widget_course_status, "今日 ${courses.size} 节课已全部上完 🎉")
                    views.setViewVisibility(R.id.widget_course_location, View.GONE)
                }
                else -> {
                    views.setTextViewText(R.id.widget_course_status, "今日无课 · 自由支配")
                    views.setViewVisibility(R.id.widget_course_location, View.GONE)
                }
            }

            val todoTasks = tasks.filter { it.status == TaskStatus.TODO }
                .sortedWith(
                    compareBy<com.chronos.ai.data.local.entity.TaskEntity>(
                        { if (it.priority == TaskPriority.REDLINE) 0 else 1 },
                        { it.scheduledTime ?: "23:59" }
                    )
                )
            if (todoTasks.isEmpty()) {
                views.setTextViewText(R.id.widget_task_line_1, "• 今日待办已全部完成 ✨")
                views.setViewVisibility(R.id.widget_task_line_2, View.GONE)
            } else {
                val t1 = todoTasks[0]
                val t1Prefix = if (t1.priority == TaskPriority.REDLINE) "🔴" else "•"
                val t1Time = t1.scheduledTime?.takeIf { it.isNotBlank() } ?: "随时"
                views.setTextViewText(R.id.widget_task_line_1, "$t1Prefix [$t1Time] ${t1.title}")
                if (todoTasks.size > 1) {
                    val t2 = todoTasks[1]
                    val t2Prefix = if (t2.priority == TaskPriority.REDLINE) "🔴" else "•"
                    val t2Time = t2.scheduledTime?.takeIf { it.isNotBlank() } ?: "随时"
                    val suffix = if (todoTasks.size > 2) " (+${todoTasks.size - 2})" else ""
                    views.setTextViewText(R.id.widget_task_line_2, "$t2Prefix [$t2Time] ${t2.title}$suffix")
                    views.setViewVisibility(R.id.widget_task_line_2, View.VISIBLE)
                } else {
                    views.setViewVisibility(R.id.widget_task_line_2, View.GONE)
                }
            }
        }

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            1001,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.widget_root, openPending)

        val refreshIntent = Intent(context, ChronosScheduleWidgetProvider::class.java).apply {
            action = ACTION_REFRESH
        }
        val refreshPending = PendingIntent.getBroadcast(
            context,
            1002,
            refreshIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.widget_refresh_btn, refreshPending)

        return views
    }

    companion object {
        const val ACTION_REFRESH = "com.chronos.ai.action.REFRESH_SCHEDULE_WIDGET"

        fun requestUpdate(context: Context) {
            val intent = Intent(context, ChronosScheduleWidgetProvider::class.java).apply {
                action = ACTION_REFRESH
            }
            context.sendBroadcast(intent)
        }
    }
}
