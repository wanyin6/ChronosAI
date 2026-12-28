package com.chronos.ai.school

import com.chronos.ai.ai.ChatAttachment
import com.chronos.ai.data.local.datastore.AppPreferences
import com.chronos.ai.data.repository.DailyScheduleSnapshot
import com.chronos.ai.data.repository.ScheduleRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

@Serializable
data class LearningUnitDraft(
    val title: String = "", val outcome: String = "", val masteryCriteria: String = "",
    val metric: String = "", val targetCount: Int = 0, val estimateMinutes: Int = 0,
    val prerequisites: List<Int> = emptyList(), val conceptMap: List<String> = emptyList()
)

@Serializable
data class GoalCoachResponse(
    val ready: Boolean = false,
    val reply: String = "",
    val title: String = "",
    val outcome: String = "",
    val currentLevel: String = "",
    val targetDate: String? = null,
    val priority: Int = 2,
    val units: List<LearningUnitDraft> = emptyList()
)

@Serializable
data class LearningLesson(
    val title: String = "",
    val coreIdea: String = "",
    val analogy: String = "",
    val conceptMap: List<String> = emptyList(),
    val steps: List<String> = emptyList(),
    val workedExample: String = "",
    val commonMistake: String = "",
    val recallQuestion: String = "",
    val transferQuestion: String = "",
    val rubric: String = "",
    val expectedAnswer: String = "",
    /** Provenance only: the source excerpt itself stays in the local workspace. */
    val sources: List<LearningSourceRef> = emptyList()
)

@Serializable
data class LearningSourceRef(
    val materialId: String = "",
    val title: String = "",
    val locator: String = ""
)

@Serializable
data class LearningGrade(
    val recallScore: Int = 0,
    val transferScore: Int = 0,
    val score: Int = 0,
    val confidence: Int = 0,
    val feedback: String = "",
    val missingSkills: List<String> = emptyList(),
    val recommendedPractice: String = ""
)

data class LearningSchoolSnapshot(
    val messages: List<LearningMessage> = emptyList(),
    val units: List<LearningUnit> = emptyList(),
    val materials: List<LearningMaterial> = emptyList(),
    val todayItems: List<LearningDayItem> = emptyList()
)

data class LearningLessonResult(val unit: LearningUnit, val lesson: LearningLesson, val dayItemId: String? = null)
data class LearningGradeResult(val assessment: LearningAssessment, val nextMessage: String)

