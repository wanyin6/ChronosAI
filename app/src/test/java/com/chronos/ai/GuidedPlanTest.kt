package com.chronos.ai

import com.chronos.ai.data.local.entity.*
import com.chronos.ai.data.repository.*
import java.time.*
import org.junit.Assert.*
import org.junit.Test

class GuidedPlanTest {
    private val date = LocalDate.of(2026,12,14)
    private val now = date.atTime(10,0)
    private val goal = GoalSpec("考四级","",1,0,date.plusDays(45),LocalTime.of(19,0),
        LocalTime.of(21,0),1,60,false,TaskPriority.HIGH,"cet",focus="听力")
    private fun day(n:Int, tasks:List<TaskEntity> = emptyList()): DailyScheduleSnapshot {
        val d = date.plusDays(n.toLong())
        return DailyScheduleSnapshot(d.toString(),d.dayOfWeek.value,1,emptyList(),tasks)
    }
    private val calendar = (0..45).map { day(it) }
    private val work = PlanWork(goal.due.toString(),"19:00","21:00",60,false,20,Exercise("新词","词",1,"造句"))
    private val item = TaskEntity(title="词",scheduledDate=date.minusDays(1).toString(),projectGroup=goal.title,planWork=work.encode())
    @Test fun extractHintsButNeverInventAnExamDay() {
        val result = goalHints("我想在6月12号考四级，基础弱，听力不好，每天只有半小时",date)
        assertEquals(GoalHints("2027-06-12","30","听力","入门"),result)
        assertEquals(null,goalHints("下个月考四级",date).due)
        assertEquals(null,goalHints("2月31日考试",date).due)
        assertEquals("2026-12-24",goalHints("10天后汇报",date).due)
    }
    @Test fun goalWithoutUserQuantities() {
        val plan = GoalPlanner.plan(goal,calendar,now)
        val topics = plan.days.map { it.exercise!!.name }.toSet()
        assertTrue(topics.containsAll(setOf("摸底","新词","精听","限时阅读","写作","翻译","计时训练","错题回测")))
        assertTrue(plan.days.all { it.count>0 && it.exercise!!.method.isNotBlank() && it.date<goal.due.toString() })
        assertTrue(plan.days.groupBy { it.date }.all { (_,a) -> a.sumOf { it.minutes } <= 60 })
        assertTrue(plan.tasks(goal).all { it.work() != null })
        assertFalse(plan.days.filter { it.phase=="考前巩固" }.any { it.exercise!!.name=="新词" })
    }
    @Test fun reducesLoadOnBusyDays() {
        val packed = calendar.map { it.copy(tasks=List(6) { i -> TaskEntity(title="会议",scheduledDate=it.date,scheduledTime="0$i:00") }) }
        fun total(days:List<DailyScheduleSnapshot>) = GoalPlanner.plan(goal,days,now).days.sumOf { it.minutes }
        assertTrue(total(packed)<total(calendar))
    }
    @Test fun partialCreditSurvivesCatchUpWithoutInflatingTarget() {
        val saved = item.copy(id=55)
        val result = catchUp(saved,13,calendar,now)
        assertEquals(date.toString(),result.tasks.single().scheduledDate)
        val reviewed = saved.copy(status=TaskStatus.MISSED,planWork=work.copy(completed=13).encode())
        assertEquals("新词 13/20词",workSummary(listOf(reviewed)+result.tasks).text)
        val done = result.tasks.single().copy(id=56,status=TaskStatus.DONE)
        assertEquals("新词 20/20词",workSummary(listOf(reviewed,done)).text)
    }
    @Test fun partialOnlyReplansTheGap() {
        val result=catchUp(item,13,calendar,now)
        assertEquals(7,result.tasks.sumOf { it.work()!!.amount })
        assertEquals(0,result.shortage)
        assertTrue(result.tasks.all { it.scheduledDate >= date.toString() && it.scheduledDate<goal.due.toString() })
    }
    @Test fun fullDayAndExpiredNeverForceWork() {
        val taken = item.copy(scheduledDate=date.toString(),durationMinutes=60,scheduledTime="19:00")
        assertEquals(20,catchUp(item,0,listOf(day(0,listOf(taken))),now).shortage)
        assertEquals(20,catchUp(item,0,calendar,goal.due.atStartOfDay()).shortage)
    }
    @Test fun noSilentRepetitionOfFinishedWork() {
        assertThrows(IllegalArgumentException::class.java) { catchUp(item,20,calendar,now) }
        assertThrows(IllegalArgumentException::class.java) { catchUp(item,-1,calendar,now) }
    }
    @Test fun nonStudentTracks() {
        val tracks = listOf("搜集资料","撰写","演练").map { Exercise(it,"项",15,"记录结果") }
        val spec=goal.copy(strategy="guided",tracks=tracks)
        assertEquals(tracks,GoalPlanner.plan(spec,calendar,now).days.map { it.exercise }.distinct())
    }
}
