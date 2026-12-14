package com.chronos.ai.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.chronos.ai.data.local.entity.CourseEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CourseDao {
    @androidx.room.Transaction
    suspend fun replaceCourses(courses: List<CourseEntity>): List<Long> {
        clearAll()
        return insertAll(courses)
    }


    @Query("SELECT * FROM courses ORDER BY dayOfWeek ASC, startTime ASC")
    fun observeAllCourses(): Flow<List<CourseEntity>>

    @Query("SELECT * FROM courses ORDER BY dayOfWeek ASC, startTime ASC")
    suspend fun getAllCourses(): List<CourseEntity>

    @Query(
        """
        SELECT * FROM courses
        WHERE dayOfWeek = :dayOfWeek AND startWeek <= :week AND endWeek >= :week
        ORDER BY startTime ASC
        """
    )
    suspend fun getCoursesForDayAndWeek(dayOfWeek: Int, week: Int): List<CourseEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(courses: List<CourseEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(course: CourseEntity): Long

    @Query("DELETE FROM courses WHERE id = :id")
    suspend fun deleteById(id: Long): Int

    @Query("DELETE FROM courses")
    suspend fun clearAll()
}
