package com.chronos.ai

import com.chronos.ai.ai.local.*
import com.chronos.ai.data.local.entity.*
import com.chronos.ai.data.repository.DailyScheduleSnapshot
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class LocalResponseTest {
    @Test fun greetingsDoNotSwallowTasks() {
        assertEquals(QuickQuery.HELLO,quickQuery(" 你好！ "))
        assertEquals(QuickQuery.HELLO,quickQuery("Hello!"))
        assertNull(quickQuery("你好，明天提醒我开会"))
        assertNull(quickQuery("今天的安排改到下午"))
    }

    @Test fun dayLookupUsesPendingTasksAndCourses() {
        val day = DailyScheduleSnapshot("2026-12-14",1,1,
            listOf(CourseEntity(courseName="数学",dayOfWeek=1,startTime="09:00",endTime="10:00")),
            listOf(TaskEntity(title="已做",scheduledDate="2026-12-14",status=TaskStatus.DONE),
                TaskEntity(title="取件",scheduledDate="2026-12-14")))
        assertEquals("2026-12-14 的安排\n09:00  数学\n随时  取件",quickQuery("今天的安排")!!.reply(day))
        assertEquals(QuickQuery.TOMORROW,quickQuery("明天有什么安排？"))
    }

    @Test fun cancelledWaitDoesNotReleaseBusyEngine() = runBlocking {
        val gate = InferenceGate(5000)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val wanted = CompletableDeferred<Boolean>()
        val request = launch { gate.run { active ->
            entered.complete(Unit)
            release.await()
            wanted.complete(active())
            "late"
        } }
        withTimeout(3000) { entered.await(); request.cancelAndJoin() }
        assertTrue(gate.run { "duplicate" }.isFailure)
        release.complete(Unit)
        assertFalse(withTimeout(3000) { wanted.await() })
        gate.exclusive {}
        assertEquals("next",gate.run { "next" }.getOrThrow())
    }

    @Test fun timeoutIgnoresLateResult() = runBlocking {
        val gate = InferenceGate(150)
        val release = CompletableDeferred<Unit>()
        val result = gate.run { release.await(); "late" }
        release.complete(Unit)
        assertTrue(result.isFailure)
        gate.exclusive {}
        assertEquals("ready",gate.run { "ready" }.getOrThrow())
    }
}
