package com.chronos.ai.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import com.chronos.ai.data.local.dao.ChatMessageDao
import com.chronos.ai.data.local.dao.CourseDao
import com.chronos.ai.data.local.dao.TaskDao
import com.chronos.ai.data.local.entity.ChatCardType
import com.chronos.ai.data.local.entity.ChatMessageEntity
import com.chronos.ai.data.local.entity.CourseEntity
import com.chronos.ai.data.local.entity.TaskEntity
import com.chronos.ai.data.local.entity.TaskPriority
import com.chronos.ai.data.local.entity.TaskStatus
import com.chronos.ai.data.local.entity.TaskType

/**
 * 容错型 Room 枚举转换器：遇到非法或历史遗留字符串时回退默认值，防止反序列化崩溃。
 */
class ChronosTypeConverters {
    @TypeConverter
    fun fromTaskType(value: TaskType): String = value.name

    @TypeConverter
    fun toTaskType(value: String): TaskType =
        runCatching { TaskType.valueOf(value) }.getOrDefault(TaskType.ONE_OFF)

    @TypeConverter
    fun fromTaskStatus(value: TaskStatus): String = value.name

    @TypeConverter
    fun toTaskStatus(value: String): TaskStatus =
        runCatching { TaskStatus.valueOf(value) }.getOrDefault(TaskStatus.TODO)

    @TypeConverter
    fun fromTaskPriority(value: TaskPriority): String = value.name

    @TypeConverter
    fun toTaskPriority(value: String): TaskPriority =
        runCatching { TaskPriority.valueOf(value) }.getOrDefault(TaskPriority.NORMAL)

    @TypeConverter
    fun fromChatCardType(value: ChatCardType): String = value.name

    @TypeConverter
    fun toChatCardType(value: String): ChatCardType =
        runCatching { ChatCardType.valueOf(value) }.getOrDefault(ChatCardType.NONE)
}

@Database(
    entities = [
        CourseEntity::class,
        TaskEntity::class,
        ChatMessageEntity::class
    ],
    version = 3,
    exportSchema = false
)
@TypeConverters(ChronosTypeConverters::class)
abstract class ChronosDatabase : RoomDatabase() {

    abstract fun courseDao(): CourseDao
    abstract fun taskDao(): TaskDao
    abstract fun chatMessageDao(): ChatMessageDao

    companion object {
        private const val DB_NAME = "chronos_ai.db"

        fun create(context: Context): ChronosDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                ChronosDatabase::class.java,
                DB_NAME
            )
                .addMigrations(object : androidx.room.migration.Migration(1, 2) {
                    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("ALTER TABLE tasks ADD COLUMN durationMinutes INTEGER")
                        db.execSQL("ALTER TABLE tasks ADD COLUMN priorityLocked INTEGER NOT NULL DEFAULT 0")
                    }
                })
                .addMigrations(object : androidx.room.migration.Migration(2, 3) {
                    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("ALTER TABLE tasks ADD COLUMN planWork TEXT")
                    }
                })
                .build()
        }
    }
}
