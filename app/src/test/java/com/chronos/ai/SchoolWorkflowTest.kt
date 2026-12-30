package com.chronos.ai

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.chronos.ai.data.local.datastore.AppConfig
import com.chronos.ai.di.AppContainer
import com.chronos.ai.school.*
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** Scripted remote answers; all planning, course lifecycle, SQLite writes and drafts use the app code. */
internal class ScriptedSchoolModel : SchoolModel {
    val calls = mutableListOf<Pair<LearningAgentRole, String>>()
    var handler: suspend (LearningAgentRole, String) -> String = { _, _ -> error("unexpected request") }
    override fun setupGuidance(config: AppConfig): String? = null
    override suspend fun complete(role: LearningAgentRole, context: String, task: String, maxTokens: Int,
        onStage: (String) -> Unit, onOutput: (String) -> Unit): Result<String> = runCatching {
        calls += role to task
        handler(role, task).also(onOutput)
    }
}

internal fun AppContainer.school(model: SchoolModel) = LearningSchoolEngine(database.learningDao(), scheduleRepository,
    model, learningResearchService, learningMaterialWorkspace, appPreferences)

internal fun sampleLesson() = LearningLesson(title = "映射", coreIdea = "每个输入都有唯一的输出。",
    analogy = "像按键与电梯楼层", conceptMap = listOf("输入", "映射", "输出"), steps = listOf("找出自变量", "检查对应关系"),
    workedExample = "按下按钮到达对应楼层。", commonMistake = "同一个输入对应多个结果。",
    recallQuestion = "唯一性限制的是什么？", transferQuestion = "不同学号对应相同姓名，学号到姓名仍是函数吗？",
    rubric = "解释输入和输出方向，并说明理由。", expectedAnswer = "允许多个输入映射到同一个输出")

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SchoolWorkflowTest {
    private lateinit var app: AppContainer
    private lateinit var dao: LearningDao
    private lateinit var engine: LearningSchoolEngine
    private val model = ScriptedSchoolModel()
    private val unit = LearningUnitDraft("映射", "判断对应关系", "能独立辨析", "题", 5, 15)
    private val plan = GoalCoachResponse(true, title = "函数入门", outcome = "会用函数", currentLevel = "零基础",
        targetDate = LocalDate.now().plusDays(8).toString(), units = listOf(unit))
    private var grade = LearningGrade(92, 90, 99, 96, "方向正确")

    @Before fun prepare() {
        app = AppContainer(ApplicationProvider.getApplicationContext())
        dao = app.database.learningDao()
        engine = app.school(model)
        model.handler = { role, _ -> when (role) {
            LearningAgentRole.PLANNER -> Json.encodeToString(plan)
            LearningAgentRole.TEACHER -> when (model.calls.count { it.first == LearningAgentRole.TEACHER }) {
                1 -> Json.encodeToString(sampleLesson())
                2 -> Json.encodeToString(sampleLesson().copy(recallQuestion = "解释一对多的限制", transferQuestion = "一个人拥有多部手机，该怎么表示关系？"))
                else -> Json.encodeToString(sampleLesson().copy(recallQuestion = "写出反例", transferQuestion = "房间号能否唯一确定住户？"))
            }
            LearningAgentRole.EXAMINER -> Json.encodeToString(grade)
            else -> error("search disabled")
        } }
    }

    @After fun close() { app.database.close() }

    private fun candidate(goalId: String, id: String, content: String, time: Long, partial: Boolean = false) = LearningMaterial(
        id = id, goalId = goalId, title = "教学资料".repeat(50), kind = "PUBLIC_WEB",
        workspacePath = "", extractedPath = "", sourceUrl = "https://$id.edu/course", host = "$id.edu",
        sourceTier = if (partial) "SEARCH_SNIPPET" else "EDUCATION_DOMAIN_CLUE",
        state = if (partial) "PARTIAL" else "INDEXED", checkedAt = time,
        contentHash = java.security.MessageDigest.getInstance("SHA-256").digest(content.toByteArray()).joinToString("") { "%02x".format(it) },
        characterCount = content.length
    )

    @Test fun cancelledOrFailedRefreshPreservesThePreviousPageAndRemovesStagingFiles() = runBlocking {
        val goal = engine.createDraft()
        val workspace = app.learningMaterialWorkspace
        val directory = java.io.File(ApplicationProvider.getApplicationContext<Application>().noBackupFilesDir, "learning_workspace/" + goal.id)
        suspend fun refresh(body: String, time: Long, partial: Boolean = false) = engine.reviewResearch("函数",
            PendingResearch(LearningResearchResult(listOf(candidate(goal.id, "alpha", body, time, partial)), ""),
                mapOf("alpha" to body))) { }
        val old = refresh("函数与图像", 10).materials.single()
        assertTrue(refresh("搜索摘要", 11, partial = true).materials.isEmpty())
        assertTrue(runCatching { refresh("较早的响应", 9) }.isFailure)
        val incoming = candidate(goal.id, "alpha", "新文章", 12)
        val failed = runCatching { workspace.publishPublicSnapshots(LearningResearchResult(listOf(incoming), ""),
            mapOf("alpha" to "新文章")) { throw kotlinx.coroutines.CancellationException() } }
        assertTrue(failed.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertEquals(old, dao.getMaterial("alpha"))
        assertEquals("函数与图像", workspace.readExtracted(old.workspacePath))
        assertEquals(1, directory.listFiles()!!.size)
        val new = refresh("函数与图像的定义和示例", 14).materials.single()
        assertNotEquals(old.extractedPath, new.extractedPath)
        assertEquals(new, dao.getMaterial("alpha"))
        assertFalse(workspace.hasFiles(old.workspacePath, old.extractedPath))
        assertEquals(1, directory.listFiles()!!.size)
    }

    @Test fun sourceBatchRollsBackOnAConflictAndValidatesBodyBeforePublishing() = runBlocking {
        val goal = engine.createDraft()
        val workspace = app.learningMaterialWorkspace
        val old = candidate(goal.id, "existing", "保留", 20)
        dao.putMaterial(old.copy(kind = "UPLOAD", workspacePath = "old", extractedPath = "old.txt"))
        val result = LearningResearchResult(listOf(candidate(goal.id, "new", "新原文", 21), old), "")
        for (content in listOf("保留", "替换")) {
            val failed = runCatching { workspace.publishPublicSnapshots(result,
                mapOf("new" to "新原文", "existing" to content), dao::commitPublicSnapshots) }
            assertTrue(failed.isFailure)
            assertNull(dao.getMaterial("new"))
            assertEquals("UPLOAD", dao.getMaterial("existing")!!.kind)
            val dir = java.io.File(ApplicationProvider.getApplicationContext<Application>().noBackupFilesDir, "learning_workspace/" + goal.id)
            assertEquals(0, dir.listFiles()!!.size)
        }
    }

    @Test fun verifierBudgetIncludesAllHeadersAndExcludesSnippetsAndUnseenText() = runBlocking {
        val goal = engine.createDraft()
        val bodies = (1..5).associate { "page$it" to ("函数$it 共同的可验证材料。".repeat(800) + "末尾不能外传") }
        val pages = bodies.entries.mapIndexed { index, (id, text) -> candidate(goal.id, id, text, 50, partial = index == 0) }
        val pending = PendingResearch(LearningResearchResult(pages, ""), bodies)
        val packet = LearningEvidencePolicy.forReview("函数", pending)
        assertEquals(4, packet.sources.size)
        assertTrue(packet.text.length in 1..5_500)
        assertFalse(packet.text.contains("page1.edu"))
        assertFalse(packet.text.contains("末尾不能外传"))
        assertTrue(packet.sources.all { packet.text.contains(it.third) })
        model.handler = { role, prompt ->
            assertEquals(LearningAgentRole.REVIEWER, role)
            assertTrue(prompt.endsWith(packet.text))
            Json.encodeToString(EvidenceReview("CONVERGENT", "",
                listOf(EvidenceFinding("新说法", listOf("S1", "S2"), true, quotes = mapOf("S1" to "末尾不能外传", "S2" to "末尾不能外传")))))
        }
        val result = engine.reviewResearch("函数", pending) { }
        assertEquals(1, model.calls.size)
        assertTrue(model.calls.single().second.endsWith(packet.text))
        assertEquals(LearningEvidencePolicy.INSUFFICIENT, result.review!!.status)
        assertEquals(5, dao.materials(goal.id).size)
    }

    private suspend fun activate(): LearningDayItem {
        val id = engine.createDraft().id
        engine.sendMessage(id, "我想学会函数").getOrThrow()
        assertEquals("READY", dao.getGoal(id)?.status)
        engine.confirmGoal(id).getOrThrow()
        return dao.allDayItems().single { it.goalId == id }
    }

    @Test fun conversationToMasteryReviewAndRepair() = runBlocking {
        val item = activate()
        val open = engine.startLesson(item.goalId, item.unitId, item.id).getOrThrow()
        val answers = LessonAnswers("限制同一个输入", "允许同名，仍是函数")
        assertTrue(engine.saveAnswerDraft(open, answers))
        val resumed = app.school(model).startLesson(item.goalId, item.unitId, item.id).getOrThrow()
        assertEquals(answers.recall, resumed.unit.draftRecall)
        assertEquals(1, model.calls.count { it.first == LearningAgentRole.TEACHER })
        val score = engine.submitAssessment(item.goalId, item.unitId, item.id, answers.recall, answers.transfer, 80).getOrThrow()
        assertTrue(score.assessment.passed)
        assertEquals(91, score.assessment.score)
        assertFalse(engine.saveAnswerDraft(open, answers))
        assertTrue(engine.submitAssessment(item.goalId, item.unitId, item.id, "again", "again", 90).isFailure)
        assertEquals(1, model.calls.count { it.first == LearningAgentRole.EXAMINER })
        val review = dao.allDayItems().single { it.kind == "REVIEW" }
        assertTrue(review.dateIso > LocalDate.now().toString())
        assertTrue(engine.startLesson(item.goalId, item.unitId, review.id).isFailure)
        dao.updateDayItem(review.copy(dateIso = LocalDate.now().toString()))
        val test = engine.startLesson(item.goalId, item.unitId, review.id).getOrThrow()
        assertTrue(test.lesson.closedBook)
        assertTrue(runCatching { engine.explainSlide(test, test.lesson.coreIdea, true) }.isFailure)
        grade = grade.copy(transferScore = 50, mistakeTypes = listOf("TRANSFER_GAP"))
        val fail = engine.submitAssessment(item.goalId, item.unitId, review.id, "定义", "不会", 100).getOrThrow()
        assertFalse(fail.assessment.passed)
        assertTrue(fail.nextMessage.contains("换场景应用"))
        val repair = engine.startLesson(item.goalId, item.unitId, review.id).getOrThrow()
        assertFalse(repair.lesson.closedBook)
        assertTrue(model.calls.last().second.contains("新旧场景"))
        grade = LearningGrade(90, 89, 90, 90, "重新通过")
        engine.submitAssessment(item.goalId, item.unitId, review.id, "回答", "正确", 60).getOrThrow()
        val state = requireNotNull(dao.getUnit(item.unitId))
        assertEquals(3, state.reviewCount)
        assertEquals(1, state.lapses)
        assertEquals(1, state.intervalDays)
        assertEquals(1, dao.allDayItems().count { it.kind == "REVIEW" && it.status == "PLANNED" })
    }

    @Test fun supplementalTeachingCannotSeeTheKeyOrDraftAndDoesNotMutateALesson() = runBlocking {
        val item = activate()
        val lesson = engine.startLesson(item.goalId, item.unitId, item.id).getOrThrow()
        val answers = LessonAnswers("个人草稿甲", "个人草稿乙")
        engine.saveAnswerDraft(lesson, answers)
        val before = dao.getUnit(item.unitId)
        model.handler = { role, request ->
            assertEquals(LearningAgentRole.TEACHER, role)
            assertFalse(request.contains(answers.recall) || request.contains(lesson.lesson.expectedAnswer))
            "新的生活例子"
        }
        assertEquals("新的生活例子", engine.explainSlide(lesson, lesson.lesson.coreIdea, true))
        assertTrue(runCatching { engine.explainSlide(lesson, lesson.lesson.expectedAnswer, true) }.isFailure)
        assertEquals(before, dao.getUnit(item.unitId))
        assertTrue(dao.allAssessments().isEmpty())
    }

    @Test fun duplicateUploadIgnoresASecondFilenameAndUsesOnePrivateCopy() = runBlocking {
        val goal = engine.createDraft()
        val context = ApplicationProvider.getApplicationContext<Application>()
        val content = java.io.File(context.cacheDir, "sample.txt").apply { writeText("函数的定义与练习".repeat(80)) }
        val upload = com.chronos.ai.ai.ChatAttachment(android.net.Uri.fromFile(content).toString(), "资料.txt", "text/plain", false)
        val first = engine.addMaterial(goal.id, upload).getOrThrow()
        val second = engine.addMaterial(goal.id, upload.copy(displayName = "重复".repeat(160) + ".txt")).getOrThrow()
        assertEquals(first.id, second.id)
        assertEquals(first.workspacePath, second.workspacePath)
        val dir = java.io.File(context.noBackupFilesDir, "learning_workspace/" + goal.id)
        assertEquals(2, dir.listFiles()?.size)
        assertEquals(1, dao.allMaterials().size)
        assertTrue(dao.messages(goal.id).isEmpty())
        assertTrue(engine.deleteMaterial(first.id))
        assertEquals(0, dir.listFiles()?.size)
    }

    @Test fun aLessonOpensItsExactExcerptLocallyAndRejectsAnUnrelatedOrReplacedSource() = runBlocking {
        val item = activate()
        val text = "映射给每个输入唯一的输出。" + "其他资料。".repeat(200)
        val source = candidate(item.goalId, "course", text, 20)
        val page = engine.reviewResearch("映射", PendingResearch(LearningResearchResult(listOf(source), ""),
            mapOf(source.id to text))) { }.materials.single()
        model.handler = { _, _ -> Json.encodeToString(sampleLesson().copy(sourceIds = listOf("S1"))) }
        val classroom = engine.startLesson(item.goalId, item.unitId, item.id).getOrThrow()
        val ref = classroom.lesson.sources.single()
        val calls = model.calls.size
        assertEquals("映射给每个输入唯一的输出。", engine.inspectSource(classroom, ref))
        assertFalse(classroom.unit.lessonJson.contains("映射给每个输入唯一的输出。"))
        assertTrue(runCatching { engine.inspectSource(classroom, ref.copy(materialId = "other")) }.isFailure)
        assertTrue(runCatching { engine.inspectSource(classroom.copy(lesson = classroom.lesson.copy(closedBook = true)), ref) }.isFailure)
        val body = "映射的新定义与例子。"
        val replacement = candidate(item.goalId, page.id, body, 21)
        engine.reviewResearch("映射", PendingResearch(LearningResearchResult(listOf(replacement), ""), mapOf(page.id to body))) { }
        assertTrue(runCatching { engine.inspectSource(classroom, ref) }.isFailure)
        assertEquals(calls, model.calls.size)
    }

    @Test fun failedNetworkNeverBecomesRemedialLessonOrAutomaticSecondPost() = runBlocking {
        val item = activate()
        model.handler = { _, _ -> throw IOException("offline") }
        assertTrue(engine.startLesson(item.goalId, item.unitId, item.id).isFailure)
        assertEquals(1, model.calls.count { it.first == LearningAgentRole.TEACHER })
        assertEquals(item, dao.getDayItem(item.id))
        assertTrue(dao.allAssessments().isEmpty())
    }

    @Test fun uncertainExaminerKeepsTheDraftAndDoesNotCountAFailedRecall() = runBlocking {
        val item = activate()
        val lesson = engine.startLesson(item.goalId, item.unitId, item.id).getOrThrow()
        val answers = LessonAnswers("答案甲", "答案乙")
        assertTrue(engine.saveAnswerDraft(lesson, answers))
        grade = grade.copy(confidence = 42)
        val gradeAttempt = engine.submitAssessment(item.goalId, item.unitId, item.id, answers.recall, answers.transfer, 85)
        assertTrue(gradeAttempt.exceptionOrNull()?.message.orEmpty().contains("把握不足"))
        val current = requireNotNull(dao.getUnit(item.unitId))
        assertEquals(0, current.reviewCount)
        assertEquals(0, current.lapses)
        assertEquals(answers.transfer, current.draftTransfer)
        assertTrue(dao.allAssessments().isEmpty())
        grade = grade.copy(confidence = 96)
        val judged = engine.submitAssessment(item.goalId, item.unitId, item.id, answers.recall, answers.transfer, 85).getOrThrow()
        assertTrue(judged.assessment.passed)
        assertEquals(1, dao.allAssessments().size)
    }

    @Test fun aCandidateExcerptDoesNotRequireInventedCitations() = runBlocking {
        val item = activate()
        val path = app.learningMaterialWorkspace.restoreExtracted("material", "映射与函数的历史背景，未提供本题需要的定义。")
        dao.putMaterial(LearningMaterial("material", item.goalId, "本机私有文件名.txt", "UPLOAD", path, path, contentHash = "test"))
        model.handler = { _, _ -> Json.encodeToString(sampleLesson().copy(sourceLimit = "工作区只有历史背景。")) }
        val lesson = engine.startLesson(item.goalId, item.unitId, item.id).getOrThrow().lesson
        assertTrue(lesson.sources.isEmpty())
        assertEquals("工作区只有历史背景。", lesson.sourceLimit)
    }

    @Test fun malformedLessonGetsOneRepairAndNoSecretsInRetry() = runBlocking {
        val item = activate()
        var calls = 0
        model.handler = { _, prompt ->
            assertFalse(prompt.contains("private-field"))
            if (calls++ == 0) "{not valid private-field}" else Json.encodeToString(sampleLesson())
        }
        val result = engine.startLesson(item.goalId, item.unitId, item.id).getOrThrow()
        assertEquals(2, calls)
        assertEquals(sampleLesson().title, result.lesson.title)
    }

    @Test fun missedAndPartialPracticePreserveAmountAndStillRequireExam() = runBlocking {
        val item = activate()
        val before = item.copy(dateIso = LocalDate.now().minusDays(1).toString())
        dao.updateDayItem(before)
        engine.reviewDayItem(item.id, StudyItemStatus.PARTIAL, 2).getOrThrow()
        val changed = requireNotNull(dao.getDayItem(item.id))
        assertEquals(9, changed.durationMinutes)
        assertEquals(2, changed.completedCount)
        assertEquals("NEEDS_REPLAN", changed.status)
        assertTrue(engine.reviewDayItem(item.id, StudyItemStatus.COMPLETED, 5).isFailure)
        assertTrue(dao.allAssessments().isEmpty())
        engine.startLesson(item.goalId, item.unitId, item.id).getOrThrow()
        assertEquals("IN_PROGRESS", dao.getDayItem(item.id)?.status)
    }

    @Test fun localRecapBoundsTheWeekAndClearsResolvedMistakesWithoutAnotherModelCall() = runBlocking {
        val row = activate()
        val today = LocalDate.now()
        val start = today.minusDays(6).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        suspend fun record(at: Long, passed: Boolean, json: String = "[]") {
            dao.putAssessment(LearningAssessment(goalId = row.goalId, unitId = row.unitId,
                recallAnswer = "不应加载全部答案", transferAnswer = "不应加载全部答案",
                score = if (passed) 80 else 55, passed = passed,
                feedback = "本地检验记录", evidenceJson = json, createdAt = at))
        }
        record(start - 1, false)
        record(start, false)
        val miss = LearningGrade(80, 30, 55, 91, "请举例", mistakeTypes = listOf("TRANSFER_GAP"))
        record(start + 10, false, Json.encodeToString(miss))
        val first = engine.observeSnapshot(row.goalId, today).first().recap!!
        assertEquals(2, first.checks.size)
        assertEquals(listOf("映射"), first.needsPractice)
        assertEquals("换场景应用", first.checks.first().exercise)
        assertEquals(30, first.checks.first().transfer)
        assertNull(first.checks.last().recall)
        val tomorrow = today.plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        record(tomorrow - 1, true)
        record(tomorrow, false)
        val summary = engine.observeSnapshot(row.goalId, today).first().recap!!
        assertEquals(2, summary.studyDays)
        assertEquals(3, summary.checks.size)
        assertEquals(1, summary.passes)
        assertEquals(1, summary.repairedUnits)
        assertTrue(summary.needsPractice.isEmpty())
        assertFalse(summary.toString().contains("不应加载全部答案"))
        assertEquals(1, model.calls.size)
        assertNull(engine.observeSnapshot(engine.createDraft().id, today).first().recap)
    }

    @Test fun noFalseStartWhenDeadlineAlreadyAtCapacity() = runBlocking {
        val item = activate()
        dao.updateDayItem(item.copy(status = "IN_PROGRESS", durationMinutes = 90))
        val draft = engine.createDraft().id
        engine.sendMessage(draft, "另一个目标").getOrThrow()
        engine.reviseGoal(draft, 4, LocalDate.now())
        assertTrue(engine.confirmGoal(draft).isFailure)
        assertEquals("READY", dao.getGoal(draft)?.status)
        assertEquals(90, dao.getDayItem(item.id)?.durationMinutes)
    }

    @Test fun aLateConfirmationCannotCreateOverdueHomeworkAndDoesNotAskTheModelAgain() = runBlocking {
        val draft = engine.createDraft()
        engine.sendMessage(draft.id, "从零入门").getOrThrow()
        val proposal = dao.allDayItems().single()
        dao.updateDayItem(proposal.copy(dateIso = LocalDate.now().minusDays(2).toString()))
        engine.confirmGoal(draft.id).getOrThrow()
        val confirmed = dao.allDayItems().single()
        assertEquals(LocalDate.now().toString(), confirmed.dateIso)
        assertNull(confirmed.startMinute)
        assertEquals(1, model.calls.size)
        assertEquals("ACTIVE", dao.getGoal(draft.id)!!.status)
    }

    @Test fun jointPreviewWarnsBeforeConfirmationAndDoesNotMoveOldWork() = runBlocking {
        val today = LocalDate.now()
        val first = activate()
        val active = dao.getGoal(first.goalId)!!.copy(targetDate = today.toString(), title = "原有课程")
        dao.updateGoal(active)
        val old = first.copy(durationMinutes = 85)
        dao.updateDayItem(old)
        val next = engine.createDraft()
        model.handler = { _, _ -> Json.encodeToString(plan.copy(title = "速学", priority = 4, targetDate = today.toString())) }
        val response = engine.sendMessage(next.id, "今天要学会").getOrThrow()
        assertTrue(response.contains("原有课程"))
        assertEquals("AT_RISK", dao.getGoal(next.id)!!.projectedRisk)
        assertEquals(listOf(old), dao.allDayItems())
        assertEquals(active, dao.getGoal(active.id))
        assertTrue(engine.confirmGoal(next.id).isFailure)
        assertEquals(listOf(old), dao.allDayItems())
        engine.reviseGoal(next.id, 2, today.plusDays(1))
        assertEquals("ON_TRACK", dao.getGoal(next.id)!!.projectedRisk)
        assertEquals(old, dao.getDayItem(old.id))
        engine.confirmGoal(next.id).getOrThrow()
        assertEquals(today.plusDays(1).toString(), dao.allDayItems().single { it.goalId == next.id }.dateIso)
        assertEquals(2, model.calls.size)
    }

    @Test fun sharedPreviewExplainsChangesAndOnlyMovesOtherWorkAfterConsent() = runBlocking {
        val first = activate()
        val old = first.copy(durationMinutes = 85)
        dao.updateDayItem(old)
        val next = engine.createDraft()
        model.handler = { _, _ -> Json.encodeToString(plan.copy(title = "限时学习", targetDate = LocalDate.now().toString())) }
        val response = engine.sendMessage(next.id, "今天学").getOrThrow()
        assertTrue(response.contains("确认后将调整"))
        assertEquals(old, dao.getDayItem(old.id))
        engine.confirmGoal(next.id).getOrThrow()
        assertTrue(dao.getDayItem(old.id)!!.dateIso > LocalDate.now().toString())
        assertEquals(100, dao.allDayItems().sumOf { it.durationMinutes })
    }
}
