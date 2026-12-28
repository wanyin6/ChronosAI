package com.chronos.ai.school

import androidx.room.*
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable enum class GoalStatus { DRAFT, CLARIFYING, RESEARCHING, READY, ACTIVE, PAUSED, COMPLETED, ARCHIVED }
@Serializable enum class UnitStatus { LOCKED, READY, IN_PROGRESS, NEEDS_REVIEW, MASTERED }
@Serializable enum class StudyItemStatus { PLANNED, IN_PROGRESS, COMPLETED, PARTIAL, SKIPPED, NEEDS_REPLAN, CANCELLED }
@Serializable enum class MaterialKind { UPLOAD, PUBLIC_WEB, USER_NOTE }
@Serializable enum class MaterialState { INDEXED, PARTIAL, NEEDS_PERMISSION, FAILED }

@Serializable
@Entity(tableName = "learning_goals", indices = [Index("status"), Index("updatedAt"), Index("targetDate")])
data class LearningGoal(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String = "", val outcome: String = "", val currentLevel: String = "",
    val targetDate: String? = null, val priority: Int = 2,
    val status: String = GoalStatus.DRAFT.name, val preferencesJson: String = "{}",
    val baselineJson: String = "{}", val sourceState: String = "NOT_RESEARCHED",
    val sourceNote: String = "", val estimateMinutes: Int = 0,
    val projectedRisk: String = "UNKNOWN", val planVersion: Int = 0,
    val createdAt: Long = System.currentTimeMillis(), val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(tableName = "learning_messages", indices = [Index(value = ["goalId", "turnIndex"], unique = true), Index("createdAt")], foreignKeys = [ForeignKey(entity = LearningGoal::class, parentColumns = ["id"], childColumns = ["goalId"], onDelete = ForeignKey.CASCADE)])
data class LearningMessage(
    @PrimaryKey val id: String = UUID.randomUUID().toString(), val goalId: String,
    val turnIndex: Int, val role: String, val content: String,
    val createdAt: Long = System.currentTimeMillis()
)

/** Source text is kept in private workspace files. Room only stores metadata and relative paths. */
@Serializable
@Entity(tableName = "learning_materials", indices = [Index("goalId"), Index("contentHash"), Index(value = ["goalId", "kind"])], foreignKeys = [ForeignKey(entity = LearningGoal::class, parentColumns = ["id"], childColumns = ["goalId"], onDelete = ForeignKey.CASCADE)])
data class LearningMaterial(
    @PrimaryKey val id: String = UUID.randomUUID().toString(), val goalId: String,
    val title: String, val kind: String, val workspacePath: String, val extractedPath: String,
    val sourceUrl: String = "",
    val host: String = "", val trustedHost: Boolean = false, val mimeType: String = "",
    val contentHash: String, val characterCount: Int = 0, val chunkCount: Int = 0,
    val state: String = MaterialState.INDEXED.name, val checkedAt: Long? = null,
    val importedAt: Long = System.currentTimeMillis(), val note: String = ""
)

@Serializable
@Entity(tableName = "learning_units", indices = [Index(value = ["goalId", "sequence"], unique = true), Index("nextReviewDate"), Index("status")], foreignKeys = [ForeignKey(entity = LearningGoal::class, parentColumns = ["id"], childColumns = ["goalId"], onDelete = ForeignKey.CASCADE)])
data class LearningUnit(
    @PrimaryKey val id: String, val goalId: String, val sequence: Int,
    val title: String, val outcome: String, val masteryCriteria: String,
    val prerequisitesJson: String = "[]", val metric: String = "", val targetCount: Int = 0,
    val estimateMinutes: Int, val lessonJson: String = "{}",
    val status: String = UnitStatus.LOCKED.name, val attempts: Int = 0,
    val consecutivePasses: Int = 0, val masteryScore: Int = 0, val intervalDays: Int = 0,
    val nextReviewDate: String? = null, val lastStudiedDate: String? = null,
    val lastFeedback: String = "", val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(tableName = "learning_day_items", indices = [Index(value = ["goalId", "dateIso"]), Index(value = ["unitId", "dateIso"]), Index("dateIso")], foreignKeys = [ForeignKey(entity = LearningGoal::class, parentColumns = ["id"], childColumns = ["goalId"], onDelete = ForeignKey.CASCADE), ForeignKey(entity = LearningUnit::class, parentColumns = ["id"], childColumns = ["unitId"], onDelete = ForeignKey.CASCADE)])
data class LearningDayItem(
    @PrimaryKey val id: String = UUID.randomUUID().toString(), val goalId: String, val unitId: String,
    val dateIso: String, val startMinute: Int? = null, val durationMinutes: Int,
    val quantifiableTarget: String = "", val targetCount: Int = 0, val kind: String = "NEW",
    val status: String = StudyItemStatus.PLANNED.name, val rationale: String = "",
    val scheduleFingerprint: String = "", val completedCount: Int? = null, val reviewedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(tableName = "learning_assessments", indices = [Index(value = ["goalId", "unitId", "createdAt"]), Index("unitId"), Index("dayItemId")], foreignKeys = [ForeignKey(entity = LearningGoal::class, parentColumns = ["id"], childColumns = ["goalId"], onDelete = ForeignKey.CASCADE), ForeignKey(entity = LearningUnit::class, parentColumns = ["id"], childColumns = ["unitId"], onDelete = ForeignKey.CASCADE)])
data class LearningAssessment(
    @PrimaryKey val id: String = UUID.randomUUID().toString(), val goalId: String, val unitId: String,
    val dayItemId: String? = null, val recallAnswer: String, val transferAnswer: String,
    val score: Int, val passed: Boolean, val confidence: Int? = null,
    val feedback: String, val evidenceJson: String = "[]", val createdAt: Long = System.currentTimeMillis()
)

@Dao
interface LearningDao {
    @Query("SELECT * FROM learning_goals WHERE status != 'ARCHIVED' ORDER BY priority DESC, updatedAt DESC") fun observeGoals(): Flow<List<LearningGoal>>
    @Query("SELECT * FROM learning_goals WHERE id = :id") suspend fun getGoal(id: String): LearningGoal?
    @Query("SELECT * FROM learning_goals") suspend fun allGoals(): List<LearningGoal>
    @Query("SELECT * FROM learning_messages ORDER BY createdAt") suspend fun allMessages(): List<LearningMessage>
    @Query("SELECT * FROM learning_materials ORDER BY importedAt") suspend fun allMaterials(): List<LearningMaterial>
    @Query("SELECT * FROM learning_units ORDER BY goalId, sequence") suspend fun allUnits(): List<LearningUnit>
    @Query("SELECT * FROM learning_day_items ORDER BY goalId, dateIso") suspend fun allDayItems(): List<LearningDayItem>
    @Query("SELECT * FROM learning_assessments ORDER BY createdAt") suspend fun allAssessments(): List<LearningAssessment>
    @Insert suspend fun putGoal(goal: LearningGoal)
    @Insert suspend fun putGoals(goals: List<LearningGoal>)
    @Update suspend fun updateGoal(goal: LearningGoal)
    @Query("DELETE FROM learning_goals WHERE id = :id") suspend fun deleteGoal(id: String)

    @Query("SELECT * FROM learning_messages WHERE goalId = :goalId ORDER BY turnIndex") fun observeMessages(goalId: String): Flow<List<LearningMessage>>
    @Query("SELECT * FROM learning_messages WHERE goalId = :goalId ORDER BY turnIndex") suspend fun messages(goalId: String): List<LearningMessage>
    @Query("SELECT COALESCE(MAX(turnIndex), -1) + 1 FROM learning_messages WHERE goalId = :goalId") suspend fun nextTurnIndex(goalId: String): Int
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putMessage(message: LearningMessage)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putMessages(messages: List<LearningMessage>)
    @Query("DELETE FROM learning_messages WHERE goalId = :goalId") suspend fun clearMessages(goalId: String)

    @Query("SELECT * FROM learning_materials WHERE goalId = :goalId ORDER BY importedAt") fun observeMaterials(goalId: String): Flow<List<LearningMaterial>>
    @Query("SELECT * FROM learning_materials WHERE goalId = :goalId ORDER BY importedAt") suspend fun materials(goalId: String): List<LearningMaterial>
    @Query("SELECT * FROM learning_materials WHERE id = :id") suspend fun getMaterial(id: String): LearningMaterial?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putMaterial(material: LearningMaterial)
    @Query("DELETE FROM learning_materials WHERE id = :id") suspend fun deleteMaterial(id: String)

    @Query("SELECT * FROM learning_units WHERE goalId = :goalId ORDER BY sequence") fun observeUnits(goalId: String): Flow<List<LearningUnit>>
    @Query("SELECT * FROM learning_units WHERE goalId = :goalId ORDER BY sequence") suspend fun units(goalId: String): List<LearningUnit>
    @Query("SELECT * FROM learning_units WHERE id = :id") suspend fun getUnit(id: String): LearningUnit?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertUnit(unit: LearningUnit)
    @Update suspend fun updateUnit(unit: LearningUnit)


    @Query("SELECT * FROM learning_day_items WHERE id = :itemId") suspend fun getDayItem(itemId: String): LearningDayItem?
    @Query("SELECT * FROM learning_day_items WHERE goalId = :goalId AND dateIso BETWEEN :fromDate AND :toDate ORDER BY dateIso, COALESCE(startMinute, 1440)") suspend fun dayItems(goalId: String, fromDate: String, toDate: String): List<LearningDayItem>
    @Query("SELECT * FROM learning_day_items WHERE goalId = :goalId AND dateIso = :dateIso ORDER BY COALESCE(startMinute, 1440)") suspend fun dayItemsForDate(goalId: String, dateIso: String): List<LearningDayItem>
    @Query("SELECT * FROM learning_day_items WHERE goalId = :goalId AND (dateIso = :dateIso OR (dateIso < :dateIso AND status IN ('PLANNED', 'IN_PROGRESS', 'PARTIAL', 'NEEDS_REPLAN'))) ORDER BY dateIso, COALESCE(startMinute, 1440)") fun observeItemsUpTo(goalId: String, dateIso: String): Flow<List<LearningDayItem>>
    @Query("SELECT * FROM learning_day_items WHERE goalId = :goalId AND unitId = :unitId AND dateIso = :dateIso AND kind = 'REVIEW' ORDER BY createdAt LIMIT 1") suspend fun reviewItem(goalId: String, unitId: String, dateIso: String): LearningDayItem?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putDayItems(items: List<LearningDayItem>)
    @Update suspend fun updateDayItem(item: LearningDayItem)
    @Query("DELETE FROM learning_day_items WHERE goalId = :goalId AND status IN ('PLANNED', 'NEEDS_REPLAN') AND kind != 'REVIEW'") suspend fun clearUnstartedDayItems(goalId: String)

    @Query("SELECT * FROM learning_assessments WHERE goalId = :goalId ORDER BY createdAt") suspend fun assessments(goalId: String): List<LearningAssessment>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putAssessment(assessment: LearningAssessment)

    @Query("SELECT * FROM learning_day_items WHERE unitId=:unitId AND kind != 'REVIEW' AND status NOT IN ('COMPLETED','CANCELLED','SKIPPED') ORDER BY dateIso, createdAt")
    suspend fun unfinished(unitId: String): List<LearningDayItem>

    @Query("SELECT * FROM learning_day_items WHERE goalId != :exceptGoal AND status != 'CANCELLED' AND dateIso >= :today")
    suspend fun reserved(exceptGoal: String, today: String): List<LearningDayItem>

    @Transaction suspend fun replacePlan(goal: LearningGoal, units: List<LearningUnit>, items: List<LearningDayItem>) {
        val old = units(goal.id)
        require(old.all { it.attempts == 0 && it.lessonJson == "{}" }) { "课程已开始，请用调整日程重新分配剩余任务" }
        updateGoal(goal)
        old.forEach { deleteUnit(it.id) }
        units.forEach { insertUnit(it) }
        putDayItems(items)
    }

    @Transaction suspend fun recordGrade(
        item: LearningDayItem, before: LearningUnit, after: LearningUnit,
        assessment: LearningAssessment, review: LearningDayItem?
    ) {
        check(getDayItem(item.id) == item && getUnit(before.id) == before) { "进度已更新，请重新打开课堂" }
        putAssessment(assessment)
        updateUnit(after)
        updateDayItem(item.copy(
            status = if (assessment.passed) "COMPLETED" else "PARTIAL",
            completedCount = if (assessment.passed) item.targetCount else item.completedCount,
            updatedAt = System.currentTimeMillis()
        ))
        if (review != null) {
            putDayItems(listOf(review))
            val next = units(before.goalId).firstOrNull { it.sequence == before.sequence + 1 }
            if (next?.status == "LOCKED") updateUnit(next.copy(status = "READY"))
        }
    }

    /** Restores whole missing goals and never overwrites an existing goal's progress. */
    @Transaction suspend fun mergeBackup(
        goals: List<LearningGoal>, messages: List<LearningMessage>, materials: List<LearningMaterial>,
        units: List<LearningUnit>, dayItems: List<LearningDayItem>, assessments: List<LearningAssessment>
    ) {
        val missingGoals = goals.filter { getGoal(it.id) == null }
        if (missingGoals.isEmpty()) return
        val ids = missingGoals.map { it.id }.toSet()
        putGoals(missingGoals)
        putMessages(messages.filter { it.goalId in ids })
        materials.filter { it.goalId in ids }.forEach { putMaterial(it) }
        units.filter { it.goalId in ids }.forEach { insertUnit(it) }
        putDayItems(dayItems.filter { it.goalId in ids })
        assessments.filter { it.goalId in ids }.forEach { putAssessment(it) }
    }

    @Transaction suspend fun reschedule(before: List<LearningDayItem>, after: List<LearningDayItem>) {
        require(before.all { getDayItem(it.id) == it }) { "日程已变化，请重试" }
        putDayItems(after)
    }

    @Query("DELETE FROM learning_units WHERE id = :unitId") suspend fun deleteUnit(unitId: String)
}
