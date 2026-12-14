package com.chronos.ai.data.repository

import com.chronos.ai.data.local.entity.*
import java.time.*
import kotlinx.serialization.*
import kotlinx.serialization.json.Json

@Serializable
data class Exercise(val name: String, val unit: String, val cost: Int, val method: String)

@Serializable
data class PlanWork(
    val due: String, val start: String, val end: String, val limit: Int,
    val weekdaysOnly: Boolean, val amount: Int, val exercise: Exercise,
    val completed: Int? = null, val originId: Long? = null, val reviewedAt: Long? = null
) {
    fun encode() = Json.encodeToString(this)
    fun remaining(task: TaskEntity, completed: Int): GoalSpec {
        require(completed in 0 until amount)
        return GoalSpec(task.projectGroup ?: exercise.name, exercise.unit, amount, completed,
            LocalDate.parse(due), LocalTime.parse(start), LocalTime.parse(end), exercise.cost, limit, weekdaysOnly, task.priority)
    }
}

fun TaskEntity.work(): PlanWork? = planWork?.let { encoded ->
    runCatching { Json.decodeFromString<PlanWork>(encoded) }.getOrNull()
}

object GuidedPlan {
    private val listening = Exercise("精听", "段", 15, "先盲听答题，再对照原文跟读两遍，每段记下一个漏听点。")
    private val reading = Exercise("限时阅读", "篇", 20, "限时做题，回原文标出每道错题的依据，记录正确数。")
    private val writing = Exercise("写作", "篇", 30, "限时写一篇短文，对照范文改写三处表达。")
    private val translating = Exercise("翻译", "段", 20, "先独立翻译，再比对参考译文，整理三个表达。")
    private val review = Exercise("错题回测", "题", 3, "遮住答案重做旧题，写下错误原因。没有错题时用真题自测。")
    private val diagnostic = Exercise("摸底", "组", 20, "各做五道听力和阅读真题，分别记录答对几道，找出最弱的一项。")
    private val mock = Exercise("计时训练", "组", 45, "连续做一组听力和一篇阅读，核对答案并标出耗时最长的题。")
    private val full = Exercise("整卷模拟", "套", 140, "按正式考试顺序限时完成一套真题，另留时间核对并记录错因。")

