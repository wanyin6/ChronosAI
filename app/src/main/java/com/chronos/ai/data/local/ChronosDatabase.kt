package com.chronos.ai.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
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
import com.chronos.ai.school.LearningAssessment
import com.chronos.ai.school.LearningDao
import com.chronos.ai.school.LearningDayItem
import com.chronos.ai.school.LearningGoal
import com.chronos.ai.school.LearningMaterial
import com.chronos.ai.school.LearningMessage
import com.chronos.ai.school.LearningUnit

class ChronosTypeConverters {
    @TypeConverter fun fromTaskType(value: TaskType): String = value.name
    @TypeConverter fun toTaskType(value: String): TaskType = runCatching { TaskType.valueOf(value) }.getOrDefault(TaskType.ONE_OFF)
    @TypeConverter fun fromTaskStatus(value: TaskStatus): String = value.name
    @TypeConverter fun toTaskStatus(value: String): TaskStatus = runCatching { TaskStatus.valueOf(value) }.getOrDefault(TaskStatus.TODO)
    @TypeConverter fun fromTaskPriority(value: TaskPriority): String = value.name
    @TypeConverter fun toTaskPriority(value: String): TaskPriority = runCatching { TaskPriority.valueOf(value) }.getOrDefault(TaskPriority.NORMAL)
    @TypeConverter fun fromChatCardType(value: ChatCardType): String = value.name
    @TypeConverter fun toChatCardType(value: String): ChatCardType = runCatching { ChatCardType.valueOf(value) }.getOrDefault(ChatCardType.NONE)
}

@Database(entities = [CourseEntity::class, TaskEntity::class, ChatMessageEntity::class, LearningGoal::class, LearningMessage::class, LearningMaterial::class, LearningUnit::class, LearningDayItem::class, LearningAssessment::class], version = 5, exportSchema = false)
@TypeConverters(ChronosTypeConverters::class)
abstract class ChronosDatabase : RoomDatabase() {
    abstract fun courseDao(): CourseDao
    abstract fun taskDao(): TaskDao
    abstract fun chatMessageDao(): ChatMessageDao
    abstract fun learningDao(): LearningDao

