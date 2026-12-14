package com.chronos.ai

import com.chronos.ai.ai.ToolRegistry
import com.chronos.ai.data.local.entity.*
import com.chronos.ai.data.local.security.isSchoolUrl
import com.chronos.ai.ui.today.*
import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.*
import com.chronos.ai.ai.workspaceChunk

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
    }

    @Test fun schoolUsesHttpsAndExactOrigin() {
        assertTrue(isSchoolUrl("https://zfjw.fjlzy.com/jwglxt/"))
        assertFalse(isSchoolUrl("http://zfjw.fjlzy.com/"))
        assertFalse(isSchoolUrl("https://zfjw.fjlzy.com:444/"))
        assertFalse(isSchoolUrl("https://example.org/"))
        assertFalse(isSchoolUrl(null))
    }

    @Test fun chunkBeyondPreviewLimit() {
        val data = "a".repeat(20000) + "末尾"
        val result = Json.parseToJsonElement(workspaceChunk(data, 20000, 100, 1, 1, null)).jsonObject
        assertEquals("末尾", result.getValue("text").jsonPrimitive.content)
        assertFalse("nextOffset" in result)
    }

    @Test fun searchCanContinuePastFirstMatch() {
        val data = "abc ABC abc"
        val result = Json.parseToJsonElement(workspaceChunk(data, 1, 4, 2, 3, "abc")).jsonObject
        assertEquals(4, result.getValue("match").jsonPrimitive.int)
        assertEquals(5, result.getValue("nextOffset").jsonPrimitive.int)
        assertEquals(3, result.getValue("parts").jsonPrimitive.int)
    }
}
