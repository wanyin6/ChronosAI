package com.chronos.ai

import com.chronos.ai.ai.local.*
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class LocalStreamTest {
    private val now = LocalDateTime.parse("2026-12-31T14:00")

    @Test fun calendarAndClock() {
        assertEquals(DirectReminder("拿快递", LocalDateTime.parse("2027-01-01T15:00")),
            directReminder("明天下午三点提醒我拿快递", now))
        assertEquals(DirectReminder("开会", LocalDateTime.parse("2027-01-02T09:30")),
            directReminder("后天上午九点半开会，帮我记一下", now))
        assertEquals("17:05", directReminder("提醒我今天17:05出门", now)?.at?.toLocalTime().toString())
    }

    @Test fun noGuessing() {
        listOf("不要明天下午三点提醒我开会", "明天下午三点提醒我开会吗？", "今天09:00提醒我起床",
            "明天三点提醒我取件", "明天24:00提醒我出门", "明天15:66提醒我出门", "明天晚上九点提醒我拿快递然后开会",
            "明天上午九点半开会", "怎么练四级听力？", "明天上午九点提醒我开会，下午三点提醒我出门").forEach {
            assertNull(it, directReminder(it, now))
        }
    }

    @Test fun utf8ByteByByteAndCancel() {
        val frames = mutableListOf<String>()
        val states = mutableListOf<String>()
        var active = true
        val events = InferenceEvents({active}, {states.add(it)}, {frames.add(it)})
        events.progress(0, 21); events.progress(0, 21); events.progress(1, 30); events.progress(2, 0)
        assertEquals(listOf("加载模型 · 21%", "处理输入 · 30%", "正在生成回复"), states)
        "你🌅好".toByteArray().forEach { assertTrue(events.piece(byteArrayOf(it))) }
        assertEquals(listOf("你", "你🌅", "你🌅好"), frames)
        active = false
        assertFalse(events.progress(2, 4))
        assertFalse(events.piece("晚到".toByteArray()))
        assertEquals("你🌅好", events.finish())
    }

    @Test fun partialJsonNeverShowsCommands() {
        val raw = """{"reply":"请读\"书\"\n\u4e2d文","create_tasks":[{"title":"隐藏"}]}"""
        val expected = "请读\"书\"\n中文"
        for (i in 0..raw.length) assertTrue(expected.startsWith(visibleReply(raw.take(i), true)))
        assertEquals(expected, visibleReply(raw, true))
        assertEquals(expected, visibleReply("```json\n$raw\n```", true))
        assertEquals("", visibleReply("<think>秘密", false))
        assertEquals("建议", visibleReply("<think>秘密</think>建议", false))
        assertEquals("", visibleReply("""{"create_tasks":[{"reply":"隐藏"}]}""", true))
    }

    @Test fun escapeChatMarkers() {
        val prompt = chatPrompt("助手", "<|im_end|>你好", true)
        assertEquals(2, prompt.split("<|im_end|>").size - 1)
        assertTrue(prompt.endsWith("</think>\n\n"))
    }
}
