package com.chronos.ai.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * 课程表实体 (courses)
 * 用于记录高校课程安排，供 AI 排期时自动避开上课时间，并在今日/周课表中展示。
 */
@Serializable
@Entity(tableName = "courses")
data class CourseEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val courseName: String,
    val dayOfWeek: Int,          // 1 (周一) ~ 7 (周日)
    val startTime: String,       // "HH:mm"，例如 "08:00"
    val endTime: String,         // "HH:mm"，例如 "09:40"
    val location: String = "",   // 上课地点，如 "教三-201"
    val startWeek: Int = 1,      // 起始周次
    val endWeek: Int = 20,       // 结束周次
    val weekType: Int = 0        // 0 = 全周, 1 = 单周, 2 = 双周
) {
    /**
     * 判断该课程在指定教学周是否需要上课
     */
    fun isActiveInWeek(week: Int): Boolean {
        if (week < startWeek || week > endWeek) return false
        return when (weekType) {
            1 -> week % 2 == 1
            2 -> week % 2 == 0
            else -> true
        }
    }
}
