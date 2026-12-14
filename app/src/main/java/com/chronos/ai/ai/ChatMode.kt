package com.chronos.ai.ai

/**
 * 聊天助手工作模式：
 * - SCHEDULE：智能排期模式（可查询并写入/修改/删除本地待办与闹钟）
 * - ACTIVITY_CHECK：活动评估模式（严格只读，仅根据课表与固定日程判断是否能参加，不写入任何任务）
 */
enum class ChatMode {
    SCHEDULE,
    ACTIVITY_CHECK
}
