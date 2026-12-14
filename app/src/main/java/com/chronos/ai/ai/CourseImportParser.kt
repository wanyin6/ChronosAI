package com.chronos.ai.ai

import com.chronos.ai.data.local.entity.CourseEntity
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * 本地 .ics (RFC 5545) 课表解析器
 */
class CourseImportParser {

    private val basicDateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

    fun parseIcs(icsContent: String): List<CourseEntity> {
        val normalized = icsContent.replace("\r\n ", "").replace("\r\n\t", "")
        val lines = normalized.lines()
        val courses = mutableListOf<CourseEntity>()

        var inEvent = false
        var summary = ""
        var location = ""
        var dtStartRaw = ""
        var dtEndRaw = ""

        for (rawLine in lines) {
            val line = rawLine.trim()
            when {
                line == "BEGIN:VEVENT" -> {
                    inEvent = true
                    summary = ""
                    location = ""
                    dtStartRaw = ""
                    dtEndRaw = ""
                }
                line == "END:VEVENT" -> {
                    if (inEvent && summary.isNotBlank() && dtStartRaw.isNotBlank()) {
                        val startDt = parseIcsDateTime(dtStartRaw)
                        val endDt = parseIcsDateTime(dtEndRaw)
                        if (startDt != null) {
                            val endTimeStr = endDt?.toLocalTime()?.format(DateTimeFormatter.ofPattern("HH:mm"))
                                ?: startDt.toLocalTime().plusMinutes(90).format(DateTimeFormatter.ofPattern("HH:mm"))
                            courses.add(
                                CourseEntity(
                                    courseName = summary,
                                    dayOfWeek = startDt.dayOfWeek.value,
                                    startTime = startDt.toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm")),
                                    endTime = endTimeStr,
                                    location = location,
                                    startWeek = 1,
                                    endWeek = 20
                                )
                            )
                        }
                    }
                    inEvent = false
                }
                inEvent -> {
                    val colonIdx = line.indexOf(':')
                    if (colonIdx > 0) {
                        val key = line.substring(0, colonIdx).substringBefore(';')
                        val value = line.substring(colonIdx + 1).trim()
                        when (key) {
                            "SUMMARY" -> summary = value
                            "LOCATION" -> location = value
                            "DTSTART" -> dtStartRaw = value
                            "DTEND" -> dtEndRaw = value
                        }
                    }
                }
            }
        }

        return courses.distinctBy { listOf(it.courseName, it.dayOfWeek, it.startTime, it.endTime) }
    }

    private fun parseIcsDateTime(raw: String): ZonedDateTime? {
        val clean = raw.trim()
        if (clean.length < 15) return null
        val core = clean.take(15)
        return runCatching {
            val ldt = LocalDateTime.parse(core, basicDateTimeFormatter)
            if (clean.endsWith("Z")) {
                ldt.atZone(ZoneId.of("UTC")).withZoneSameInstant(ZoneId.systemDefault())
            } else {
                ldt.atZone(ZoneId.systemDefault())
            }
        }.getOrNull()
    }
}
