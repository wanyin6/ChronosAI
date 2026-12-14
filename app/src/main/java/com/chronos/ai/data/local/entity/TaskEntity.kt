package com.chronos.ai.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * 待办任务类型：
 * - HABIT：日常打卡（如每天背 30 个单词），未完成则次日作废为 MISSED，不叠加制造焦虑
 * - PROJECT：项目拆解（如演讲稿准备），未完成则由 AI 平滑重排到后续空闲时段
 * - ONE_OFF：一次性任务（如交表格、取快递）
 */
@Serializable
enum class TaskType {
    HABIT,
    PROJECT,
    ONE_OFF
}

/**
 * 任务完成状态
 */
@Serializable
enum class TaskStatus {
    TODO,
    DONE,
    MISSED
}

/**
 * 任务优先级
 * - REDLINE：距离 DDL 不足 24~48 小时的红线任务，禁止顺延并触发强闹钟
 */
@Serializable
enum class TaskPriority(val weight: Int) {
    LOW(1),
    NORMAL(2),
    HIGH(3),
    REDLINE(4)
}

/**
 * 待办任务实体 (tasks)
 */
@Serializable
@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val title: String,
    val description: String = "",
    val taskType: TaskType = TaskType.ONE_OFF,
    val scheduledDate: String,           // 计划执行日期 "YYYY-MM-DD"
    val scheduledTime: String? = null,   // 可选计划时间 "HH:mm"，用于时间轴排序
    val deadline: Long? = null,          // 最终截止时间戳 (epochMillis)，可空
    val status: TaskStatus = TaskStatus.TODO,
    val priority: TaskPriority = TaskPriority.NORMAL,
    val alarmTime: Long? = null,         // 绑定的系统级闹钟时间戳 (epochMillis)，可空
    val isStrongAlarm: Boolean = false,  // 是否触发全屏锁屏强提醒闹钟
    val projectGroup: String? = null,    // 所属大项目名称/标识，便于 AI 联合重排
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val durationMinutes: Int? = null,
    @androidx.room.ColumnInfo(defaultValue = "0")
    val priorityLocked: Boolean = false,
    val planWork: String? = null
)
