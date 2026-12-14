package com.chronos.ai.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.chronos.ai.data.local.entity.TaskEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TaskDao {

    @Query(
        """
        SELECT * FROM tasks
        WHERE scheduledDate = :date
        ORDER BY
            CASE status WHEN 'TODO' THEN 0 WHEN 'DONE' THEN 1 ELSE 2 END ASC,
            CASE priority WHEN 'REDLINE' THEN 0 WHEN 'HIGH' THEN 1 WHEN 'NORMAL' THEN 2 ELSE 3 END ASC,
            CASE WHEN scheduledTime IS NULL THEN 1 ELSE 0 END ASC,
            scheduledTime ASC,
            id ASC
        """
    )
    fun observeTasksByDate(date: String): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks ORDER BY scheduledDate ASC, id ASC")
    fun observeAllTasks(): Flow<List<TaskEntity>>

    @Query("SELECT alarmTime FROM tasks WHERE status = 'TODO' AND alarmTime IS NOT NULL ORDER BY alarmTime")
    fun observeAlarmTimes(): Flow<List<Long>>

    @Query("UPDATE tasks SET status = 'DONE', updatedAt = :now WHERE id = :id AND status = 'TODO'")
    suspend fun completeIfPending(id: Long, now: Long): Int

    @Query("SELECT * FROM tasks ORDER BY id ASC")
    suspend fun getAllTasks(): List<TaskEntity>

    @Query("DELETE FROM tasks")
    suspend fun clearAll()

    @Query(
        """
        SELECT * FROM tasks
        WHERE scheduledDate BETWEEN :startDate AND :endDate
        ORDER BY scheduledDate ASC, scheduledTime ASC, id ASC
        """
    )
    suspend fun getTasksInRange(startDate: String, endDate: String): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE id IN (:ids)")
    suspend fun getTasksByIds(ids: List<Long>): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE id = :id")
    suspend fun getTaskById(id: Long): TaskEntity?

    /**
     * 查询所有昨日及之前仍处于 TODO 状态的未完成任务（用于智能流转扫描）
     */
    @Query("SELECT * FROM tasks WHERE scheduledDate < :todayDate AND status = 'TODO'")
    suspend fun getOverdueTodoTasks(todayDate: String): List<TaskEntity>

    /**
     * 查询所有带有未来闹钟且尚未完成的任务（用于开机自启恢复闹钟）
     */
    @Query("SELECT * FROM tasks WHERE alarmTime IS NOT NULL AND alarmTime > :nowMillis AND status = 'TODO'")
    suspend fun getPendingAlarmTasks(nowMillis: Long): List<TaskEntity>

    /**
     * 查询所有未完成且带有 DDL 的任务（用于红线检测）
     */
    @Query("SELECT * FROM tasks WHERE deadline IS NOT NULL AND status = 'TODO'")
    suspend fun getTodoTasksWithDeadline(): List<TaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(tasks: List<TaskEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(task: TaskEntity): Long

    @Update
    suspend fun update(task: TaskEntity)

    @Update
    suspend fun updateAll(tasks: List<TaskEntity>)

    @Query("DELETE FROM tasks WHERE id = :id")
    suspend fun deleteById(id: Long): Int
}
