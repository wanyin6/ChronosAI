package com.chronos.ai.ui.school

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.chronos.ai.ai.ChatAttachment
import com.chronos.ai.school.LearningGoal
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate

data class LearningSchoolUiState(
    val config: AppConfig = AppConfig(),
    val setupGuidance: String? = null,
    val goals: List<LearningGoal> = emptyList(),
    val selectedGoalId: String? = null,
    val snapshot: LearningSchoolSnapshot = LearningSchoolSnapshot(),
    val busy: Boolean = false,
    val busySinceMillis: Long = 0L,
    val stage: String = "",
    val streamedCharacters: Int = 0,
    val streamPreview: String = "",
    val error: String? = null,
    val lesson: LearningLessonResult? = null,
    val lastGrade: LearningGradeResult? = null,
    val notice: String? = null
)

class LearningSchoolViewModel(private val engine: LearningSchoolEngine) : ViewModel() {
    private val _state = MutableStateFlow(LearningSchoolUiState())
    val state: StateFlow<LearningSchoolUiState> = _state.asStateFlow()
    private var snapshotJob: Job? = null
    private var workJob: Job? = null

    private var initialSelection = true

    init {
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
        snapshotJob?.cancel()
        _state.update { it.copy(selectedGoalId = id, snapshot = LearningSchoolSnapshot(), lesson = null, lastGrade = null, error = null, notice = null) }
        if (id != null) snapshotJob = viewModelScope.launch {
            kotlinx.coroutines.flow.flow {
                while (true) {
                    emit(LocalDate.now())
                    kotlinx.coroutines.delay(30_000)
                }
            }.distinctUntilChanged().collectLatest { date ->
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
                    .onFailure { error -> _state.update { it.copy(error = error.message ?: "老师暂时没有回应") } }
            } catch (_: CancellationException) {
                throw CancellationException()
            } catch (error: Throwable) {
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
                _state.update { it.copy(error = error.message ?: "资料删除失败") }
            } finally { _state.update { it.copy(busy = false, busySinceMillis = 0L, stage = "") } }
        }
    }

    fun adjust() = runWithStage("重新计算每天的学习量") { id ->
        val message = engine.reflow(id)
        _state.update { it.copy(notice = message) }
    }

    fun toggleSearch() = engine.toggleSearch(viewModelScope)

    fun confirmPlan() = runWithStage("启动课程") { id -> engine.confirmGoal(id).getOrThrow() }

    fun startLesson(itemId: String? = null) {
        val current = _state.value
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
                _state.update { it.copy(lesson = result) }
            } catch (_: CancellationException) {
                throw CancellationException()
            } catch (error: Throwable) {
                _state.update { it.copy(error = error.message ?: "课程生成失败") }
            } finally {
                _state.update { it.copy(busy = false, busySinceMillis = 0L, stage = "") }
            }
        }
    }

    fun submitAnswers(recall: String, transfer: String, confidence: Int) {
        val current = _state.value
        val goalId = current.selectedGoalId ?: return
        val unitId = current.lesson?.unit?.id ?: return
        val itemId = current.lesson?.dayItemId ?: current.snapshot.todayItems.firstOrNull { it.unitId == unitId && it.dateIso <= LocalDate.now().toString() }?.id
        launchWork {
            _state.update { it.copy(busy = true, stage = "考官正在按标准检查答案", streamedCharacters = 0, streamPreview = "", error = null) }
            try {
                val result = engine.submitAssessment(
                    goalId, unitId, itemId, recall, transfer, confidence,
                    onStage = { stage -> _state.update { it.copy(stage = stage) } },
                    onOutput = { output ->
                        _state.update { it.copy(streamedCharacters = output.length, streamPreview = streamedJsonString(output, "feedback").take(1_500)) }
                    }
                ).getOrThrow()
                _state.update { it.copy(lastGrade = result, lesson = null) }
            } catch (_: CancellationException) {
                throw CancellationException()
            } catch (error: Throwable) {
                _state.update { it.copy(error = error.message ?: "评分没有完成，作答草稿仍在本页") }
            } finally {
                _state.update { it.copy(busy = false, busySinceMillis = 0L, stage = "") }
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
                _state.update { it.copy(error = error.message ?: "补记失败") }
            } finally { _state.update { it.copy(busy = false, busySinceMillis = 0L, stage = "") } }
        }
    }

    fun cancelCurrent() {
        workJob?.cancel()
        _state.update { it.copy(busy = false, busySinceMillis = 0L, stage = "", notice = "已停止等待。已经保存的资料、对话和作答草稿不会丢失。") }
    }

    fun closeLesson() = _state.update { it.copy(lesson = null, lastGrade = null, notice = null) }
    fun clearError() = _state.update { it.copy(error = null) }
    fun clearNotice() = _state.update { it.copy(notice = null) }
    fun startAnotherGoal() = selectGoal(null)

    private fun runWithStage(stage: String, action: suspend (String) -> Unit) {
        val id = _state.value.selectedGoalId ?: return
        launchWork {
            _state.update { it.copy(busy = true, stage = stage, streamedCharacters = 0, error = null) }
            try { action(id) } catch (error: Throwable) {
                _state.update { it.copy(error = error.message ?: "操作失败") }
            } finally {
                _state.update { it.copy(busy = false, busySinceMillis = 0L, stage = "") }
            }
        }
    }

    private fun launchWork(block: suspend () -> Unit) {
        if (workJob?.isCompleted == false) return
        workJob = viewModelScope.launch {
            _state.update { it.copy(streamPreview = "", streamedCharacters = 0, notice = null, busySinceMillis = System.currentTimeMillis()) }
            block()
        }
    }

    class Factory(private val engine: LearningSchoolEngine) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = LearningSchoolViewModel(engine) as T
    }
}