    fun build(g: GoalSpec, calendar: List<DailyScheduleSnapshot>, now: LocalDateTime): GoalPlan {
        val slots = calendar.flatMap { day -> GoalPlanner.distribute(g.copy(strategy="", total=720, done=0, minutesPerUnit=1),listOf(day),now).days }
        val exam = g.strategy == "cet"
        require(exam || (g.tracks.size == 3 && g.tracks.all { it.cost in 1..120 && it.name.isNotBlank() && it.unit.isNotBlank() && it.method.isNotBlank() })) { "请给出更具体的成果或换一个目标" }
        val core = when(g.focus) {
            "听力" -> listening
            "阅读" -> reading
            "写译" -> writing
            else -> null
        }
        val wordCost = if (g.level == "入门") 2 else 1
        val words = Exercise("新词", "词", wordCost, "看例句、遮住释义回忆，每词口头造句一次；记不住的标星。")
        val recall = Exercise("复习词汇","词",1,"先回忆前一天和一周前的标星词，答错的进入下轮。没有记录时用熟词自测。")
        val training = listOf(listening, reading, translating, listening, writing, reading)
        val result = mutableListOf<Allocation>()
        var active = 0
        var lastMock = -10
        for ((index,slot) in slots.withIndex()) {
            val remainingDays = slots.size-index
            val phase = when {
                remainingDays == 1 -> 2
                index < slots.size * 0.3 -> 0
                index < slots.size * 0.8 -> 1
                else -> 2
            }
            val label = (if (exam) listOf("打基础","专项训练","考前巩固") else listOf("准备","推进","验收"))[phase]
            val today = calendar.first { it.date == slot.date }
            val load = today.courses.size + today.tasks.count { it.status == TaskStatus.TODO }
            // Preserve unallocated minutes for missed work. Leave every seventh session free on long plans.
            if (index % 7 == 6 && remainingDays > 2) continue
            var budget = (slot.minutes * when {
                load >= 5 -> 55
                load >= 3 -> 70
                else -> 85
            } / 100).coerceAtLeast(minOf(10,slot.minutes))
            var cursor = LocalTime.parse(slot.time)
            fun add(ex: Exercise, desired: Int, stage: String = label): Boolean {
                val count = minOf(desired,budget/ex.cost)
                if (count <= 0) return false
                val length = count * ex.cost
                result += Allocation(slot.date,cursor.toString(),count,length,ex,stage)
                budget -= length
                cursor = cursor.plusMinutes(length.toLong())
                return true
            }
            if (!exam) {
                val ex = g.tracks[phase]
                if (!add(ex, maxOf(1,budget/ex.cost))) continue
            } else {
                if (budget < 5) continue
                val before = result.size
                val first = active == 0
                val finalDay = remainingDays == 1
                if (first && slots.size > 2 && budget >= 20) add(diagnostic,1,"起点")
                if (!first && !finalDay && phase > 0 && active-lastMock >= 6 && budget >= 45) {
                    add(if (budget >= full.cost) full else mock,1)
                    lastMock = active
                }
                val skill = if (core != null && active % 2 == 0) core else training[(if (core == null) active else active / 2) % training.size]
                if (!first) add(recall, minOf(10,budget/5))
                if (!finalDay && phase < 2) {
                    val maxWords = when (g.level) { "入门" -> 10; "熟练" -> 25; else -> 16 }
                    val share = if (phase == 0 || g.focus == "词汇") 40 else 24
                    val reserved = if (budget >= skill.cost) skill.cost else 0
                    add(words, minOf(maxWords,minOf(budget*share/100,budget-reserved)/wordCost))
                }
                if (!finalDay && !add(skill,1) && budget >= listening.cost) add(listening,1)
                if (budget >= 3) add(review, minOf(6,budget / 3))
                if (result.size == before) add(recall,5)

            }
            active++
        }
        require(result.isNotEmpty()) { "没有足够的连续时间，请放宽时段或减少已有安排" }
        return GoalPlan(result,0)
    }
}

data class CatchUp(val work: PlanWork, val completed: Int, val tasks: List<TaskEntity>, val shortage: Int)

fun catchUp(task: TaskEntity, completed: Int, days: List<DailyScheduleSnapshot>, now: LocalDateTime): CatchUp {
    val work = requireNotNull(task.work())
    val g = work.remaining(task,completed)
    val plan = GoalPlanner.distribute(g, days, now, recovery=true)
    val extra = plan.days.map { day ->
        TaskEntity(title="补做 · " + work.exercise.name + " " + day.count + g.unit,
            description=work.exercise.method + "（原定 " + task.scheduledDate + "）",
            taskType=TaskType.PROJECT, scheduledDate=day.date, scheduledTime=day.time,
            priority=g.priority, priorityLocked=true, durationMinutes=day.minutes, projectGroup=g.title,
            planWork=work.copy(amount=day.count,originId=task.id,completed=null,reviewedAt=null).encode())
    }
    return CatchUp(work, completed, extra, plan.shortage)
}

data class WorkSummary(val text: String, val fraction: Float?)

fun workSummary(tasks: List<TaskEntity>): WorkSummary {
    val entries = tasks.mapNotNull { task -> task.work()?.let { task to it } }
    val ids = tasks.map { it.id }.toSet()
    var expected = 0L
    var earned = 0L
    val text = entries.groupBy { it.second.exercise }.map { (ex, rows) ->
        val total = rows.sumOf { (_,w) -> if (w.originId in ids) 0L else w.amount.toLong() }
        val done = rows.sumOf { (t,w) ->
            when (t.status) {
                TaskStatus.DONE -> w.amount
                TaskStatus.MISSED -> w.completed ?: 0
                TaskStatus.TODO -> 0
            }.toLong()
        }
        expected += total * ex.cost
        earned += done * ex.cost
        ex.name + " " + done + "/" + total + ex.unit
    }.joinToString("   ")
    return WorkSummary(text,if (expected>0) (earned.toFloat()/expected).coerceIn(0f,1f) else null)
}
