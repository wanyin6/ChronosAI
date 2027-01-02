package com.chronos.ai

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import com.chronos.ai.data.local.entity.TaskEntity
import androidx.test.core.app.ApplicationProvider
import com.chronos.ai.di.AppContainer
import com.chronos.ai.school.*
import com.chronos.ai.ui.school.LearningSchoolScreen
import com.chronos.ai.ui.school.LearningSchoolViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "zh-rCN-w360dp-h720dp")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SchoolComposeTest {
    @get:Rule val ui = createComposeRule()

    private fun waitFor(view: LearningSchoolViewModel, condition: () -> Boolean) {
        try {
            ui.waitUntil(5_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(50, java.util.concurrent.TimeUnit.MILLISECONDS)
                condition()
            }
        } catch (failure: ComposeTimeoutException) {
            val s = view.state.value
            throw AssertionError("busy=${s.busy} stage=${s.stage} error=${s.error} goal=${s.selectedGoalId} rows=${s.snapshot.todayItems.size} lessons=${s.lesson != null} loads=${s.dailyLoads} calendar=${s.calendarNote}", failure)
        }
    }

    @Test fun newLearnerCanStopAndSeeTheSavedInput() {
        val app = AppContainer(ApplicationProvider.getApplicationContext())
        val model = ScriptedSchoolModel().apply { handler = { _, _ -> delay(60_000); "{}" } }
        val view = LearningSchoolViewModel(app.school(model))
        ui.setContent { MaterialTheme { LearningSchoolScreen(view) {} } }
        ui.onNodeWithText("你想学会什么？").assertIsDisplayed()
        ui.onNode(hasSetTextAction()).performTextInput("我打算学习 Kotlin")
        ui.onNodeWithText("发给老师").performScrollTo().performClick()
        waitFor(view) { model.calls.isNotEmpty() }
        ui.onNodeWithText("停止").assertIsDisplayed().performClick()
        waitFor(view) { !view.state.value.busy }
        assertEquals(1, model.calls.size)
        val id = requireNotNull(view.state.value.selectedGoalId)
        assertEquals("我打算学习 Kotlin", runBlocking { app.database.learningDao().messages(id).single().content })
        ui.onNodeWithText("发给老师").assertExists()
    }

    @Test fun previewShowsTheWeekAndLetsYouInspectTomorrowBeforeEnrolling() {
        val app = AppContainer(ApplicationProvider.getApplicationContext())
        val dao = app.database.learningDao()
        val today = LocalDate.now()
        val tomorrow = today.plusDays(1)
        runBlocking {
            dao.putGoal(LearningGoal("draft", title = "七日学习", status = "READY"))
            dao.importUnits(listOf(LearningUnit("course", "draft", 1, "听力", "理解", "复述", estimateMinutes = 45, status = "READY")))
            dao.importItems(listOf(
                LearningDayItem("day1", "draft", "course", today.toString(), durationMinutes = 15, quantifiableTarget = "跟读一句"),
                LearningDayItem("day2", "draft", "course", tomorrow.toString(), durationMinutes = 30, quantifiableTarget = "复述两段")
            ))
        }
        val model = ScriptedSchoolModel()
        val view = LearningSchoolViewModel(app.school(model))
        ui.setContent { MaterialTheme { LearningSchoolScreen(view) {} } }
        waitFor(view) { view.state.value.snapshot.weekItems.size == 2 }
        ui.onNodeWithText("七天预览 · 45 分钟").performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("${tomorrow.monthValue}月${tomorrow.dayOfMonth}日，30 分钟").performScrollTo().performClick()
        ui.onNodeWithText("复述两段", substring = true).performScrollTo().assertIsDisplayed()
        assertTrue(view.state.value.dailyLoads.isEmpty())
        assertEquals(1, view.state.value.snapshot.todayItems.size)
        assertEquals("READY", runBlocking { dao.getGoal("draft")?.status })
        assertTrue(model.calls.isEmpty())
    }

    @Test fun removeRestoreAndDeleteFromSchoolWithoutModelCalls() {
        val app = AppContainer(ApplicationProvider.getApplicationContext())
        val dao = app.database.learningDao()
        val today = LocalDate.now().toString()
        runBlocking {
            dao.putGoal(LearningGoal("g", title = "函数入门", status = "ACTIVE"))
            dao.importUnits(listOf(LearningUnit("u", "g", 1, "函数", "理解映射", "检验", estimateMinutes = 15, status = "READY")))
            dao.importItems(listOf(LearningDayItem("i", "g", "u", today, durationMinutes = 15)))
        }
        val model = ScriptedSchoolModel().apply { handler = { _, _ -> Json.encodeToString(sampleLesson()) } }
        val view = LearningSchoolViewModel(app.school(model))
        val restore = StateRestorationTester(ui)
        restore.setContent { MaterialTheme { LearningSchoolScreen(view) {} } }
        waitFor(view) { view.state.value.snapshot.todayItems.isNotEmpty() }
        ui.onNodeWithText("开始今天的学习").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("移除这次安排").performScrollTo().performClick()
        ui.onNode(hasText("移除这次安排") and hasAnyAncestor(isDialog())).performClick()
        waitFor(view) { !view.state.value.busy && view.state.value.snapshot.removed.size == 1 }
        ui.onNodeWithText("已移除的安排", substring = true).performScrollTo().performClick()
        ui.onNodeWithText("恢复 · 函数", substring = true).performScrollTo().performClick()
        waitFor(view) { !view.state.value.busy && view.state.value.snapshot.todayItems.size == 1 }
        ui.onNodeWithContentDescription("删除此学习目标").performClick()
        ui.onNodeWithText("保留目标").performClick()
        assertNotNull(runBlocking { dao.getGoal("g") })
        ui.onNodeWithContentDescription("删除此学习目标").performClick()
        ui.onNodeWithText("永久删除").performClick()
        waitFor(view) { view.state.value.goals.isEmpty() && view.state.value.selectedGoalId == null }
        assertNull(runBlocking { dao.getUnit("u") })
        assertTrue(model.calls.isEmpty())
    }

    @Test fun lessonStepsPairingAndDraftResumeOnCompactScreen() {
        val app = AppContainer(ApplicationProvider.getApplicationContext())
        val dao = app.database.learningDao()
        val today = LocalDate.now().toString()
        runBlocking {
            dao.putGoal(LearningGoal("g", title = "函数入门", status = "ACTIVE"))
            dao.importUnits(listOf(LearningUnit("u", "g", 1, "函数", "理解映射", "检验", estimateMinutes = 15, status = "READY")))
            dao.importItems(listOf(LearningDayItem("i", "g", "u", today, durationMinutes = 15)))
        }
        val model = ScriptedSchoolModel().apply { handler = { _, _ -> Json.encodeToString(sampleLesson()) } }
        val view = LearningSchoolViewModel(app.school(model))
        val restore = StateRestorationTester(ui)
        restore.setContent { MaterialTheme { LearningSchoolScreen(view) {} } }
        waitFor(view) { view.state.value.snapshot.todayItems.isNotEmpty() }
        ui.onNodeWithContentDescription("开始").performScrollTo().performClick()
        waitFor(view) { view.state.value.lesson != null }
        ui.onNodeWithText("扫码连接").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("粘贴链接").performScrollTo().performClick()
        ui.onNode(hasSetTextAction()).performTextInput("not-a-link")
        ui.onNodeWithText("核对电脑地址").performScrollTo().performClick()
        ui.onNodeWithText("无法识别。", substring = true).assertExists()
        ui.onNodeWithText("收起").performScrollTo().performClick()
        repeat(5) { ui.onNodeWithText("下一步").performScrollTo().performClick() }
        ui.onNodeWithText("练一下 · 还原讲解顺序").performScrollTo().performClick()
        ui.onNodeWithText("检查对应关系").performScrollTo().performClick()
        ui.onNodeWithText("找出自变量").performScrollTo().performClick()
        ui.onNodeWithText("检查顺序").performScrollTo().performClick()
        ui.onNodeWithText("从第 1 步开始", substring = true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("结束练习").performScrollTo().performClick()
        assertTrue(runBlocking { dao.allAssessments().isEmpty() })
        ui.onNodeWithText("合上讲义，开始检验").performScrollTo().performClick()
        ui.onAllNodes(hasSetTextAction())[0].performScrollTo().performTextInput("第一段答案")
        ui.onAllNodes(hasSetTextAction())[1].performScrollTo().performTextInput("第二段答案")
        ui.onNodeWithText("提交检验").performScrollTo().assertIsEnabled()
        restore.emulateSavedInstanceStateRestore()
        ui.onNodeWithText("第一段答案").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("第二段答案").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("返回").performClick()
        waitFor(view) { runBlocking { dao.getUnit("u")?.draftTransfer == "第二段答案" } }
        ui.onNodeWithContentDescription("开始").performScrollTo().performClick()
        waitFor(view) { view.state.value.lesson != null }
        ui.onNodeWithText("第一段答案").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("第二段答案").performScrollTo().assertIsDisplayed()
        assertEquals(1, model.calls.size)
    }

    @Test fun calendarEditReplansWithoutAButtonOrModelCallAndKeepsThePendingCount() {
        val app = AppContainer(ApplicationProvider.getApplicationContext())
        val dao = app.database.learningDao()
        val today = LocalDate.now()
        val tomorrow = today.plusDays(1).toString()
        runBlocking {
            dao.putGoal(LearningGoal("g", title = "新目标", targetDate = tomorrow, status = "ACTIVE"))
            dao.importUnits(listOf(LearningUnit("u", "g", 1, "单元", "理解", "检验", estimateMinutes = 45, status = "READY")))
            dao.importItems(listOf(
                LearningDayItem("past", "g", "u", today.minusDays(1).toString(), durationMinutes = 15),
                LearningDayItem("move", "g", "u", today.toString(), durationMinutes = 30)
            ))
        }
        val model = ScriptedSchoolModel()
        val view = LearningSchoolViewModel(app.school(model))
        ui.setContent { MaterialTheme { LearningSchoolScreen(view) {} } }
        waitFor(view) { view.state.value.calendarNote != null && view.state.value.dailyLoads.singleOrNull()?.minutes == 30 }
        ui.onNodeWithText("先完成本单元前一项").performScrollTo().assertIsDisplayed()
        runBlocking {
            app.database.taskDao().insert(TaskEntity(title = "全天实习", scheduledDate = today.toString(), durationMinutes = 720))
        }
        waitFor(view) { view.state.value.dailyLoads.singleOrNull()?.minutes == 0 }
        assertEquals(1, view.state.value.dailyLoads.single().unchecked)
        assertEquals(tomorrow, runBlocking { dao.getDayItem("move")?.dateIso })
        assertEquals(today.minusDays(1).toString(), runBlocking { dao.getDayItem("past")?.dateIso })
        assertTrue(model.calls.isEmpty())
    }
}
