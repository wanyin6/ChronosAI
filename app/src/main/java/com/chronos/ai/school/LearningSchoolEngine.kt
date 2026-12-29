package com.chronos.ai.school

import com.chronos.ai.ai.ChatAttachment
import com.chronos.ai.data.local.datastore.AppPreferences
import com.chronos.ai.data.repository.DailyScheduleSnapshot
import com.chronos.ai.data.repository.ScheduleRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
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
    val recommendedPractice: String = "",
    /** Stable categories let the planner choose a remedial activity without
     * trusting free-form feedback as executable state. */
    val mistakeTypes: List<String> = emptyList()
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
    fun toggleSearch(scope: kotlinx.coroutines.CoroutineScope) = scope.launch {
        preferences.setWebSearchEnabled(!preferences.getConfig().webSearchEnabled)
    }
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
            id = "upload-$goalId-" + imported.contentHash.take(20), goalId = goalId, title = imported.title,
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
        if (goal.status == "ACTIVE") return Result.failure(IllegalStateException("已开课，请使用调整日程或新建目标"))
        val previous = dao.messages(goalId).lastOrNull()
        if (previous?.role != "user" || previous.content != text) {
            dao.putMessage(LearningMessage(goalId = goalId, turnIndex = dao.nextTurnIndex(goalId), role = "user", content = text))
        }
        onStage("整理目标对话")
        val history = dao.messages(goalId).takeLast(16).joinToString("\n") { m ->
            (if (m.role == "user") "用户" else "老师") + "：" + m.content.take(1_600)
        }.takeLast(12_000)
        val config = preferences.getConfig()
        val researched = if (config.webSearchEnabled) {
            onStage("提取公开检索关键词")
            val query = gateway.complete(LearningAgentRole.PLANNER, "今天是 " + LocalDate.now(),
                "从以下对话提取一个公开知识检索词。优先查询考试官方日期、官方大纲或原始文档。仅输出检索词，严禁包含个人信息和用户原话。\n" + history.takeLast(2500),
                maxTokens = 128).getOrNull()?.trim()?.takeIf { it.length in 2..80 && !it.contains('\n') }
            onStage("查询公开资料与考试信息")
            query?.let { rawQuery ->
                // The planner is instructed to produce a generic topic, but the
                // final network boundary still sanitizes it locally. This keeps
                // a malformed provider response from turning a search engine
                // into an accidental PII sink.
                val safeQuery = LearningSearchSafety.sanitizeQuery(rawQuery, config.cloudPrivacyCustomTerms)
                safeQuery.takeIf { it.length >= 2 }?.let { research.research(goalId, it, 4).getOrNull() }
            }
        } else null
        researched?.materials?.forEach { dao.putMaterial(it) }
        val context = contextAssembler.forQuestion(goal, dao.materials(goalId), LearningAgentRole.PLANNER,
            goal.title + " " + text.take(250) + " " + researched?.materials.orEmpty().joinToString(" ") { it.title.take(30) }, maxChars = 3500)
        val userPrompt = "今天是 "+LocalDate.now()+"。根据以下目标对话继续自然沟通。只有关键条件足够时才 ready=true。对需要考试日期的目标，不要凭记忆填日期，应先查询官方日期或询问用户。" +
            "若用户没有指定每天时段，不得追问具体钟点。可询问目标期限、目前水平、每周可完成量中最关键缺失的一项。" +
            "\n对话：\n" + history + "\n只输出 JSON 对象，结构为 {ready,reply,title,outcome,currentLevel,targetDate,priority,units}。" +
            "\nunits 是有先后顺序的数组，每个含 title,outcome,masteryCriteria,metric,targetCount,estimateMinutes,prerequisites,conceptMap。" +
            "\n可量化用词或练习目标，但不要把整条长期路线机械平均到每天。targetDate 为 YYYY-MM-DD 或 null，priority 为0到4的整数。每个单元 estimateMinutes 为总分钟数，targetCount 为正整数，metric 为量词，prerequisites 为序号整数数组。长期目标分阶段覆盖训练与模拟考，按基础估算足量练习。"
        onStage("老师正在梳理目标")
        val raw = gateway.complete(LearningAgentRole.PLANNER, context.text, userPrompt, maxTokens = if (config.useLocalModel) 1800 else 6800, onStage = onStage, onOutput = onOutput).getOrElse {
            return Result.failure(it)
        }
        val draft = parseJsonObject<GoalCoachResponse>(raw).getOrElse {
            val friendly = raw.trim().substringBefore('{').take(3_000).ifBlank { "模型没有返回可读内容，请重试或换一条更短的描述。" }
            dao.putMessage(LearningMessage(goalId = goalId, turnIndex = dao.nextTurnIndex(goalId), role = "assistant", content = friendly))
            return Result.success(friendly)
        }
        val reply = if (draft.ready) preparePlan(goal, draft, researched, onStage).getOrElse {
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

    private suspend fun preparePlan(goal: LearningGoal, draft: GoalCoachResponse, researched: LearningResearchResult?, onStage: (String) -> Unit): Result<String> = runCatching {
        require(draft.title.isNotBlank() && draft.outcome.isNotBlank()) { "目标名称和预期结果不能为空" }
        require(draft.units.size in 1..80) { "课程路线必须包含 1 至 80 个可学习单元" }
        val today = LocalDate.now()
        val target = draft.targetDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (target != null) require(ChronoUnit.DAYS.between(today, target) in 1..730) { "目标日期必须在明天至两年内" }
        val materials = dao.materials(goal.id)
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
        val reserved = dao.reserved(goal.id, today.toString()).groupBy { it.dateIso }
        val result = AdaptiveLearningPlanner.plan(goal.id, units, calendar, completion, today,
            reserved.mapValues { (_, rows) -> rows.sumOf { it.durationMinutes } }, goal.priority)
        require(result.items.isNotEmpty()) { "当前期限下没有可安排的学习日" }
        require(result.risk != "AT_RISK") {
            "预计需要 " + result.requiredMinutes + " 分钟，期限内仅能安排 " + result.availableMinutes + " 分钟。请延长期限或缩小学习范围"
        }
        val note = researched?.note ?: "本轮未取得公开来源，可开启联网搜索或稍后重试。"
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
        val item = requireNotNull(dayItemId?.let { dao.getDayItem(it) }) { "请从日清单进入课堂" }
        require(unit.goalId == goalId && item.unitId == unit.id && item.dateIso <= LocalDate.now().toString())
        require(item.status in listOf("PLANNED", "IN_PROGRESS", "PARTIAL", "NEEDS_REPLAN"))
        if (item.kind != "REVIEW") require(dao.unfinished(unitId).firstOrNull()?.id == item.id) { "请先完成该单元前一项" }
        val materials = dao.materials(goalId)
        val context = contextAssembler.forQuestion(goal, materials, LearningAgentRole.TEACHER, unit.title + " " + unit.outcome)
        // "{}" deserializes to default values. Only a complete saved lesson counts as a cache hit.
        val cached = parseJsonObject<LearningLesson>(unit.lessonJson).getOrNull()
            ?.takeIf { it.coreIdea.isNotBlank() && it.recallQuestion.isNotBlank() && it.transferQuestion.isNotBlank() }
        val lesson = cached ?: run {
            onStage("老师在工作区查找本课材料")
            val baseTask = "基础：" + goal.currentLevel + "。本次任务：" + item.quantifiableTarget +
                "。此前检验次数：" + unit.attempts + "。上次反馈：" + unit.lastFeedback.take(500) +
                "。根据反馈补漏，复习时换新情境出题，给出具体练习内容。为单元「" + unit.title + "」制作一节按本次任务量设计、以学会为目标的小课。目标：" + unit.outcome + "。掌握标准：" + unit.masteryCriteria +
                "。请输出严格 JSON 对象，字段 title,coreIdea,analogy,conceptMap,steps,workedExample,commonMistake,recallQuestion,transferQuestion,rubric,expectedAnswer。" +
                "conceptMap 为 2 至 5 个短节点，steps 为 2 至 6 步。recallQuestion 检查主动回忆，transferQuestion 要求在新情境应用。" +
                "expectedAnswer 只用于教师评分，不得显示在课件正文。若没有来源支持，明确说明这是模型解释。" +
                "只可使用下方上下文中真实出现的资料摘录；facts 无需重复摘录，资料来源会由程序从检索记录绑定。"
            var parsed: LearningLesson? = null
            var lastFailure: Throwable? = null
            repeat(2) { attempt ->
                if (parsed != null) return@repeat
                if (attempt > 0) onStage("上一版课程未通过检查，老师正在自动修正")
                val task = baseTask + if (attempt == 0) "" else
                    "\n上一版没有通过程序检查：${lastFailure?.message ?: "结构不完整"}。请只修正这个问题并重新输出完整 JSON，不要解释过程。"
                val raw = gateway.complete(LearningAgentRole.TEACHER, context.text, task, maxTokens = 1_800, onStage = onStage, onOutput = onOutput).getOrElse {
                    lastFailure = it
                    return@repeat
                }
                val parsedRaw = parseJsonObject<LearningLesson>(raw).getOrElse {
                    lastFailure = it
                    return@repeat
                }
                val candidate = parsedRaw.copy(sources = context.sourceHits.map { LearningSourceRef(it.materialId, it.title, it.locator) }.distinct())
                val checked = LearningQualityGate.validateLesson(candidate, context.sourceHits.isNotEmpty())
                if (checked.isSuccess) parsed = candidate else lastFailure = checked.exceptionOrNull()
            }
            requireNotNull(parsed) { "老师生成的课程未通过检查：${lastFailure?.message ?: "结构不完整"}" }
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
        require(recall.length <= 4000 && transfer.length <= 4000) { "每题限 4000 字，请精简后提交" }
        val lesson = parseJsonObject<LearningLesson>(unit.lessonJson).getOrThrow()
        val materials = dao.materials(goalId)
        val context = contextAssembler.forQuestion(goal, materials, LearningAgentRole.EXAMINER, unit.title + " " + unit.outcome)
        val task = "按评分标准评估本次回答。回忆题：" + lesson.recallQuestion + "\n回忆答案：" + recall.take(4_000) +
            "\n迁移题：" + lesson.transferQuestion + "\n迁移答案：" + transfer.take(4_000) +
            "\n评分标准：" + lesson.rubric + "\n核心正确方向（不能照抄比对）：" + lesson.expectedAnswer +
            "\n目标标准：" + unit.masteryCriteria + "。分别给回忆与迁移 0..100 分，计算综合分，估计评分置信度。mistakeTypes 只能从 [CONCEPT_GAP,PROCEDURE_ERROR,FACT_ERROR,TRANSFER_GAP,QUESTION_MISREAD,CARELESS_ERROR,EXPRESSION_GAP] 中选择，最多 3 个。只输出 JSON: {recallScore,transferScore,score,confidence,feedback,missingSkills,recommendedPractice,mistakeTypes}。"
        onStage("考官独立检查回忆与迁移证据")
        val raw = gateway.complete(LearningAgentRole.EXAMINER, context.text, task, maxTokens = 1_200, onStage = onStage, onOutput = onOutput).getOrThrow()
        val grade = parseJsonObject<LearningGrade>(raw).getOrThrow()
        require(grade.recallScore in 0..100 && grade.transferScore in 0..100 && grade.score in 0..100 && grade.confidence in 0..100) { "考官返回的评分范围无效" }
        require(grade.feedback.isNotBlank()) { "缺少评分反馈，请重新提交" }
        val allowedMistakes = setOf("CONCEPT_GAP", "PROCEDURE_ERROR", "FACT_ERROR", "TRANSFER_GAP", "QUESTION_MISREAD", "CARELESS_ERROR", "EXPRESSION_GAP")
        val normalizedMistakes = grade.mistakeTypes.filter { it in allowedMistakes }.distinct().take(3)
        val pass = grade.score >= 75 && grade.recallScore >= 70 && grade.transferScore >= 70 && grade.confidence >= 65 && normalizedMistakes.none { it == "CONCEPT_GAP" || it == "PROCEDURE_ERROR" }
        val today = LocalDate.now()
        val assessment = LearningAssessment(
            goalId = goalId, unitId = unitId, dayItemId = dayItemId,
            recallAnswer = recall.take(4_000), transferAnswer = transfer.take(4_000), score = grade.score,
            passed = pass, confidence = grade.confidence, feedback = grade.feedback.take(4_000),
            evidenceJson = json.encodeToString(LearningGrade.serializer(), grade.copy(mistakeTypes = normalizedMistakes))
        )
        val item = requireNotNull(dayItemId?.let { dao.getDayItem(it) })
        require(unit.goalId == goalId && item.unitId == unitId && item.status in listOf("IN_PROGRESS", "PARTIAL", "NEEDS_REPLAN"))
        val mastered = pass && dao.unfinished(unitId).none { it.id != item.id }
        val interval = if (mastered) LearningReviewSchedule.nextInterval(
            previousDays = unit.intervalDays,
            score = grade.score,
            confidence = grade.confidence,
            consecutivePasses = unit.consecutivePasses + 1,
            mistakeCount = normalizedMistakes.size
        ) else 0
        val due = if (mastered) today.plusDays(interval.toLong()).toString() else null
        val updated = unit.copy(
            lessonJson = "{}", attempts = unit.attempts + 1,
            consecutivePasses = if (pass) unit.consecutivePasses + 1 else 0,
            masteryScore = grade.score, intervalDays = interval, nextReviewDate = due,
            lastStudiedDate = today.toString(), lastFeedback = grade.feedback.take(4000),
            status = when { mastered -> "MASTERED"; pass -> "READY"; else -> "NEEDS_REVIEW" },
            updatedAt = System.currentTimeMillis()
        )
        val review = due?.let {
            LearningDayItem(goalId = goalId, unitId = unitId, dateIso = it, durationMinutes = 8,
                kind = "REVIEW", quantifiableTarget = "回忆核心概念，完成 1 道新情境应用题")
        }
        dao.recordGrade(item, unit, updated, assessment, review)
        val summary = when {
            mastered -> "本单元通过，下次复习 $due"
            pass -> "本次通过，继续完成该单元剩余练习"
            else -> "需要补漏：" + (normalizedMistakes + grade.missingSkills).distinct().joinToString("、") + "\n" + grade.recommendedPractice
        }
        LearningGradeResult(assessment, "$summary · "+grade.score+" 分\n"+grade.feedback)
    }

    suspend fun reviewDayItem(itemId: String, status: StudyItemStatus, completedCount: Int?): Result<String> = runCatching {
        val item = requireNotNull(dao.getDayItem(itemId))
        require(item.kind != "REVIEW" && item.status == "PLANNED") { "已进入课堂，请完成检验" }
        val done = if (status == StudyItemStatus.COMPLETED) item.targetCount else completedCount ?: 0
        require(done in 0..item.targetCount)
        val remaining = item.targetCount - done
        val unit = requireNotNull(dao.getUnit(item.unitId))
        val target = when {
            status == StudyItemStatus.COMPLETED -> "已补记练习，完成回忆与迁移检验"
            remaining > 0 -> "补上 $remaining " + unit.metric + "，完成检验"
            else -> item.quantifiableTarget
        }
        val corrected = item.copy(completedCount = done, reviewedAt = System.currentTimeMillis(),
            quantifiableTarget = target, status = "NEEDS_REPLAN",
            durationMinutes = if (status == StudyItemStatus.COMPLETED) 5 else
                (item.durationMinutes * remaining / item.targetCount.coerceAtLeast(1)).coerceAtLeast(5))
        reflow(item.goalId, item, corrected)
    }

    suspend fun reflow(goalId: String, original: LearningDayItem? = null, correction: LearningDayItem? = null): String {
        val today = LocalDate.now()
        val goal = requireNotNull(dao.getGoal(goalId))
        val all = dao.dayItems(goalId, "", "9999-12-31")
        val order = dao.units(goalId).associate { it.id to it.sequence }
        val movable = all.filter { it.kind != "REVIEW" && it.status in listOf("PLANNED", "NEEDS_REPLAN") }
            .sortedWith(compareBy({ order[it.unitId] }, { it.dateIso }))
        if (original != null) require(original in movable)
        val fixed = all.minus(movable.toSet()) + dao.reserved(goalId, today.toString())
        val history = all.filter { it.dateIso < today.toString() && it.dateIso >= today.minusDays(14).toString() }
        val rate = history.takeIf { it.isNotEmpty() }?.let { rows -> rows.count { it.status == "COMPLETED" }.toDouble() / rows.size }
        val due = goal.targetDate?.let(LocalDate::parse) ?: today.plusDays(60)
        val changes = mutableListOf<LearningDayItem>()
        var cursor = today
        while (changes.size < movable.size && cursor <= due) {
            val end = minOf(cursor.plusDays(29), due)
            for (day in schedule.getScheduleAndTasksInRange(cursor.toString(), end.toString())) {
                var free = AdaptiveLearningPlanner.capacity(day, rate).effortMinutes - fixed.filter { it.dateIso == day.date }.sumOf { it.durationMinutes }
                while (changes.size < movable.size) {
                    val old = movable[changes.size]
                    val row = if (old == original) requireNotNull(correction) else old
                    if (row.durationMinutes > free || (row == correction && row.completedCount == 0 && day.date == today.toString())) break
                    changes += row.copy(dateIso = day.date)
                    free -= row.durationMinutes
                }
            }
            cursor = end.plusDays(1)
        }
        if (changes.size != movable.size) {
            if (original != null) dao.reschedule(listOf(original), listOf(requireNotNull(correction)))
            return "期限内容量不足，保留原日期。可先完成逾期项。"
        }
        dao.reschedule(movable, changes)
        return "已按课表和待办调整 " + changes.size + " 项，补记后仍需通过检验。"
    }

    private inline fun <reified T> parseJsonObject(raw: String): Result<T> {
        val from = raw.indexOf('{')
        val to = raw.lastIndexOf('}')
        if (from < 0 || to <= from) return Result.failure(IllegalArgumentException("模型没有返回 JSON 对象"))
        return runCatching { json.decodeFromString<T>(raw.substring(from, to + 1)) }
    }
}
