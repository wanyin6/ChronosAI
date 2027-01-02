package com.chronos.ai.ui.school

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import com.chronos.ai.school.LessonAnswers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.chronos.ai.ai.ChatAttachment
import com.chronos.ai.school.LearningGoal
import com.chronos.ai.school.LearningLoad
import com.chronos.ai.school.LearningGradeResult
import com.chronos.ai.school.LearningDayItem
import com.chronos.ai.school.LearningLessonResult
import com.chronos.ai.school.LearningSchoolEngine
import com.chronos.ai.school.LearningSchoolSnapshot
import com.chronos.ai.school.StudyItemStatus
import com.chronos.ai.school.streamedJsonString
import com.chronos.ai.data.local.datastore.AppConfig
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate

data class LearningSchoolUiState(
    val config: AppConfig = AppConfig(),
    val setupGuidance: String? = null,
    val goals: List<LearningGoal> = emptyList(),
    val dailyLoads: List<LearningLoad> = emptyList(),
    val calendarNote: String? = null,
    val selectedGoalId: String? = null,
    val snapshot: LearningSchoolSnapshot = LearningSchoolSnapshot(),
    val busy: Boolean = false,
    val busySinceMillis: Long = 0L,
    val stage: String = "",
    val streamedCharacters: Int = 0,
    val streamPreview: String = "",
    val error: String? = null,
    val lesson: LearningLessonResult? = null,
    val answers: LessonAnswers = LessonAnswers("", ""),
    val savingDraft: Boolean = false,
    val lastGrade: LearningGradeResult? = null,
    val notice: String? = null
)

class LearningSchoolViewModel(private val engine: LearningSchoolEngine) : ViewModel() {
    private val _state = MutableStateFlow(LearningSchoolUiState())
    val state: StateFlow<LearningSchoolUiState> = _state.asStateFlow()
    private var snapshotJob: Job? = null
    private var workJob: Job? = null
    private var draftWriteJob: Job? = null
    private val draftLock = Mutex()
    val desktop = ComputerClassController(viewModelScope, { state.value.answers }, ::saveAnswerDraft)

    private var initialSelection = true
    private val localDay = flow {
        while (true) {
            emit(LocalDate.now())
            kotlinx.coroutines.delay(30_000)
        }
    }.distinctUntilChanged()

