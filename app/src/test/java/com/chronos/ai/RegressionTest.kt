package com.chronos.ai

import com.chronos.ai.ai.ToolRegistry
import com.chronos.ai.data.local.entity.*
import com.chronos.ai.data.local.security.isSchoolUrl
import com.chronos.ai.ui.today.*
import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.*
import com.chronos.ai.ai.workspaceChunk
import com.chronos.ai.system.worker.RescheduleCandidate
import com.chronos.ai.ui.chat.canUndoSingleRollover
import com.chronos.ai.data.local.entity.CHRONOS_TURN_WRITE_COMMITTED_MARKER
import com.chronos.ai.data.local.entity.hasCommittedTurnWrites
import com.chronos.ai.data.local.backup.ChronosBackupPayload
import com.chronos.ai.data.local.backup.LocalBackupValidation
import com.chronos.ai.system.worker.validateReschedule
import com.chronos.ai.system.worker.offlineRescheduleDate
import com.chronos.ai.system.worker.offlineRescheduleDates
import com.chronos.ai.ai.sanitizeForPrompt
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class RegressionTest {
    private fun task(time: String?, priority: TaskPriority, at: Long = 1, status: TaskStatus = TaskStatus.TODO) =
        TimelineItem.TaskItem(TaskEntity(title = "test", scheduledDate = "2026-12-14",
            scheduledTime = time, priority = priority, createdAt = at, status = status))

    @Test fun timelineInterleavesFixedItems() {
        val course = TimelineItem.CourseItem(CourseEntity(courseName = "课程", dayOfWeek = 1, startTime = "08:00", endTime = "09:40"))
        val expected = listOf(task("7:30", TaskPriority.LOW), course, task("23:59", TaskPriority.NORMAL),
            task(null, TaskPriority.REDLINE), task(" ", TaskPriority.HIGH))
        assertEquals(expected, expected.reversed().sortedWith(timelineOrder))
    }

    @Test fun flexibleTasksUseStatusPriorityAndCreationTime() {
        val expected = listOf(task(null, TaskPriority.HIGH, 2), task("", TaskPriority.HIGH, 3),
            task(null, TaskPriority.LOW), task(null, TaskPriority.REDLINE, 1, TaskStatus.DONE))
        assertEquals(expected, expected.reversed().sortedWith(timelineOrder))
    }

    @Test fun activityModeIsReadOnly() {
        assertEquals(setOf("get_schedule_and_tasks", "web_search"),
            ToolRegistry.getToolDefinitions(true, true).map { it.function.name }.toSet())
        assertEquals(listOf("get_schedule_and_tasks"),
            ToolRegistry.getToolDefinitions(false, true).map { it.function.name })
    }

    @Test fun schedulingHasWorkspace() {
        val names = ToolRegistry.getToolDefinitions().map { it.function.name }
        assertTrue(names.containsAll(listOf("list_workspace_files", "read_workspace_file", "search_workspace_file")))
        assertFalse("delete_task" in names)
    }

    @Test fun schoolUsesHttpsAndExactOrigin() {
        assertTrue(isSchoolUrl("https://zfjw.fjlzy.com/jwglxt/"))
        assertFalse(isSchoolUrl("http://zfjw.fjlzy.com/"))
        assertFalse(isSchoolUrl("https://zfjw.fjlzy.com:444/"))
        assertFalse(isSchoolUrl("https://example.org/"))
        assertFalse(isSchoolUrl(null))
        assertTrue(isSchoolUrl(
            "https://jw.example.edu.cn/kbcx/index.html",
            "https://jw.example.edu.cn/login"
        ))
        assertFalse(isSchoolUrl(
            "https://evil.example.edu.cn/kbcx/index.html",
            "https://jw.example.edu.cn/login"
        ))
        assertTrue(com.chronos.ai.data.local.security.sameHttpsOrigin(
            "https://jw.example.edu.cn/logged-in",
            "https://jw.example.edu.cn/login"
        ))
        assertFalse(com.chronos.ai.data.local.security.sameHttpsOrigin(
            "https://evil.example.edu.cn/login",
            "https://jw.example.edu.cn/login"
        ))
    }

    @Test fun chunkBeyondPreviewLimit() {
        val data = "a".repeat(20000) + "末尾"
        val result = Json.parseToJsonElement(workspaceChunk(data, 20000, 100, 1, 1, null)).jsonObject
        assertEquals("末尾", result.getValue("text").jsonPrimitive.content)
        assertFalse("nextOffset" in result)
    }

    @Test fun rescheduleRejectsPastInvalidIncompleteAndAfterDeadlinePlans() {
        val today = LocalDate.parse("2026-12-14")
        val deadline = LocalDate.parse("2026-12-16").atTime(18, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val tasks = listOf(
            TaskEntity(id = 1, title = "a", scheduledDate = "2026-12-13"),
            TaskEntity(id = 2, title = "b", scheduledDate = "2026-12-13", deadline = deadline)
        )
        val valid = validateReschedule(
            listOf(
                RescheduleCandidate(1, "2026-12-15", ""),
                RescheduleCandidate(2, "2026-12-16", "19:30")
            ), tasks, today
        )
        assertEquals(LocalDate.parse("2026-12-15"), valid?.get(1)?.date)
        assertEquals("19:30", valid?.get(2)?.time)
        assertNull(validateReschedule(listOf(RescheduleCandidate(1, "2026-12-14")), tasks, today))
        assertNull(validateReschedule(
            listOf(RescheduleCandidate(1, "2026-12-13"), RescheduleCandidate(2, "2026-12-15")), tasks, today
        ))
        assertNull(validateReschedule(
            listOf(RescheduleCandidate(1, "2026-12-15"), RescheduleCandidate(2, "2026-12-17")), tasks, today
        ))
        assertNull(validateReschedule(
            listOf(RescheduleCandidate(1, "2026-12-15", "25:00"), RescheduleCandidate(2, "2026-12-15")), tasks, today
        ))
    }

    @Test fun offlineRescheduleNeverMovesPastDeadlineBackwards() {
        val today = LocalDate.parse("2026-12-14")
        val pastDeadline = LocalDate.parse("2026-12-10").atTime(18, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val futureDeadline = LocalDate.parse("2026-12-15").atTime(18, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertEquals(today, offlineRescheduleDate(TaskEntity(title = "past", scheduledDate = "2026-12-13", deadline = pastDeadline), today, 0))
        assertEquals(LocalDate.parse("2026-12-15"), offlineRescheduleDate(TaskEntity(title = "future", scheduledDate = "2026-12-13", deadline = futureDeadline), today, 8))
    }

    @Test fun offlineRescheduleRespectsTwoPerDayWhenDeadlinesClamp() {
        val today = LocalDate.parse("2026-12-14")
        fun deadline(date: String) = LocalDate.parse(date).atTime(18, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val tasks = listOf(
            TaskEntity(id = 1, title = "a", scheduledDate = "2026-12-13"),
            TaskEntity(id = 2, title = "b", scheduledDate = "2026-12-13", deadline = deadline("2026-12-14")),
            TaskEntity(id = 3, title = "c", scheduledDate = "2026-12-13", deadline = deadline("2026-12-15")),
            TaskEntity(id = 4, title = "d", scheduledDate = "2026-12-13"),
            TaskEntity(id = 5, title = "e", scheduledDate = "2026-12-13")
        )
        val dates = offlineRescheduleDates(tasks, today)
        assertEquals(LocalDate.parse("2026-12-14"), dates[1])
        assertEquals(LocalDate.parse("2026-12-14"), dates[2])
        assertEquals(LocalDate.parse("2026-12-15"), dates[3])
        assertEquals(LocalDate.parse("2026-12-15"), dates[4])
        assertEquals(LocalDate.parse("2026-12-16"), dates[5])
    }

    @Test fun retryMarkerOnlyHidesUnsafeRetryForCommittedWriter() {
        val failed = ChatMessageEntity(role = "assistant", content = "请求失败：网络中断$CHRONOS_TURN_WRITE_COMMITTED_MARKER")
        assertTrue(failed.hasCommittedTurnWrites())
        assertFalse(ChatMessageEntity(role = "assistant", content = "请求失败：网络中断").hasCommittedTurnWrites())
        assertEquals("请求失败：网络中断", sanitizeForPrompt("请求失败：网络中断$CHRONOS_TURN_WRITE_COMMITTED_MARKER"))
    }

    @Test fun rolloverUndoRejectsPostEditAndRestoresOnlySchedule() {
        val previous = TaskEntity(id = 9, title = "计划", scheduledDate = "2026-12-13", scheduledTime = "09:00", durationMinutes = 30)
        val expected = previous.copy(scheduledDate = "2026-12-14", scheduledTime = "10:00")
        val today = LocalDate.parse("2026-12-14")
        assertFalse(canUndoSingleRollover(expected, previous, null, today))
        assertTrue(canUndoSingleRollover(expected, previous, expected, today))
        assertFalse(canUndoSingleRollover(expected.copy(scheduledDate = "2026-12-15"), previous, expected, today))
        val legacyCurrent = previous.copy(scheduledDate = "2026-12-14")
        assertTrue(canUndoSingleRollover(legacyCurrent, previous, null, today))
    }

    @Test fun backupValidationRejectsMalformedRows() {
        LocalBackupValidation.validate(ChronosBackupPayload())
        try {
            LocalBackupValidation.validate(ChronosBackupPayload(tasks = listOf(TaskEntity(id = 0, title = "x", scheduledDate = "not-a-date"))))
            fail("expected malformed backup rejection")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("编号"))
        }
    }

    @Test fun searchCanContinuePastFirstMatch() {
        val data = "abc ABC abc"
        val result = Json.parseToJsonElement(workspaceChunk(data, 1, 4, 2, 3, "abc")).jsonObject
        assertEquals(4, result.getValue("match").jsonPrimitive.int)
        assertEquals(5, result.getValue("nextOffset").jsonPrimitive.int)
        assertEquals(3, result.getValue("parts").jsonPrimitive.int)
    }
}
