package com.chronos.ai

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.chronos.ai.data.local.backup.*
import com.chronos.ai.data.local.entity.TaskEntity
import com.chronos.ai.data.remote.OpenAiClientFactory
import com.chronos.ai.di.AppContainer
import com.chronos.ai.school.*
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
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
class LearningBackupTest {
    private lateinit var app: AppContainer
    private val context: Application get() = ApplicationProvider.getApplicationContext()
    private val dao get() = app.database.learningDao()
    private val backup get() = app.localBackupManager
    private val json = OpenAiClientFactory.json
    private val goal = LearningGoal("g", title = "备份目标", status = "ACTIVE", sourceState = "CORROBORATED")
    private val unit = LearningReviewSchedule.record(
        LearningUnit("u", "g", 1, "单元", "解释", "应用", estimateMinutes = 45, status = "IN_PROGRESS",
            draftRecall = "回忆草稿", draftTransfer = "迁移草稿", lessonJson = "{}"),
        goal, LocalDate.of(2026, 11, 2), RecallRating.GOOD, 123L)
    private val material = LearningMaterial("m", "g", "课件", "PUBLIC_WEB", "never/use", "../ignore",
        trustedHost = true, sourceTier = "OFFICIAL", evidenceState = "CORROBORATED", contentHash = "fixture")
    private val payload = ChronosBackupPayload(learningGoals = listOf(goal), learningUnits = listOf(unit),
        learningMaterials = listOf(LearningMaterialBackup(material, "只恢复摘录")))
    private fun files() = File(context.noBackupFilesDir, "learning_workspace/restored").listFiles()?.map { it.name }?.toSet().orEmpty()

    @Before fun prepare() { app = AppContainer(context) }
    @After fun close() { app.database.close() }

    @Test fun restorePreservesDraftAndMemoryButDoesNotTrustWebClaimsOrReuseAPath() = runBlocking {
        backup.importBackupJson(json.encodeToString(payload)).getOrThrow()
        assertEquals(unit, dao.getUnit("u"))
        val originalFiles = files()
        assertEquals(1, originalFiles.size)
        val restored = requireNotNull(dao.getMaterial("m"))
        assertFalse(restored.trustedHost)
        assertEquals("UNASSESSED", restored.evidenceState)
        assertTrue(restored.extractedPath.startsWith("restored/"))
        assertEquals("只恢复摘录", app.learningMaterialWorkspace.readExtracted(restored.extractedPath))
        val exported = json.decodeFromString(ChronosBackupPayload.serializer(), backup.exportBackupJson())
        assertEquals(unit, exported.learningUnits.single())
        assertEquals("只恢复摘录", exported.learningMaterials.single().extractedText)
        dao.updateUnit(unit.copy(draftTransfer = "新进度"))
        val old = payload.copy(learningMaterials = listOf(LearningMaterialBackup(material, "不能覆盖")))
        backup.importBackupJson(json.encodeToString(old)).getOrThrow()
        assertEquals(originalFiles, files())
        assertEquals("新进度", dao.getUnit("u")?.draftTransfer)
        assertEquals("只恢复摘录", app.learningMaterialWorkspace.readExtracted(restored.extractedPath))
    }

    @Test fun foreignIdCollisionRollsBackTasksAndRemovesOnlyNewFiles() = runBlocking {
        dao.putGoal(goal.copy(id = "local"))
        dao.importUnits(listOf(unit.copy(goalId = "local")))
        app.database.taskDao().insert(TaskEntity(title = "保留旧待办", scheduledDate = "2026-11-30"))
        val previous = app.learningMaterialWorkspace.restoreExtracted("m", "只恢复摘录")
        val originalFiles = files()
        assertTrue(backup.importBackupJson(json.encodeToString(payload)).isFailure)
        assertNull(dao.getGoal("g"))
        assertEquals("local", dao.getUnit("u")?.goalId)
        assertEquals("保留旧待办", app.database.taskDao().getAllTasks().single().title)
        assertEquals(originalFiles, files())
        assertEquals("只恢复摘录", app.learningMaterialWorkspace.readExtracted(previous))
    }

    @Test fun invalidMemoryBoundsAndOversizeDraftNeverReachStorage() = runBlocking {
        for (bad in listOf(unit.copy(draftRecall = "a".repeat(4001)), unit.copy(lapses = 3),
            unit.copy(lastReviewDate = null), unit.copy(stabilityDays = -0.4), unit.copy(difficulty = 11.0))) {
            val damaged = payload.copy(learningUnits = listOf(bad))
            assertTrue(backup.importBackupJson(json.encodeToString(damaged)).isFailure)
        }
        assertTrue(files().isEmpty())
        assertTrue(dao.allGoals().isEmpty())
    }
}
