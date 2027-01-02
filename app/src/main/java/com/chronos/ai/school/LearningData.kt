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

data class LearningGoalRemoval(val title: String, val materials: List<LearningMaterial>)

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
    val importedAt: Long = System.currentTimeMillis(), val note: String = "",
    val publishedDate: String? = null,
    @ColumnInfo(defaultValue = "'UNCLASSIFIED'") val sourceTier: String = "UNCLASSIFIED",
    @ColumnInfo(defaultValue = "'UNASSESSED'") val evidenceState: String = "UNASSESSED"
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
    val lastFeedback: String = "", val updatedAt: Long = System.currentTimeMillis(),
    // Null distinguishes an old / untested unit from an FSRS estimate.
    val stabilityDays: Double? = null, val difficulty: Double? = null,
    @ColumnInfo(defaultValue = "0") val reviewCount: Int = 0,
    @ColumnInfo(defaultValue = "0") val lapses: Int = 0,
    val lastReviewDate: String? = null, val lastReviewAt: Long? = null,
    val forgettingAtReview: Double? = null, val reviewProfile: String? = null,
    @ColumnInfo(defaultValue = "''") val draftRecall: String = "",
    @ColumnInfo(defaultValue = "''") val draftTransfer: String = ""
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
    @Query("""SELECT goalId,
              SUM(CASE WHEN dateIso < :today AND status = 'PLANNED' AND kind != 'REVIEW' THEN 1 ELSE 0 END) AS unchecked,
              SUM(CASE WHEN dateIso = :today OR status IN ('IN_PROGRESS','PARTIAL') OR kind = 'REVIEW' THEN durationMinutes ELSE 0 END) AS minutes,
              SUM(CASE WHEN kind = 'REVIEW' THEN 1 ELSE 0 END) AS reviews
              FROM learning_day_items WHERE dateIso <= :today AND status IN ('PLANNED','PARTIAL','NEEDS_REPLAN','IN_PROGRESS')
              AND goalId IN (SELECT id FROM learning_goals WHERE status = 'ACTIVE') GROUP BY goalId""")
    fun observeLoad(today: String): Flow<List<LearningLoad>>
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
    @Transaction suspend fun removeGoal(id: String): LearningGoalRemoval? {
        val goal = getGoal(id) ?: return null
        val files = materials(id)
        deleteGoal(id)
        return LearningGoalRemoval(goal.title, files)
    }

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

    @Transaction suspend fun commitPublicSnapshots(incoming: List<LearningMaterial>): List<LearningMaterial> {
        require(incoming.distinctBy { it.id }.size == incoming.size)
        val discarded = mutableListOf<LearningMaterial>()
        for (next in incoming) {
            require(next.kind == MaterialKind.PUBLIC_WEB.name && next.workspacePath == next.extractedPath)
            val old = getMaterial(next.id)
            if (old != null) {
                check(next.goalId == old.goalId && old.kind == next.kind && old.sourceUrl == next.sourceUrl) {
                    "资料来源已变化，请重新检索"
                }
                check((next.checkedAt ?: 0L) >= (old.checkedAt ?: 0L)) { "已有较新的资料，请重新检索" }
                if (old.state == MaterialState.INDEXED.name && next.state == MaterialState.PARTIAL.name) {
                    discarded += next
                    continue
                }
                if (old.workspacePath != next.workspacePath) discarded += old
            }
            putMaterial(next)
        }
        return discarded
    }

    @Query("UPDATE learning_goals SET sourceState = :state, sourceNote = :note, updatedAt = :now WHERE id = :id")
    suspend fun recordResearch(id: String, state: String, note: String, now: Long): Int

    @Query("SELECT * FROM learning_units WHERE goalId = :goalId ORDER BY sequence") fun observeUnits(goalId: String): Flow<List<LearningUnit>>
    @Query("SELECT * FROM learning_units WHERE goalId = :goalId ORDER BY sequence") suspend fun units(goalId: String): List<LearningUnit>
    @Query("SELECT * FROM learning_units WHERE id = :id") suspend fun getUnit(id: String): LearningUnit?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertUnit(unit: LearningUnit)
    @Update suspend fun updateUnit(unit: LearningUnit)


    @Query("SELECT * FROM learning_day_items WHERE goalId=:goalId AND status='CANCELLED' AND kind='NEW' ORDER BY updatedAt DESC")
    fun observeRemoved(goalId: String): Flow<List<LearningDayItem>>

    @Query("""UPDATE learning_day_items SET status='CANCELLED', updatedAt=:now
        WHERE id=:id AND kind='NEW' AND status IN ('PLANNED','NEEDS_REPLAN') AND COALESCE(completedCount,0)=0""")
    suspend fun cancelNewItem(id: String, now: Long): Int

    @Query("SELECT * FROM learning_day_items WHERE id = :itemId") suspend fun getDayItem(itemId: String): LearningDayItem?
    @Query("SELECT * FROM learning_day_items WHERE goalId = :goalId AND dateIso BETWEEN :fromDate AND :toDate ORDER BY dateIso, COALESCE(startMinute, 1440)") suspend fun dayItems(goalId: String, fromDate: String, toDate: String): List<LearningDayItem>
    @Query("SELECT * FROM learning_day_items WHERE goalId = :goalId AND dateIso = :dateIso ORDER BY COALESCE(startMinute, 1440)") suspend fun dayItemsForDate(goalId: String, dateIso: String): List<LearningDayItem>
    @Query("""SELECT * FROM learning_day_items WHERE goalId = :goalId AND
        (dateIso BETWEEN :today AND :weekEnd OR (dateIso < :today AND status IN ('PLANNED','IN_PROGRESS','PARTIAL','NEEDS_REPLAN')))
        AND status NOT IN ('CANCELLED','SKIPPED') ORDER BY dateIso, createdAt, id""")
    fun observeStudyWeek(goalId: String, today: String, weekEnd: String): Flow<List<LearningDayItem>>
    @Query("SELECT * FROM learning_day_items WHERE goalId = :goalId AND unitId = :unitId AND dateIso = :dateIso AND kind = 'REVIEW' ORDER BY createdAt LIMIT 1") suspend fun reviewItem(goalId: String, unitId: String, dateIso: String): LearningDayItem?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putDayItems(items: List<LearningDayItem>)
    @Update suspend fun updateDayItem(item: LearningDayItem)
    @Query("DELETE FROM learning_day_items WHERE goalId = :goalId AND status IN ('PLANNED', 'NEEDS_REPLAN') AND kind != 'REVIEW'") suspend fun clearUnstartedDayItems(goalId: String)

    @Query("SELECT * FROM learning_assessments WHERE goalId = :goalId ORDER BY createdAt") suspend fun assessments(goalId: String): List<LearningAssessment>
    @Query("""SELECT a.unitId, u.title, a.createdAt, a.score, a.passed, a.feedback, a.evidenceJson
        FROM learning_assessments AS a JOIN learning_units AS u ON a.unitId = u.id AND a.goalId = u.goalId
        WHERE a.goalId = :goalId AND a.createdAt >= :start AND a.createdAt < :end
        ORDER BY a.createdAt DESC, a.rowid DESC LIMIT 30""")
    fun observeRecentChecks(goalId: String, start: Long, end: Long): Flow<List<LearningCheckRow>>
    @Query("SELECT * FROM learning_assessments WHERE unitId = :unitId ORDER BY createdAt DESC, rowid DESC LIMIT 1")
    suspend fun lastAssessment(unitId: String): LearningAssessment?
    @Query("""UPDATE learning_units SET draftRecall = :recall, draftTransfer = :transfer
        WHERE id = :unitId AND attempts = :attempt AND status = 'IN_PROGRESS' AND lessonJson = :lessonJson""")
    suspend fun saveAnswerDraft(unitId: String, attempt: Int, lessonJson: String, recall: String, transfer: String): Int
    @Insert suspend fun putAssessment(assessment: LearningAssessment)
    @Transaction suspend fun beginLesson(item: LearningDayItem, before: LearningUnit, after: LearningUnit) {
        check(getDayItem(item.id) == item && getUnit(before.id) == before && getGoal(item.goalId)?.status == "ACTIVE") {
            "进度已更新，请重新打开课堂"
        }
        updateUnit(after)
        updateDayItem(item.copy(status = if (item.status in setOf("PLANNED", "NEEDS_REPLAN")) "IN_PROGRESS" else item.status, updatedAt = System.currentTimeMillis()))
    }

    @Query("SELECT * FROM learning_day_items WHERE unitId=:unitId AND kind != 'REVIEW' AND status NOT IN ('COMPLETED','CANCELLED','SKIPPED') ORDER BY dateIso, createdAt, id")
    suspend fun unfinished(unitId: String): List<LearningDayItem>

    @Query("SELECT * FROM learning_day_items WHERE unitId=:unitId AND kind != 'REVIEW' AND status NOT IN ('CANCELLED','SKIPPED') ORDER BY dateIso, createdAt, id")
    suspend fun exercises(unitId: String): List<LearningDayItem>

    @Query("SELECT * FROM learning_day_items WHERE goalId != :exceptGoal AND status != 'CANCELLED' AND dateIso >= :today")
    suspend fun reserved(exceptGoal: String, today: String): List<LearningDayItem>

    @Transaction suspend fun replacePlan(expected: LearningGoal, goal: LearningGoal, units: List<LearningUnit>, items: List<LearningDayItem>) {
        check(expected.id == goal.id && getGoal(goal.id) == expected && expected.status !in setOf("ACTIVE", "COMPLETED", "ARCHIVED")) {
            "目标已经变化，请刷新后重试"
        }
        val old = units(goal.id)
        require(old.all { it.attempts == 0 && it.lessonJson == "{}" && it.draftRecall.isEmpty() && it.draftTransfer.isEmpty() &&
            it.status in setOf("LOCKED", "READY") } && allDayItems().filter { it.goalId == goal.id }.all {
                it.status == "PLANNED" && it.kind == "NEW" && it.completedCount == null && it.reviewedAt == null
            }) {
            "课程已开始，请用调整日程重新分配剩余任务"
        }
        updateGoal(goal)
        old.forEach { deleteUnit(it.id) }
        importUnits(units)
        importItems(items)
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
        // A corrupt backup may reuse IDs belonging to other goals. Never REPLACE a
        // parent row here, since SQLite would cascade delete the local history.
        importMessages(messages.filter { it.goalId in ids })
        importMaterials(materials.filter { it.goalId in ids })
        importUnits(units.filter { it.goalId in ids })
        importItems(dayItems.filter { it.goalId in ids })
        assessments.filter { it.goalId in ids }.forEach { putAssessment(it) }
    }

    @Transaction suspend fun reschedule(before: List<LearningDayItem>, after: List<LearningDayItem>) {
        require(before.all { getDayItem(it.id) == it }) { "日程已变化，请重试" }
        putDayItems(after)
    }

    @Update suspend fun updateDayItems(items: List<LearningDayItem>)

    @Query("DELETE FROM learning_day_items WHERE goalId = :goalId")
    suspend fun clearDraftItems(goalId: String)

    @Transaction suspend fun rebalanceSchedule(
        before: List<LearningDayItem>, after: List<LearningDayItem>,
        previousGoals: List<LearningGoal>, goalUpdates: List<LearningGoal>, startingId: String? = null
    ) {
        val originals = before.associateBy { it.id }
        val replacements = after.associateBy { it.id }
        require(originals.size == before.size && replacements.size == after.size &&
            originals.all { (id, row) -> row.goalId == startingId ||
                replacements[id]?.unitId == row.unitId && replacements[id]?.goalId == row.goalId } &&
            allDayItems().associateBy { it.id } == originals &&
            allGoals().associateBy { it.id } == previousGoals.associateBy { it.id }) { "日程或目标已变化，请重新计算" }
        if (startingId != null) {
            check(previousGoals.any { it.id == startingId && it.status == "READY" } &&
                goalUpdates.any { it.id == startingId && it.status == "ACTIVE" } &&
                after.any { it.goalId == startingId } &&
                before.filter { it.goalId == startingId }.all {
                    it.status == "PLANNED" && it.kind == "NEW" && it.completedCount == null && it.reviewedAt == null
                }) { "预览中存在学习进度，已保留原计划" }
            clearDraftItems(startingId)
        }
        val changed = after.filter { it.goalId != startingId && it.id in originals && originals[it.id] != it }
        val added = after.filter { it.goalId == startingId || it.id !in originals }
        if (changed.isNotEmpty()) updateDayItems(changed)
        if (added.isNotEmpty()) importItems(added)
        if (goalUpdates.isNotEmpty()) updateGoals(goalUpdates)
    }

    @Insert suspend fun importMessages(rows: List<LearningMessage>)
    @Insert suspend fun importMaterials(rows: List<LearningMaterial>)
    @Insert suspend fun importUnits(rows: List<LearningUnit>)
    @Insert suspend fun importItems(rows: List<LearningDayItem>)
    @Update suspend fun updateGoals(rows: List<LearningGoal>)
    @Query("DELETE FROM learning_units WHERE id = :unitId") suspend fun deleteUnit(unitId: String)
}