    init {
        viewModelScope.launch {
            localDay.collectLatest { date ->
                engine.observeLoad(date).collectLatest { loads -> _state.update { it.copy(dailyLoads = loads) } }
            }
        }
        viewModelScope.launch {
            combine(engine.observeCalendarChanges(), localDay) { _, date -> date }.collectLatest {
                // Batch a course import or a group of task edits. Do not move a lesson while it opens.
                kotlinx.coroutines.delay(500)
                state.first { !it.busy && it.lesson == null }
                val note = try {
                    engine.refreshCalendar()
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { "日程正在变化，已保留原计划。可手动重排。" }
                _state.update { it.copy(calendarNote = note) }
            }
        }
        viewModelScope.launch {
            engine.observeConfig().collectLatest { config ->
                _state.update { it.copy(config = config, setupGuidance = engine.setupGuidance(config)) }
            }
        }
        viewModelScope.launch {
            engine.observeGoals().collectLatest { goals ->
                _state.update { it.copy(goals = goals) }
                if (initialSelection && !_state.value.busy) selectGoal(goals.firstOrNull()?.id)
                initialSelection = false
            }
        }
    }

    fun selectGoal(id: String?) {
        if (_state.value.selectedGoalId == id && id != null) return
        if (_state.value.busy) return
        bindGoal(id)
    }

    private fun bindGoal(id: String?) {
        closeLesson()
        snapshotJob?.cancel()
        _state.update { it.copy(selectedGoalId = id, snapshot = LearningSchoolSnapshot(), lesson = null, lastGrade = null, error = null, notice = null) }
        if (id != null) snapshotJob = viewModelScope.launch {
            localDay.collectLatest { date ->
                engine.observeSnapshot(id, date).collectLatest { snap -> _state.update { it.copy(snapshot = snap) } }
            }
        }
    }

    fun sendMessage(raw: String) {
        val text = raw.trim()
        if (text.isBlank() || _state.value.busy) return
        launchWork {
            _state.update { it.copy(busy = true, stage = "正在准备对话", streamedCharacters = 0, streamPreview = "", error = null, lesson = null) }
            try {
                var id = _state.value.selectedGoalId
                if (id == null) {
                    id = engine.createDraft().id
                    bindGoal(id)
                }
                engine.sendMessage(
                    id, text,
                    onStage = { stage -> _state.update { it.copy(stage = stage) } },
                    onOutput = { output ->
                        _state.update { it.copy(streamedCharacters = output.length, streamPreview = streamedJsonString(output, "reply").take(1_500)) }
                    }
                )
                    .onFailure { error ->
                        _state.update {
                            val fragment = if (it.streamPreview.isNotBlank()) "\n\n老师的回复片段（未生成计划）\n" + it.streamPreview else ""
                            it.copy(error = (error.message ?: "老师暂时没有回应") + fragment)
                        }
                    }
            } catch (_: CancellationException) {
                throw CancellationException()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _state.update { it.copy(error = error.message ?: "没有完成本次操作") }
            } finally {
                _state.update { it.copy(busy = false, busySinceMillis = 0L, stage = "") }
            }
        }
    }

    fun addMaterial(attachment: ChatAttachment) {
        if (_state.value.busy) return
        launchWork {
            _state.update { it.copy(busy = true, stage = "资料保存在本机并提取文字", error = null) }
            try {
                var id = _state.value.selectedGoalId
                if (id == null) {
                    id = engine.createDraft().id
                    bindGoal(id)
                }
                engine.addMaterial(id, attachment).onFailure { error ->
                    _state.update { it.copy(error = error.message ?: "添加资料失败") }
                }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _state.update { it.copy(error = error.message ?: "添加资料失败") }
            } finally {
                _state.update { it.copy(busy = false, busySinceMillis = 0L, stage = "") }
            }
        }
    }

    fun removeMaterial(id: String) {
        if (_state.value.busy) return
        launchWork {
            _state.update { it.copy(busy = true, stage = "正在从本地工作区移除资料", error = null) }
            try {
                if (engine.deleteMaterial(id)) _state.update { it.copy(notice = "资料已从本地工作区和课程目录移除。") }
                else _state.update { it.copy(error = "资料删除失败，请重试") }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _state.update { it.copy(error = error.message ?: "资料删除失败") }
            } finally { _state.update { it.copy(busy = false, busySinceMillis = 0L, stage = "") } }
        }
    }

    fun deleteGoal(id: String) {
        val before = _state.value
        if (before.busy || before.goals.none { it.id == id }) return
        launchWork {
            _state.update { it.copy(busy = true, stage = "正在删除学习目标及其数据", error = null) }
            try {
                val message = engine.deleteGoal(id)
                val latest = _state.value
                val next = latest.goals.firstOrNull { it.id != id }?.id
                if (latest.selectedGoalId == id) bindGoal(next)
                _state.update { it.copy(notice = message) }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _state.update { it.copy(error = error.message ?: "学习目标删除失败") }
            } finally {
                _state.update { it.copy(busy = false, busySinceMillis = 0L, stage = "") }
            }
        }
    }

    fun adjust() = runWithStage("重新计算每天的学习量") { id ->
        val message = engine.reflow(id)
        _state.update { it.copy(notice = message) }
    }

    fun reviseGoal(priority: Int, deadline: LocalDate?) = runWithStage("更新所有目标的学习量") { id ->
        val notice = engine.reviseGoal(id, priority, deadline)
        _state.update { it.copy(notice = notice) }
    }

    fun refreshResearch() = runWithStage("查找原始公告与参考资料") { id ->
        val notice = engine.refreshResearch(id) { step -> _state.update { it.copy(stage = step) } }
        _state.update { it.copy(notice = notice) }
    }

    fun setCompatibility(enabled: Boolean) = viewModelScope.launch { engine.setCompatibility(enabled) }
    fun toggleSearch() = engine.toggleSearch(viewModelScope)

    fun confirmPlan() = runWithStage("启动课程并平衡所有目标") { id ->
        val message = engine.confirmGoal(id).getOrThrow()
        _state.update { it.copy(notice = message) }
    }

    fun startLesson(itemId: String? = null) {
        val current = _state.value
        if (current.busy || current.lesson != null) return
        val goalId = current.selectedGoalId ?: return
        val today = LocalDate.now().toString()
        val item = if (itemId != null) {
            current.snapshot.todayItems.firstOrNull { it.id == itemId && it.dateIso <= today }
        } else {
            current.snapshot.todayItems
                .filter { it.dateIso <= today && it.status in setOf("PLANNED", "IN_PROGRESS", "PARTIAL", "NEEDS_REPLAN") }
                .sortedWith(compareByDescending<LearningDayItem> { it.kind == "REVIEW" }.thenBy { it.dateIso })
                .firstOrNull()
        }
        if (itemId != null && item == null) {
            _state.update { it.copy(error = "只能开始今天或逾期的学习项，未来日期的任务请到当天再学") }
            return
        }
        val unit = item?.let { chosen -> current.snapshot.units.firstOrNull { it.id == chosen.unitId } }
        if (unit == null) {
            _state.update { it.copy(error = "今天没有已解锁的新课或到期复习") }
            return
        }
        launchWork {
            _state.update { it.copy(busy = true, stage = "课堂准备中", streamedCharacters = 0, streamPreview = "", error = null, lastGrade = null) }
            try {
                val result = engine.startLesson(
                    goalId, unit.id, item?.id,
                    onStage = { stage -> _state.update { it.copy(stage = stage) } },
                    onOutput = { output ->
                        _state.update { it.copy(streamedCharacters = output.length, streamPreview = streamedJsonString(output, "coreIdea").take(1_500)) }
                    }
                ).getOrThrow()
                _state.update { it.copy(lesson = result, answers = LessonAnswers(result.unit.draftRecall, result.unit.draftTransfer), savingDraft = false) }
            } catch (_: CancellationException) {
                throw CancellationException()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _state.update { it.copy(error = error.message ?: "课程生成失败") }
            } finally {
                _state.update { it.copy(busy = false, busySinceMillis = 0L, stage = "") }
            }
        }
    }

    internal suspend fun explainSlide(page: LessonStep, example: Boolean): String =
        engine.explainSlide(requireNotNull(state.value.lesson), page.text, example)

    internal suspend fun inspectSource(ref: com.chronos.ai.school.LearningSourceRef): String =
        engine.inspectSource(requireNotNull(state.value.lesson), ref)

    fun submitAnswers(recall: String, transfer: String, confidence: Int) {
        val current = _state.value
        val goalId = current.selectedGoalId ?: return
        val lesson = current.lesson ?: return
        if (current.busy || desktop.state.value.conflict != null || current.answers != LessonAnswers(recall, transfer)) return
        val unitId = lesson.unit.id
        val itemId = lesson.dayItemId ?: return
        desktop.disconnect()
        draftWriteJob?.cancel()
        launchWork {
            _state.update { it.copy(busy = true, stage = "考官正在按标准检查答案", streamedCharacters = 0, streamPreview = "", error = null) }
            try {
                check(writeDraft(lesson, current.answers)) { "课堂已经更新，请重新进入" }
                val result = engine.submitAssessment(
                    goalId, unitId, itemId, recall, transfer, confidence,
                    onStage = { stage -> _state.update { it.copy(stage = stage) } },
                    onOutput = { output ->
                        _state.update { it.copy(streamedCharacters = output.length, streamPreview = streamedJsonString(output, "feedback").take(1_500)) }
                    }
                ).getOrThrow()
                _state.update { it.copy(lastGrade = result, lesson = null, answers = LessonAnswers("", ""), savingDraft = false, notice = null) }
            } catch (_: CancellationException) {
                throw CancellationException()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _state.update { it.copy(error = error.message ?: "评分没有完成，作答草稿仍在本页") }
            } finally {
                _state.update { it.copy(busy = false, busySinceMillis = 0L, stage = "") }
            }
        }
    }

    fun saveAnswerDraft(answers: LessonAnswers) {
        val current = _state.value
        if (current.lesson == null || current.busy || current.answers == answers) return
        _state.update { it.copy(answers = answers, savingDraft = true) }
        queueDraft(200)
    }

    fun flushDraft() = queueDraft(0)

    private fun queueDraft(wait: Long) {
        val current = state.value
        val lesson = current.lesson ?: return
        if (!current.savingDraft || current.busy) return
        draftWriteJob?.cancel()
        draftWriteJob = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            if (wait > 0) kotlinx.coroutines.delay(wait)
            withContext(NonCancellable) {
                if (!runCatching { writeDraft(lesson, current.answers) }.getOrDefault(false)) {
                    _state.update { if (it.lesson === lesson) it.copy(error = "草稿未能写入本机，请保留当前页面。") else it }
                }
            }
        }
    }

