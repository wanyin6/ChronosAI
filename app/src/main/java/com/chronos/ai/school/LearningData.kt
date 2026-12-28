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
    @Insert suspend fun putGoal(goal: LearningGoal)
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

    @Transaction suspend fun replacePlan(goal: LearningGoal, units: List<LearningUnit>, items: List<LearningDayItem>) {
        if (getGoal(goal.id) == null) putGoal(goal) else updateGoal(goal)
        clearUnstartedDayItems(goal.id)
        val oldUnits = units(goal.id)
        val byId = oldUnits.associateBy { it.id }
        val byTopic = oldUnits.filter { it.attempts > 0 || it.status !in setOf(UnitStatus.LOCKED.name, UnitStatus.READY.name) }
            .associateBy { it.title.trim().lowercase() }
        val claimed = mutableSetOf<String>()
        val resolved = mutableListOf<Pair<LearningUnit, LearningUnit?>>()
        units.forEachIndexed { index, incoming ->
            val old = byId[incoming.id] ?: byTopic[incoming.title.trim().lowercase()]?.takeIf { it.id !in claimed }
            old?.id?.let(claimed::add)
            val adapted = if (old == null) incoming else incoming.copy(id = old.id)
            resolved += adapted to old
        }
        // Free unique goalId+sequence slots before moving retained lessons. Evidence stays attached to the old id.
        val parkingFloor = -1_000_000
        oldUnits.forEachIndexed { index, old -> updateUnit(old.copy(sequence = parkingFloor - index)) }
        val remap = resolved.mapNotNull { (new, old) -> old?.takeIf { it.id != new.id }?.let { new.id to it.id } }.toMap()
        val pending = resolved.toMutableList()
        while (pending.isNotEmpty()) {
            val ready = pending.filter { (_, old) -> old == null || old.id !in pending.mapNotNull { it.second?.id } }
                .ifEmpty { pending.take(1) }
            for ((incoming, old) in ready) {
                pending.removeAll { it.first === incoming }
                if (old == null) {
                    insertUnit(incoming)
                    continue
                }
                val assessed = old.attempts > 0 || old.status !in setOf(UnitStatus.LOCKED.name, UnitStatus.READY.name)
                updateUnit(if (assessed) incoming.copy(
                    sequence = incoming.sequence, title = old.title, prerequisitesJson = old.prerequisitesJson,
                    lessonJson = old.lessonJson.ifBlank { "{}" }, status = old.status, attempts = old.attempts,
                    consecutivePasses = old.consecutivePasses, masteryScore = old.masteryScore,
                    intervalDays = old.intervalDays, nextReviewDate = old.nextReviewDate,
                    lastStudiedDate = old.lastStudiedDate, lastFeedback = old.lastFeedback
                ) else incoming)
            }
        }
        val stale = oldUnits.filter { it.id !in claimed }
        var tail = units.size + 1
        stale.forEach { old ->
            if (old.attempts > 0 || old.status !in setOf(UnitStatus.LOCKED.name, UnitStatus.READY.name)) {
                updateUnit(old.copy(sequence = tail++, lessonJson = old.lessonJson.ifBlank { "{}" }))
            } else {
                // Untouched lessons are interchangeable with the new route and can be removed safely.
                deleteUnit(old.id)
            }
        }
        if (items.isNotEmpty()) putDayItems(items.map { item -> remap[item.unitId]?.let { item.copy(unitId = it) } ?: item })
    }

    @Query("DELETE FROM learning_units WHERE id = :unitId") suspend fun deleteUnit(unitId: String)
}
