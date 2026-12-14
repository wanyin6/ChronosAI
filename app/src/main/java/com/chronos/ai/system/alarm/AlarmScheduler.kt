package com.chronos.ai.system.alarm

import com.chronos.ai.data.local.entity.TaskEntity

/**
 * 系统级精确闹钟调度器契约
 * Phase 1 先由 NoOp 实现占位，保证 Tool Calling 闭环可独立运行；
 * Phase 3 替换为基于 AlarmManager + FullScreenAlarmActivity 的完整强提醒实现。
 */
interface AlarmScheduler {
    fun scheduleAlarm(task: TaskEntity): Boolean
    fun cancelAlarm(taskId: Long)
    suspend fun rescheduleAllPendingAlarms()
}

/**
 * Phase 1 占位实现（Phase 3 将替换为 SystemAlarmScheduler）
 */
class NoOpAlarmScheduler : AlarmScheduler {
    override fun scheduleAlarm(task: TaskEntity): Boolean = false
    override fun cancelAlarm(taskId: Long) = Unit
    override suspend fun rescheduleAllPendingAlarms() = Unit
}