    private suspend fun writeDraft(lesson: LearningLessonResult, answers: LessonAnswers): Boolean = draftLock.withLock {
        engine.saveAnswerDraft(lesson, answers).also { saved ->
            if (saved) _state.update { current ->
                if (current.lesson === lesson && current.answers == answers) current.copy(savingDraft = false) else current
            }
        }
    }

    fun markItem(itemId: String, status: StudyItemStatus) {
        reviewItem(itemId, status, null)
    }

    fun reviewItem(itemId: String, status: StudyItemStatus, completedCount: Int? = null) {
        if (_state.value.busy) return
        launchWork {
            _state.update { it.copy(busy = true, stage = "正在核对实际完成量", error = null, notice = null) }
            try {
                val message = engine.reviewDayItem(itemId, status, completedCount).getOrThrow()
                _state.update { it.copy(notice = message) }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _state.update { it.copy(error = error.message ?: "补记失败") }
            } finally { _state.update { it.copy(busy = false, busySinceMillis = 0L, stage = "") } }
        }
    }

    fun restoreItem(row: com.chronos.ai.school.LearningDayItem) = runWithStage("恢复学习安排") { id ->
        val result = engine.restoreItem(id, row)
        _state.update { it.copy(notice = result) }
    }

    fun removePlannedItem(itemId: String) {
        if (_state.value.busy) return
        launchWork {
            _state.update { it.copy(busy = true, stage = "正在移除这次学习安排", error = null) }
            try {
                val result = engine.removePlannedItem(itemId)
                _state.update { it.copy(notice = result) }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _state.update { it.copy(error = error.message ?: "未能移除这次任务") }
            } finally {
                _state.update { it.copy(busy = false, busySinceMillis = 0L, stage = "") }
            }
        }
    }

