package com.chronos.ai

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chronos.ai.data.local.ChronosDatabase
import com.chronos.ai.school.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class LearningRoomTest {
    private lateinit var db: ChronosDatabase
    private lateinit var dao: LearningDao
    private val goal = LearningGoal("g", title = "Room", status = "ACTIVE")
    private val first = LearningUnit("u", "g", 1, "题目", "解释", "独立应用", estimateMinutes = 30, status = "READY")
    private val second = first.copy(id = "next", sequence = 2, status = "LOCKED")
    private val item = LearningDayItem("i", "g", "u", "2026-12-30", durationMinutes = 30, targetCount = 5)

    @Before fun prepare() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ChronosDatabase::class.java)
            .allowMainThreadQueries().build()
        dao = db.learningDao()
        dao.putGoal(goal)
        dao.importUnits(listOf(first, second))
        dao.importItems(listOf(item))
    }

    @After fun close() { if (::db.isInitialized) db.close() }

    @Test fun staleSubmitAndLateDraftCannotRecreateAnAlreadyGradedAttempt() = runBlocking {
        val open = first.copy(status = "IN_PROGRESS", lessonJson = "{open}")
        dao.beginLesson(item, first, open)
        val row = requireNotNull(dao.getDayItem("i"))
        assertEquals(1, dao.saveAnswerDraft("u", 0, "{open}", "abc", "def"))
        val before = requireNotNull(dao.getUnit("u"))
        assertEquals("abc", before.draftRecall)
        val passed = first.copy(attempts = 1, status = "MASTERED")
        val grade = LearningAssessment("a", "g", "u", "i", "abc", "def", 90, true, feedback = "ok")
        val review = item.copy(id = "future", dateIso = "2027-01-02", kind = "REVIEW")
        dao.recordGrade(row, before, passed, grade, review)
        assertEquals(0, dao.saveAnswerDraft("u", 0, "{open}", "late", "answer"))
        assertTrue(runCatching { dao.recordGrade(row, before, passed, grade.copy(id = "dup"), review) }.isFailure)
        assertEquals(1, dao.allAssessments().size)
        assertEquals(1, dao.allDayItems().count { it.kind == "REVIEW" })
        assertEquals(5, dao.getDayItem("i")?.completedCount)
        assertEquals("READY", dao.getUnit("next")?.status)
        assertEquals("", dao.getUnit("u")?.draftRecall)
    }

    @Test fun restoreIdCollisionRollsBackNewGoalAndProtectsLocalHistory() = runBlocking {
        val other = goal.copy(id = "new-goal")
        val bad = first.copy(goalId = other.id, title = "duplicate id")
        assertTrue(runCatching {
            dao.mergeBackup(listOf(other), emptyList(), emptyList(), listOf(bad), emptyList(), emptyList())
        }.isFailure)
        assertNull(dao.getGoal(other.id))
        assertEquals(first, dao.getUnit(first.id))
        assertEquals(item, dao.getDayItem(item.id))
    }

    @Test fun cancellationIsAtomicAndPreservesHistory() = runBlocking {
        val locked = listOf(item.copy(id="review", kind="REVIEW"), item.copy(id="partial", completedCount=2),
            item.copy(id="started", status="IN_PROGRESS"), item.copy(id="done", status="COMPLETED"))
        dao.importItems(locked)
        locked.forEach { assertEquals(0, dao.cancelNewItem(it.id, 10)); assertEquals(it, dao.getDayItem(it.id)) }
        assertEquals(1, dao.cancelNewItem(item.id, 10))
        assertEquals(0, dao.cancelNewItem(item.id, 11))
        assertEquals("CANCELLED", dao.getDayItem(item.id)?.status)
        assertTrue(dao.unfinished(first.id).none { it.id == item.id })
        assertEquals(first, dao.getUnit(first.id))
    }

    @Test fun deletingGoalCascadesOnlyItsLearningHistoryAndReturnsItsMaterialsForCleanup() = runBlocking {
        val other = goal.copy(id = "other", title = "保留的目标")
        val otherUnit = first.copy(id = "other-unit", goalId = other.id)
        val otherItem = item.copy(id = "other-item", goalId = other.id, unitId = otherUnit.id)
        dao.putGoal(other)
        dao.importUnits(listOf(otherUnit))
        dao.importItems(listOf(otherItem))
        dao.putMessage(LearningMessage(id = "message-g", goalId = goal.id, turnIndex = 0, role = "user", content = "删除目标测试"))
        dao.putMessage(LearningMessage(id = "message-other", goalId = other.id, turnIndex = 0, role = "user", content = "保留目标测试"))
        val material = LearningMaterial(id = "material-g", goalId = goal.id, title = "私人附件", kind = "UPLOAD", workspacePath = "g/source", extractedPath = "g/text", contentHash = "hash-g")
        val otherMaterial = LearningMaterial(id = "material-other", goalId = other.id, title = "其他目标附件", kind = "UPLOAD", workspacePath = "other/source", extractedPath = "other/text", contentHash = "hash-other")
        dao.putMaterial(material)
        dao.putMaterial(otherMaterial)
        dao.putAssessment(LearningAssessment(id = "assessment-g", goalId = goal.id, unitId = first.id, dayItemId = item.id,
            recallAnswer = "答案", transferAnswer = "应用", score = 60, passed = false, feedback = "需要补救"))

        val removed = requireNotNull(dao.removeGoal(goal.id))

        assertEquals(goal.title, removed.title)
        assertEquals(listOf(material), removed.materials)
        assertNull(dao.getGoal(goal.id))
        assertNull(dao.getUnit(first.id))
        assertNull(dao.getDayItem(item.id))
        assertNull(dao.getMaterial(material.id))
        assertTrue(dao.messages(goal.id).isEmpty())
        assertTrue(dao.allAssessments().isEmpty())
        assertEquals(other, dao.getGoal(other.id))
        assertEquals(otherUnit, dao.getUnit(otherUnit.id))
        assertEquals(otherItem, dao.getDayItem(otherItem.id))
        assertEquals(listOf("message-other"), dao.messages(other.id).map { it.id })
        assertEquals(listOf(otherMaterial), dao.materials(other.id))
        assertNull(dao.removeGoal(goal.id))
    }
}