    companion object {
        private const val DB_NAME = "chronos_ai.db"

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tasks ADD COLUMN durationMinutes INTEGER")
                db.execSQL("ALTER TABLE tasks ADD COLUMN priorityLocked INTEGER NOT NULL DEFAULT 0")
            }
        }
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE tasks ADD COLUMN planWork TEXT") }
        }
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS learning_goals (id TEXT NOT NULL, title TEXT NOT NULL, outcome TEXT NOT NULL, currentLevel TEXT NOT NULL, targetDate TEXT, priority INTEGER NOT NULL, status TEXT NOT NULL, preferencesJson TEXT NOT NULL, baselineJson TEXT NOT NULL, sourceState TEXT NOT NULL, sourceNote TEXT NOT NULL, estimateMinutes INTEGER NOT NULL, projectedRisk TEXT NOT NULL, planVersion INTEGER NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE TABLE IF NOT EXISTS learning_messages (id TEXT NOT NULL, goalId TEXT NOT NULL, turnIndex INTEGER NOT NULL, role TEXT NOT NULL, content TEXT NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(id), FOREIGN KEY(goalId) REFERENCES learning_goals(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE TABLE IF NOT EXISTS learning_materials (id TEXT NOT NULL, goalId TEXT NOT NULL, title TEXT NOT NULL, kind TEXT NOT NULL, workspacePath TEXT NOT NULL, extractedPath TEXT NOT NULL, sourceUrl TEXT NOT NULL, host TEXT NOT NULL, trustedHost INTEGER NOT NULL, mimeType TEXT NOT NULL, contentHash TEXT NOT NULL, characterCount INTEGER NOT NULL, chunkCount INTEGER NOT NULL, state TEXT NOT NULL, checkedAt INTEGER, importedAt INTEGER NOT NULL, note TEXT NOT NULL, PRIMARY KEY(id), FOREIGN KEY(goalId) REFERENCES learning_goals(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE TABLE IF NOT EXISTS learning_units (id TEXT NOT NULL, goalId TEXT NOT NULL, sequence INTEGER NOT NULL, title TEXT NOT NULL, outcome TEXT NOT NULL, masteryCriteria TEXT NOT NULL, prerequisitesJson TEXT NOT NULL, metric TEXT NOT NULL, targetCount INTEGER NOT NULL, estimateMinutes INTEGER NOT NULL, lessonJson TEXT NOT NULL, status TEXT NOT NULL, attempts INTEGER NOT NULL, consecutivePasses INTEGER NOT NULL, masteryScore INTEGER NOT NULL, intervalDays INTEGER NOT NULL, nextReviewDate TEXT, lastStudiedDate TEXT, lastFeedback TEXT NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(id), FOREIGN KEY(goalId) REFERENCES learning_goals(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE TABLE IF NOT EXISTS learning_day_items (id TEXT NOT NULL, goalId TEXT NOT NULL, unitId TEXT NOT NULL, dateIso TEXT NOT NULL, startMinute INTEGER, durationMinutes INTEGER NOT NULL, quantifiableTarget TEXT NOT NULL, targetCount INTEGER NOT NULL, kind TEXT NOT NULL, status TEXT NOT NULL, rationale TEXT NOT NULL, scheduleFingerprint TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(id), FOREIGN KEY(goalId) REFERENCES learning_goals(id) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(unitId) REFERENCES learning_units(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE TABLE IF NOT EXISTS learning_assessments (id TEXT NOT NULL, goalId TEXT NOT NULL, unitId TEXT NOT NULL, dayItemId TEXT, recallAnswer TEXT NOT NULL, transferAnswer TEXT NOT NULL, score INTEGER NOT NULL, passed INTEGER NOT NULL, confidence INTEGER, feedback TEXT NOT NULL, evidenceJson TEXT NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(id), FOREIGN KEY(goalId) REFERENCES learning_goals(id) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(unitId) REFERENCES learning_units(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_goals_status ON learning_goals(status)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_goals_updatedAt ON learning_goals(updatedAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_goals_targetDate ON learning_goals(targetDate)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_learning_messages_goalId_turnIndex ON learning_messages(goalId, turnIndex)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_messages_createdAt ON learning_messages(createdAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_materials_goalId ON learning_materials(goalId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_materials_contentHash ON learning_materials(contentHash)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_materials_goalId_kind ON learning_materials(goalId, kind)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_learning_units_goalId_sequence ON learning_units(goalId, sequence)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_units_nextReviewDate ON learning_units(nextReviewDate)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_units_status ON learning_units(status)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_day_items_goalId_dateIso ON learning_day_items(goalId, dateIso)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_day_items_unitId_dateIso ON learning_day_items(unitId, dateIso)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_day_items_dateIso ON learning_day_items(dateIso)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_assessments_goalId_unitId_createdAt ON learning_assessments(goalId, unitId, createdAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_assessments_unitId ON learning_assessments(unitId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_assessments_dayItemId ON learning_assessments(dayItemId)")
            }
        }

        // v4 was used by two separate local experiments: an earlier school_records schema and the
        // first learning_* schema. Both upgrades are additive and keep whichever tables already exist.
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS learning_goals (id TEXT NOT NULL, title TEXT NOT NULL, outcome TEXT NOT NULL, currentLevel TEXT NOT NULL, targetDate TEXT, priority INTEGER NOT NULL, status TEXT NOT NULL, preferencesJson TEXT NOT NULL, baselineJson TEXT NOT NULL, sourceState TEXT NOT NULL, sourceNote TEXT NOT NULL, estimateMinutes INTEGER NOT NULL, projectedRisk TEXT NOT NULL, planVersion INTEGER NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE TABLE IF NOT EXISTS learning_messages (id TEXT NOT NULL, goalId TEXT NOT NULL, turnIndex INTEGER NOT NULL, role TEXT NOT NULL, content TEXT NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(id), FOREIGN KEY(goalId) REFERENCES learning_goals(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE TABLE IF NOT EXISTS learning_materials (id TEXT NOT NULL, goalId TEXT NOT NULL, title TEXT NOT NULL, kind TEXT NOT NULL, workspacePath TEXT NOT NULL, extractedPath TEXT NOT NULL, sourceUrl TEXT NOT NULL, host TEXT NOT NULL, trustedHost INTEGER NOT NULL, mimeType TEXT NOT NULL, contentHash TEXT NOT NULL, characterCount INTEGER NOT NULL, chunkCount INTEGER NOT NULL, state TEXT NOT NULL, checkedAt INTEGER, importedAt INTEGER NOT NULL, note TEXT NOT NULL, PRIMARY KEY(id), FOREIGN KEY(goalId) REFERENCES learning_goals(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE TABLE IF NOT EXISTS learning_units (id TEXT NOT NULL, goalId TEXT NOT NULL, sequence INTEGER NOT NULL, title TEXT NOT NULL, outcome TEXT NOT NULL, masteryCriteria TEXT NOT NULL, prerequisitesJson TEXT NOT NULL, metric TEXT NOT NULL, targetCount INTEGER NOT NULL, estimateMinutes INTEGER NOT NULL, lessonJson TEXT NOT NULL, status TEXT NOT NULL, attempts INTEGER NOT NULL, consecutivePasses INTEGER NOT NULL, masteryScore INTEGER NOT NULL, intervalDays INTEGER NOT NULL, nextReviewDate TEXT, lastStudiedDate TEXT, lastFeedback TEXT NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(id), FOREIGN KEY(goalId) REFERENCES learning_goals(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE TABLE IF NOT EXISTS learning_day_items (id TEXT NOT NULL, goalId TEXT NOT NULL, unitId TEXT NOT NULL, dateIso TEXT NOT NULL, startMinute INTEGER, durationMinutes INTEGER NOT NULL, quantifiableTarget TEXT NOT NULL, targetCount INTEGER NOT NULL, kind TEXT NOT NULL, status TEXT NOT NULL, rationale TEXT NOT NULL, scheduleFingerprint TEXT NOT NULL, completedCount INTEGER DEFAULT NULL, reviewedAt INTEGER DEFAULT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(id), FOREIGN KEY(goalId) REFERENCES learning_goals(id) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(unitId) REFERENCES learning_units(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE TABLE IF NOT EXISTS learning_assessments (id TEXT NOT NULL, goalId TEXT NOT NULL, unitId TEXT NOT NULL, dayItemId TEXT, recallAnswer TEXT NOT NULL, transferAnswer TEXT NOT NULL, score INTEGER NOT NULL, passed INTEGER NOT NULL, confidence INTEGER, feedback TEXT NOT NULL, evidenceJson TEXT NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(id), FOREIGN KEY(goalId) REFERENCES learning_goals(id) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(unitId) REFERENCES learning_units(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_goals_status ON learning_goals(status)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_goals_updatedAt ON learning_goals(updatedAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_goals_targetDate ON learning_goals(targetDate)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_learning_messages_goalId_turnIndex ON learning_messages(goalId, turnIndex)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_messages_createdAt ON learning_messages(createdAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_materials_goalId ON learning_materials(goalId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_materials_contentHash ON learning_materials(contentHash)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_materials_goalId_kind ON learning_materials(goalId, kind)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_learning_units_goalId_sequence ON learning_units(goalId, sequence)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_units_nextReviewDate ON learning_units(nextReviewDate)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_units_status ON learning_units(status)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_day_items_goalId_dateIso ON learning_day_items(goalId, dateIso)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_day_items_unitId_dateIso ON learning_day_items(unitId, dateIso)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_day_items_dateIso ON learning_day_items(dateIso)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_assessments_goalId_unitId_createdAt ON learning_assessments(goalId, unitId, createdAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_assessments_unitId ON learning_assessments(unitId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_learning_assessments_dayItemId ON learning_assessments(dayItemId)")
            }
        }

        fun create(context: Context): ChronosDatabase = Room.databaseBuilder(context.applicationContext, ChronosDatabase::class.java, DB_NAME)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
            .build()
    }
}