    fun cancelCurrent() {
        workJob?.cancel()
        _state.update { it.copy(stage = "正在停止", error = null, notice = "已停止等待。已保存的资料、对话和作答草稿仍保留。") }
    }

    fun closeLesson() {
        desktop.disconnect()
        flushDraft()
        _state.update { it.copy(lesson = null, lastGrade = null, notice = null, answers = LessonAnswers("", ""), savingDraft = false) }
    }

    override fun onCleared() { desktop.disconnect() }
    fun clearError() = _state.update { it.copy(error = null) }
    fun clearNotice() = _state.update { it.copy(notice = null) }
    fun startAnotherGoal() = selectGoal(null)

    private fun runWithStage(stage: String, action: suspend (String) -> Unit) {
        val id = _state.value.selectedGoalId ?: return
        launchWork {
            _state.update { it.copy(busy = true, stage = stage, streamedCharacters = 0, error = null) }
            try { action(id) } catch (e: CancellationException) { throw e } catch (error: Throwable) {
                _state.update { it.copy(error = error.message ?: "操作失败") }
            } finally {
                _state.update { it.copy(busy = false, busySinceMillis = 0L, stage = "") }
            }
        }
    }

    private fun launchWork(block: suspend () -> Unit) {
        if (workJob?.isCompleted == false || state.value.busy) return
        workJob = viewModelScope.launch {
            _state.update { it.copy(streamPreview = "", streamedCharacters = 0, notice = null, busySinceMillis = SystemClock.elapsedRealtime()) }
            try { block() } finally {
                _state.update { it.copy(busy = false, busySinceMillis = 0L, stage = "") }
            }
        }
    }

    class Factory(private val engine: LearningSchoolEngine) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = LearningSchoolViewModel(engine) as T
    }
}
