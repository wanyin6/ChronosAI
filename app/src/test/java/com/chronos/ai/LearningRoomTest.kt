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
}