class LearningSchoolEngine(
    private val dao: LearningDao,
    private val schedule: ScheduleRepository,
    private val gateway: LearningModelGateway,
    private val research: LearningResearchService,
    private val workspace: LearningMaterialWorkspace,
    private val preferences: AppPreferences,
    private val contextAssembler: LearningContextAssembler = LearningContextAssembler(workspace),
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }
) {
    fun observeGoals(): Flow<List<LearningGoal>> = dao.observeGoals()
    fun observeConfig() = preferences.configFlow
    fun setupGuidance(config: com.chronos.ai.data.local.datastore.AppConfig): String? = gateway.setupGuidance(config)
    fun observeSnapshot(goalId: String, date: LocalDate = LocalDate.now()): Flow<LearningSchoolSnapshot> =
        kotlinx.coroutines.flow.combine(dao.observeMessages(goalId), dao.observeUnits(goalId), dao.observeMaterials(goalId), dao.observeItemsUpTo(goalId, date.toString())) { messages, units, allMaterials, day ->
            LearningSchoolSnapshot(messages, units.filter { it.goalId == goalId }, allMaterials.filter { it.goalId == goalId }, day.filter { it.goalId == goalId })
        }

    suspend fun createDraft(firstMessage: String? = null): LearningGoal {
        val goal = LearningGoal()
        dao.putGoal(goal)
        firstMessage?.takeIf { it.isNotBlank() }?.let { sendMessage(goal.id, it) }
        return dao.getGoal(goal.id) ?: goal
    }

    suspend fun addMaterial(goalId: String, attachment: ChatAttachment): Result<LearningMaterial> = runCatching {
        require(dao.getGoal(goalId) != null) { "学习目标不存在" }
        val imported = workspace.importMaterial(goalId, attachment)
        val material = LearningMaterial(
            id = "upload-" + imported.contentHash.take(20), goalId = goalId, title = imported.title,
            kind = MaterialKind.UPLOAD.name, workspacePath = imported.workspacePath,
            extractedPath = imported.extractedPath, mimeType = imported.mimeType,
            contentHash = imported.contentHash, characterCount = imported.characterCount,
            chunkCount = imported.chunkCount, state = if (imported.characterCount == 0) MaterialState.PARTIAL.name else MaterialState.INDEXED.name,
            note = if (imported.characterCount == 0) "没有提取到文字。图片可尝试提高对比度或拆分页面。" else "仅保存在本机课程工作区，课堂按问题检索摘录。"
        )
        dao.putMaterial(material)
        material
    }

    suspend fun deleteMaterial(materialId: String): Boolean {
        val material = dao.getMaterial(materialId) ?: return false
        val deleted = workspace.deleteMaterial(material.workspacePath, material.extractedPath)
        if (deleted) dao.deleteMaterial(materialId)
        return deleted
    }

    suspend fun sendMessage(goalId: String, userText: String, onStage: (String) -> Unit = {}, onOutput: (String) -> Unit = {}): Result<String> {
        val text = userText.trim()
        if (text.isBlank()) return Result.failure(IllegalArgumentException("请先写下学习目标或回答老师的问题"))
        if (text.length > 12_000) return Result.failure(IllegalArgumentException("单条输入不超过 12,000 字。资料请作为工作区文件上传。"))
        val goal = dao.getGoal(goalId) ?: return Result.failure(IllegalArgumentException("学习目标不存在"))
        dao.putMessage(LearningMessage(goalId = goalId, turnIndex = dao.nextTurnIndex(goalId), role = "user", content = text))
        onStage("整理目标对话")
        val history = dao.messages(goalId).takeLast(16).joinToString("\n") { m ->
            (if (m.role == "user") "用户" else "老师") + "：" + m.content.take(1_600)
        }.take(12_000)
        val context = contextAssembler.forQuestion(goal, dao.materials(goalId), LearningAgentRole.PLANNER, text, maxChars = 3_500)
        val userPrompt = "根据以下目标对话继续自然沟通。只有关键条件足够时才 ready=true。对需要考试日期的目标，不要凭记忆填日期，应先查询官方日期或询问用户。" +
            "若用户没有指定每天时段，不得追问具体钟点。可询问目标期限、目前水平、每周可完成量中最关键缺失的一项。" +
            "\n对话：\n" + history + "\n只输出 JSON 对象，结构为 {ready,reply,title,outcome,currentLevel,targetDate,priority,units}。" +
            "\nunits 是有先后顺序的数组，每个含 title,outcome,masteryCriteria,metric,targetCount,estimateMinutes,prerequisites,conceptMap。" +
            "\n可量化用词或练习目标，但不要把整条长期路线机械平均到每天。estimateMinutes 是总估计学习分钟。"
        onStage("老师正在梳理目标")
        val raw = gateway.complete(LearningAgentRole.PLANNER, context.text, userPrompt, maxTokens = 2_400, onStage = onStage, onOutput = onOutput).getOrElse {
            return Result.failure(it)
        }
        val draft = parseJsonObject<GoalCoachResponse>(raw).getOrElse {
            val friendly = raw.trim().take(3_000).ifBlank { "模型没有返回可读内容，请重试或换一条更短的描述。" }
            dao.putMessage(LearningMessage(goalId = goalId, turnIndex = dao.nextTurnIndex(goalId), role = "assistant", content = friendly))
            return Result.success(friendly)
        }
        val reply = if (draft.ready) preparePlan(goal, draft, onStage).getOrElse {
            "我没能安全生成可执行的课程计划：" + (it.message ?: "请稍后再试") + "。原对话和资料仍保留，可以继续修改目标。"
        } else draft.reply.ifBlank { "还需要了解一点信息。你目前大概处于什么水平，或最希望先解决哪个困难？" }
        val latest = dao.getGoal(goalId) ?: goal
        val update = latest.copy(
            title = draft.title.trim().take(180).ifBlank { latest.title },
            outcome = draft.outcome.trim().take(2_000).ifBlank { latest.outcome },
            currentLevel = draft.currentLevel.trim().take(500).ifBlank { latest.currentLevel },
            targetDate = draft.targetDate?.takeIf { runCatching { LocalDate.parse(it) }.isSuccess } ?: latest.targetDate,
            priority = draft.priority.coerceIn(0, 4),
            status = if (draft.ready) GoalStatus.READY.name else GoalStatus.CLARIFYING.name,
            updatedAt = System.currentTimeMillis()
        )
        val hasPlan = dao.units(goalId).isNotEmpty()
        if (!draft.ready || !hasPlan) dao.updateGoal(update.copy(status = GoalStatus.CLARIFYING.name))
        dao.putMessage(LearningMessage(goalId = goalId, turnIndex = dao.nextTurnIndex(goalId), role = "assistant", content = reply))
        return Result.success(reply)
    }

    private suspend fun preparePlan(goal: LearningGoal, draft: GoalCoachResponse, onStage: (String) -> Unit): Result<String> = runCatching {
        require(draft.title.isNotBlank() && draft.outcome.isNotBlank()) { "目标名称和预期结果不能为空" }
        require(draft.units.size in 1..80) { "课程路线必须包含 1 至 80 个可学习单元" }
        val today = LocalDate.now()
        val target = draft.targetDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (target != null) require(ChronoUnit.DAYS.between(today, target) in 1..730) { "目标日期必须在明天至两年内" }
        val query = draft.title + " " + draft.outcome + " 官方 大纲 评价标准"
        onStage("检索公开课程和参考来源")
        val researched = research.research(goal.id, query, 4).getOrNull()
        researched?.materials?.forEach { dao.putMaterial(it) }
        val materials = dao.materials(goal.id)
        val context = contextAssembler.forQuestion(
            goal.copy(title = draft.title, outcome = draft.outcome), materials,
            LearningAgentRole.PLANNER, "" + draft.title + " " + draft.outcome, maxChars = 5_500
        )
        val units = draft.units.mapIndexed { index, unit ->
            require(unit.title.isNotBlank() && unit.outcome.isNotBlank()) { "第 " + (index + 1) + " 个课程单元信息不完整" }
            require(unit.estimateMinutes in 5..2_400) { "单个单元预估时长无效" }
            require(unit.targetCount in 0..100_000) { "单元目标数量过大" }
            val stableId = UUID.nameUUIDFromBytes((goal.id + ":" + (index + 1) + ":" + unit.title.lowercase()).toByteArray()).toString()
            LearningUnit(
                id = stableId, goalId = goal.id, sequence = index + 1,
                title = unit.title.trim().take(180), outcome = unit.outcome.trim().take(1_000),
                masteryCriteria = unit.masteryCriteria.trim().take(1_000).ifBlank { "能在新问题中解释并应用该技能" },
                prerequisitesJson = unit.prerequisites.filter { it in 1..index }.distinct().joinToString(prefix = "[", postfix = "]"),
                metric = unit.metric.trim().take(80), targetCount = unit.targetCount,
                estimateMinutes = unit.estimateMinutes,
                lessonJson = "{}", status = if (index == 0) UnitStatus.READY.name else UnitStatus.LOCKED.name
            )
        }
        onStage("按课表与待办计算每天的可行量")
        val due = target ?: today.plusDays(60)
        val calendar = mutableListOf<DailyScheduleSnapshot>()
        var cursor = today
        while (!cursor.isAfter(due)) {
            val last = minOf(due, cursor.plusDays(30))
            calendar += schedule.getScheduleAndTasksInRange(cursor.toString(), last.toString())
            cursor = last.plusDays(1)
        }
        val recent = dao.dayItems(goal.id, today.minusDays(14).toString(), today.minusDays(1).toString())
        val completion = recent.takeIf { it.isNotEmpty() }?.let { items ->
            (items.count { it.status == StudyItemStatus.COMPLETED.name } + items.count { it.status == StudyItemStatus.PARTIAL.name } * 0.35) / items.size.toDouble()
        }
        val result = AdaptiveLearningPlanner.plan(goal.id, units, calendar, completion, today)
        require(result.items.isNotEmpty()) { "当前期限下没有可安排的学习日" }
        val note = researched?.note ?: "公开检索未运行。"
        val readyGoal = goal.copy(
            title = draft.title.trim().take(180), outcome = draft.outcome.trim().take(2_000),
            currentLevel = draft.currentLevel.trim().take(500), targetDate = target?.toString(),
            priority = draft.priority.coerceIn(0, 4), status = GoalStatus.READY.name,
            sourceState = if (materials.isEmpty()) "UNVERIFIED" else "SNAPSHOTTED",
            sourceNote = note + "\n" + result.explanation,
            estimateMinutes = result.requiredMinutes, projectedRisk = result.risk,
            planVersion = goal.planVersion + 1, updatedAt = System.currentTimeMillis()
        )
        dao.replacePlan(readyGoal, units, result.items)
        val dailyCount = result.items.groupBy { it.dateIso }.mapValues { (_, v) -> v.sumOf { it.durationMinutes } }
        val avg = if (dailyCount.isEmpty()) 0 else dailyCount.values.average().toInt()
        "我整理了一条可执行路线，共 " + units.size + " 个学习单元，估计总量 " + result.requiredMinutes + " 分钟。" +
            "\n每日平均约 " + avg + " 分钟，按当天空闲容量完成，不规定几点开始。" +
            "\n进度评估：" + (if (result.risk == "AT_RISK") "存在赶不上期限的风险" else "当前估算可安排") + "。" +
            "\n资料情况：" + note + "\n" + result.explanation +
            "\n你可以继续用对话调整目标。确认后点‘开始学习’，系统再启动今天的第一节小课。"
    }

    suspend fun confirmGoal(goalId: String): Result<Unit> = runCatching {
        val goal = requireNotNull(dao.getGoal(goalId)) { "学习目标不存在" }
        require(goal.status == GoalStatus.READY.name) { "请先让老师生成学习路线" }
        val units = dao.units(goalId)
        require(units.isNotEmpty()) { "课程路线为空" }
        dao.updateGoal(goal.copy(status = GoalStatus.ACTIVE.name, updatedAt = System.currentTimeMillis()))
    }

    suspend fun startLesson(goalId: String, unitId: String, dayItemId: String? = null, onStage: (String) -> Unit = {}, onOutput: (String) -> Unit = {}): Result<LearningLessonResult> = runCatching {
        val goal = requireNotNull(dao.getGoal(goalId)) { "学习目标不存在" }
        require(goal.status == GoalStatus.ACTIVE.name) { "请先确认学习路线" }
        val unit = requireNotNull(dao.getUnit(unitId)) { "课程单元不存在" }
        require(unit.status != UnitStatus.LOCKED.name) { "请先通过前面的课程和测验" }
        val materials = dao.materials(goalId)
        val context = contextAssembler.forQuestion(goal, materials, LearningAgentRole.TEACHER, unit.title + " " + unit.outcome)
        // "{}" deserializes to default values. Only a complete saved lesson counts as a cache hit.
        val cached = parseJsonObject<LearningLesson>(unit.lessonJson).getOrNull()
            ?.takeIf { it.coreIdea.isNotBlank() && it.recallQuestion.isNotBlank() && it.transferQuestion.isNotBlank() }
        val lesson = cached ?: run {
            onStage("老师在工作区查找本课材料")
            val task = "为单元「" + unit.title + "」制作一节 5–12 分钟、以学会为目标的小课。目标：" + unit.outcome + "。掌握标准：" + unit.masteryCriteria +
                "。请输出严格 JSON 对象，字段 title,coreIdea,analogy,conceptMap,steps,workedExample,commonMistake,recallQuestion,transferQuestion,rubric,expectedAnswer。" +
                "conceptMap 为 2 至 5 个短节点，steps 为 2 至 6 步。recallQuestion 检查主动回忆，transferQuestion 要求在新情境应用。" +
                "expectedAnswer 只用于教师评分，不得显示在课件正文。若没有来源支持，明确说明这是模型解释。" +
                "只可使用下方上下文中真实出现的资料摘录；facts 无需重复摘录，资料来源会由程序从检索记录绑定。"
            val raw = gateway.complete(LearningAgentRole.TEACHER, context.text, task, maxTokens = 1_800, onStage = onStage, onOutput = onOutput).getOrThrow()
            val parsedRaw = parseJsonObject<LearningLesson>(raw).getOrThrow()
            val parsed = parsedRaw.copy(sources = context.sourceHits.map { LearningSourceRef(it.materialId, it.title, it.locator) }.distinct())
            require(parsed.coreIdea.isNotBlank() && parsed.recallQuestion.isNotBlank() && parsed.transferQuestion.isNotBlank()) { "老师生成的课程结构不完整" }
            dao.updateUnit(unit.copy(lessonJson = json.encodeToString(LearningLesson.serializer(), parsed), status = UnitStatus.IN_PROGRESS.name, updatedAt = System.currentTimeMillis()))
            parsed
        }
        val today = LocalDate.now().toString()
        val candidate = dayItemId?.let { dao.getDayItem(it) }
            ?: dao.dayItems(goalId, today, today).firstOrNull { it.unitId == unitId }
        val dated = candidate?.takeIf { it.goalId == goalId && it.unitId == unitId && it.dateIso <= today && it.status != StudyItemStatus.COMPLETED.name }?.id
        if (dated != null) dao.getDayItem(dated)?.takeIf { it.status == StudyItemStatus.PLANNED.name }?.let {
            dao.updateDayItem(it.copy(status = StudyItemStatus.IN_PROGRESS.name, updatedAt = System.currentTimeMillis()))
        }
        LearningLessonResult(unit, lesson, dated)
    }

    suspend fun submitAssessment(
        goalId: String, unitId: String, dayItemId: String?, recall: String, transfer: String,
        confidence: Int, onStage: (String) -> Unit = {}, onOutput: (String) -> Unit = {}
    ): Result<LearningGradeResult> = runCatching {
        require(recall.isNotBlank() && transfer.isNotBlank()) { "请回答回忆题和迁移题" }
        val goal = requireNotNull(dao.getGoal(goalId))
        val unit = requireNotNull(dao.getUnit(unitId))
        val lesson = parseJsonObject<LearningLesson>(unit.lessonJson).getOrThrow()
        val materials = dao.materials(goalId)
        val context = contextAssembler.forQuestion(goal, materials, LearningAgentRole.EXAMINER, unit.title + " " + unit.outcome)
        val task = "按评分标准评估本次回答。回忆题：" + lesson.recallQuestion + "\n回忆答案：" + recall.take(4_000) +
            "\n迁移题：" + lesson.transferQuestion + "\n迁移答案：" + transfer.take(4_000) +
            "\n评分标准：" + lesson.rubric + "\n核心正确方向（不能照抄比对）：" + lesson.expectedAnswer +
            "\n目标标准：" + unit.masteryCriteria + "。分别给回忆与迁移 0..100 分，计算综合分，估计评分置信度。只输出 JSON: {recallScore,transferScore,score,confidence,feedback,missingSkills,recommendedPractice}。"
        onStage("考官独立检查回忆与迁移证据")
        val raw = gateway.complete(LearningAgentRole.EXAMINER, context.text, task, maxTokens = 1_200, onStage = onStage, onOutput = onOutput).getOrThrow()
        val grade = parseJsonObject<LearningGrade>(raw).getOrThrow()
        require(grade.recallScore in 0..100 && grade.transferScore in 0..100 && grade.score in 0..100 && grade.confidence in 0..100) { "考官返回的评分范围无效" }
        val pass = grade.score >= 75 && grade.recallScore >= 70 && grade.transferScore >= 70 && grade.confidence >= 65
        val today = LocalDate.now()
        val assessment = LearningAssessment(
            goalId = goalId, unitId = unitId, dayItemId = dayItemId,
            recallAnswer = recall.take(4_000), transferAnswer = transfer.take(4_000), score = grade.score,
            passed = pass, confidence = grade.confidence, feedback = grade.feedback.take(4_000),
            evidenceJson = json.encodeToString(LearningGrade.serializer(), grade)
        )
        dao.putAssessment(assessment)
        val interval = if (pass) nextInterval(unit.intervalDays) else 1
        val nextReview = today.plusDays(interval.toLong()).toString()
        val updatedUnit = unit.copy(
            attempts = unit.attempts + 1,
            consecutivePasses = if (pass) unit.consecutivePasses + 1 else 0,
            masteryScore = grade.score,
            intervalDays = interval,
            nextReviewDate = nextReview,
            lastStudiedDate = today.toString(),
            lastFeedback = grade.feedback.take(4_000),
            status = if (pass) UnitStatus.MASTERED.name else UnitStatus.NEEDS_REVIEW.name,
            updatedAt = System.currentTimeMillis()
        )
        dao.updateUnit(updatedUnit)
        dayItemId?.let { id -> dao.dayItems(goalId, today.toString(), today.toString()).firstOrNull { it.id == id }?.let { item ->
            dao.updateDayItem(item.copy(status = if (pass) StudyItemStatus.COMPLETED.name else StudyItemStatus.PARTIAL.name, updatedAt = System.currentTimeMillis()))
        } }
        if (pass) {
            val next = dao.units(goalId).firstOrNull { it.sequence == unit.sequence + 1 }
            if (next != null && next.status == UnitStatus.LOCKED.name) dao.updateUnit(next.copy(status = UnitStatus.READY.name, updatedAt = System.currentTimeMillis()))
        }
        // Re-assessment may move the next review, but never creates a second review for the same lesson/day.
        val existingReview = dao.reviewItem(goalId, unitId, nextReview)
        val review = (existingReview ?: LearningDayItem(goalId = goalId, unitId = unitId, dateIso = nextReview, durationMinutes = 8, kind = "REVIEW")).copy(
            durationMinutes = 8,
            quantifiableTarget = "8 分钟主动回忆「" + unit.title + "」并完成 1 道迁移题",
            rationale = if (pass) "根据本次通过结果安排间隔复习" else "本次仍有薄弱点，安排短时补漏",
            updatedAt = System.currentTimeMillis()
        )
        dao.putDayItems(listOf(review))
        val nextMessage = if (pass) "通过了这次回忆与迁移检验，已解锁下一单元。" +
            "系统会在 " + nextReview + " 安排一次 8 分钟间隔复习。" +
            "\n评分 " + grade.score + "/100（置信度 " + grade.confidence + "）。" + grade.feedback
        else "这次还没达到掌握标准，已保留作答，不会把它记成学会。" +
            "\n评分 " + grade.score + "/100。主要缺口：" + grade.missingSkills.joinToString("、").ifBlank { "迁移应用" } +
            "。建议：" + grade.recommendedPractice + "\n" + grade.feedback
        LearningGradeResult(assessment, nextMessage)
    }

    suspend fun updateDayItemStatus(itemId: String, status: StudyItemStatus): Result<Unit> = runCatching {
        val item = requireNotNull(dao.getDayItem(itemId)) { "学习项不存在" }
        dao.updateDayItem(item.copy(status = status.name, updatedAt = System.currentTimeMillis()))
    }

    /** Corrects execution history only. It is never treated as evidence of mastery. */
    suspend fun reviewDayItem(
        itemId: String, status: StudyItemStatus, completedCount: Int? = null,
        targetCountForRecovery: Int? = null, onStage: (String) -> Unit = {}
    ): Result<String> = runCatching {
        val item = requireNotNull(dao.getDayItem(itemId)) { "学习项不存在" }
        require(item.kind != "REVIEW") { "复习项请直接完成一次课堂检验，不能手动补记掌握" }
        require(item.status != StudyItemStatus.CANCELLED.name) { "该学习项已经取消" }
        val done = completedCount?.let {
            require(it in 0..100_000) { "实际完成数量无效" }
            it
        }
        if (status == StudyItemStatus.COMPLETED) require(done == null || done >= item.targetCount) { "全部完成时数量不能小于当天安排的量" }
        if (status == StudyItemStatus.PARTIAL) require(done != null) { "请填写实际完成了多少" }
        val now = System.currentTimeMillis()
        val updated = item.copy(
            status = status.name, completedCount = if (status == StudyItemStatus.COMPLETED) item.targetCount else done,
            reviewedAt = now, updatedAt = now
        )
        dao.updateDayItem(updated)
        if (status != StudyItemStatus.PARTIAL || done == null) return@runCatching when (status) {
            StudyItemStatus.COMPLETED -> "已补记完成。它只修正今天的执行记录，是否掌握仍由课堂检验决定。"
            else -> "已更新今天的学习安排。"
        }
        val remainingCount = (item.targetCount - done).coerceAtLeast(0)
        val remainingMinutes = if (item.targetCount > 0 && item.durationMinutes > 0) {
            ((item.durationMinutes.toLong() * remainingCount + item.targetCount - 1) / item.targetCount).toInt().coerceIn(1, item.durationMinutes)
        } else item.durationMinutes
        targetCountForRecovery?.coerceIn(1, 90)
        val date = LocalDate.now()
        val unit = dao.getUnit(item.unitId)
        val calendar = schedule.getScheduleAndTasksInRange(date.toString(), date.plusDays(14).toString())
        val savedToday = dao.dayItems(item.goalId, date.toString(), date.toString()).filter { it.id != item.id && it.status in setOf(StudyItemStatus.PLANNED.name, StudyItemStatus.IN_PROGRESS.name) }.sumOf { it.durationMinutes }
        var left = remainingMinutes
        var plannedDate: String? = null
        for (day in calendar) {
            val d = runCatching { LocalDate.parse(day.date) }.getOrNull() ?: continue
            if (d.isBefore(date)) continue
            val capacity = AdaptiveLearningPlanner.capacity(day).effortMinutes - if (d == date) savedToday else 0
            if (capacity <= 0) continue
            val piece = minOf(capacity, left)
            val count = if (remainingCount > 0) ((remainingCount.toLong() * piece + remainingMinutes - 1) / remainingMinutes).toInt().coerceIn(1, remainingCount) else 0
            dao.putDayItems(listOf(LearningDayItem(
                goalId = item.goalId, unitId = item.unitId, dateIso = d.toString(), durationMinutes = piece,
                quantifiableTarget = "补上「" + (unit?.title ?: "本节") + "」剩余的 " + count.coerceAtLeast(1) + " " + (unit?.metric.orEmpty().ifBlank { "项练习" }) +
                    "，并通过一次检验", targetCount = count, kind = "RECOVERY",
                rationale = "你今天实际完成了 " + done + "/" + item.targetCount + "，仅把剩余量安排到有空余容量的最早日期；不重复计算已完成部分。"
            )))
            if (plannedDate == null) plannedDate = d.toString()
            left -= piece
            if (left <= 0) break
        }
        if (left > 0) dao.updateDayItem(updated.copy(status = StudyItemStatus.NEEDS_REPLAN.name))
        val whenText = plannedDate?.let { "剩余部分已排到 $it，不会挤占当天已经排好的学习量。" } ?: "未来两周没有足够空余容量，已标记为需要重排。"
        "已记录今天完成 " + done + "/" + item.targetCount + "。" + whenText + "掌握程度仍由后续检验判断。"
    }

    private fun nextInterval(previous: Int): Int = LearningReviewSchedule.nextInterval(previous)

    private inline fun <reified T> parseJsonObject(raw: String): Result<T> {
        val from = raw.indexOf('{')
        val to = raw.lastIndexOf('}')
        if (from < 0 || to <= from) return Result.failure(IllegalArgumentException("模型没有返回 JSON 对象"))
        return runCatching { json.decodeFromString<T>(raw.substring(from, to + 1)) }
    }
}
