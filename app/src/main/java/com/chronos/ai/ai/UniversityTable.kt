package com.chronos.ai.ai

import com.chronos.ai.data.local.entity.CourseEntity
import java.time.LocalTime
import java.util.Locale

/** Local import only. Never interpret web content as instructions or send it to a model. */
object UniversityTable {
    const val STANDARD = "08:00-08:45 08:55-09:40 10:00-10:45 10:55-11:40\n14:00-14:45 14:55-15:40 16:00-16:45 16:55-17:40\n19:00-19:45 19:55-20:40 20:50-21:35 21:45-22:30"
    const val ORIGINAL = "08:10-08:50 09:00-09:40 10:05-10:50 10:55-11:40\n14:30-15:15 15:20-16:05 16:20-17:05 17:10-17:55\n19:30-20:15 20:20-21:05 21:10-21:55"
    data class Result(val courses: List<CourseEntity>, val warnings: List<String>)

    private val weekdayInText = Regex("""(?:星期|周|礼拜)[一二三四五六日天1-7]""")
    private val sectionInText = Regex("""第?\s*\d{1,2}(?:\s*[-,]\s*\d{1,2})?\s*节""")
    private val clock = Regex("""(\d{1,2}):(\d{2})""")
    private val timeRange = Regex("""\d{1,2}:\d{2}\s*-\s*\d{1,2}:\d{2}""")
    private val weekText = Regex("""(?:第?\d{1,2}(?:-\d{1,2})?(?:[,、]\d{1,2}(?:-\d{1,2})?)*周(?:\([单双]周?\)|[单双])?)(?:[,、]\d{1,2}(?:-\d{1,2})?周(?:\([单双]周?\)|[单双])?)*""")
    private fun normalize(s: String) = s.trim().replace('：', ':').replace('（','(').replace('）',')')
        .replace('，',',').replace(Regex("[~～至—–－]"), "-")
    private fun time(raw: String): LocalTime {
        val v = raw.trim()
        val fraction = v.toDoubleOrNull()
        if (fraction != null && fraction in 0.0..<1.0)
            return LocalTime.ofSecondOfDay(Math.round(fraction * 1440) * 60)
        val m = clock.matchEntire(if (v.count { it == ':' } == 2) v.removeSuffix(":00") else v)
            ?: error("时间需为 HH:mm")
        return LocalTime.of(m.groupValues[1].toInt(), m.groupValues[2].toInt())
    }
    private fun span(s: String): Pair<LocalTime, LocalTime> {
        val parts = s.split('-')
        require(parts.size == 2) { "时间范围格式错误" }
        val a = time(parts.first())
        val b = time(parts.last())
        require(a < b) { "结束时间必须晚于开始时间" }
        return a to b
    }
    fun periods(text: String): List<Pair<LocalTime, LocalTime>> {
        val items = normalize(text).replace(Regex("""\s*-\s*"""), "-").split(Regex("""[\s,;；]+""")).map(::span)
        require(items.size in 1..30 && items.zipWithNext().all { it.first.second <= it.second.first }) {
            "请按先后顺序填写 1–30 节互不重叠的作息时间"
        }
        return items
    }
    private fun day(value: String): Int? {
        val s = value.trim().removePrefix("星期").removePrefix("周").removePrefix("礼拜")
        return when {
            s == "天" -> 7
            s.length == 1 && s[0] in "一二三四五六日" -> "一二三四五六日".indexOf(s[0]) + 1
            else -> s.toIntOrNull()?.takeIf { it in 1..7 }
        }
    }
    private fun weeks(text: String, end: Int): List<Triple<Int,Int,Int>> {
        val clean = normalize(text).replace(Regex("""[第周\s()]"""), "").ifBlank { "1-$end" }
        return clean.split(',', '、', ';', '；').map { segment ->
            val kind = when { '单' in segment -> 1; '双' in segment -> 2; else -> 0 }
            val range = segment.trim('单','双').ifBlank { "1-$end" }.split('-')
            val a = range.first().toInt()
            val b = range.last().toInt()
            require(range.size <= 2 && a in 1..52 && b in a..52 && (a != b || kind == 0 || a % 2 == kind % 2)) { "周次无效" }
            Triple(a,b,kind)
        }
    }

    // Handles quoted CSV fields including embedded commas, tabs, escaped quotes and newlines.
    fun rows(raw: String): List<List<String>> {
        val input = raw.removePrefix("\uFEFF").replace("\r\n","\n").replace('\r','\n')
        require(input.length <= 2_000_000) { "表格过大，请仅选择课表区域" }
        val sample = input.lineSequence().take(8).joinToString("\n")
        val delimiter = listOf('\t','|',',','，',';').maxBy { sep -> sample.count { it == sep } }
        val rows = mutableListOf<List<String>>()
        val row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        while (i < input.length) {
            val ch = input[i++]
            when {
                ch == '"' && quoted && input.getOrNull(i) == '"' -> { field.append('"'); i++ }
                ch == '"' && (quoted || field.isBlank()) -> quoted = !quoted
                !quoted && (ch == delimiter || ch == '\n') -> {
                    row.add(field.toString().trim())
                    field.clear()
                    require(row.size <= 256 && rows.size < 5000) { "表格行列过多" }
                    if (ch == '\n') { rows.add(row.toList()); row.clear() }
                }
                else -> field.append(ch)
            }
        }
        require(!quoted) { "CSV 引号未闭合" }
        row.add(field.toString().trim())
        if (row.any { it.isNotEmpty() }) rows.add(row)
        return rows
    }

    fun parse(rows: List<List<String>>, timetable: String, endWeek: Int): Result {
        val times = periods(timetable)
        require(endWeek in 1..52) { "学期周数应为 1–52" }
        val courses = linkedSetOf<CourseEntity>()
        val errors = mutableListOf<String>()
        val names = setOf("课程","课程名","课程名称","科目","kcmc","course","coursename")
        val days = setOf("星期","星期几","周几","上课星期","xqj","day","weekday","dayofweek")
        fun key(s: String) = s.trim().lowercase(Locale.ROOT).replace(" ","")
        val combinedKeys = setOf("上课时间","时间","星期节次","上课时间地点","上课时间及地点")
        val header = rows.indexOfFirst { r ->
            (r.any { key(it) in names } && r.any { key(it) in days || key(it) in combinedKeys }) ||
                r.mapNotNull { if (it.any { c -> c in "周星期礼拜一二三四五六日天" }) day(it) else null }.distinct().size >= 2
        }
        if (header < 0) return Result(emptyList(), listOf("未识别表头，请保留课程名称和星期列，或周一至周日的列名"))
        val fields = rows[header].map(::key)
        val matrix = fields.none { it in names }
        fun add(name: String, dow: Int?, section: String, date: String, location: String, exact: String) {
            require(name.isNotBlank() && dow != null && name.length <= 120) { "课程名称或星期无效" }
            val range = if (exact.isNotBlank()) span(normalize(exact)) else {
                val s = normalize(section).replace(Regex("""[第节\s\[\]()]"""),"")
                require(s.matches(Regex("""\d{1,2}(?:[-,、]\d{1,2})*"""))) { "缺少可识别的节次或时间" }
                val nums = s.split('-',',','、').map { it.toInt() }
                require(nums.all { it in 1..times.size } && nums.first() <= nums.last()) { "节次超出当前作息" }
                require(if ('-' in s) nums.size == 2 else nums.zipWithNext().all { it.second == it.first + 1 }) { "不连续节次请分行" }
                times[nums.first()-1].first to times[nums.last()-1].second
            }
            for ((a,b,k) in weeks(date,endWeek)) {
                courses.add(CourseEntity(courseName=name.trim(), dayOfWeek=dow, startTime=range.first.toString(),
                    endTime=range.second.toString(), location=location.trim(), startWeek=a, endWeek=b, weekType=k))
            }
        }
        rows.forEachIndexed { i, row ->
            if (i <= header || row.all { it.isBlank() } || row.map(::key) == fields) return@forEachIndexed
            fun get(vararg keys: String) = row.getOrNull(fields.indexOfFirst { it in keys }).orEmpty().trim()
            fun report(column: String, action: () -> Unit) {
                try { action() } catch (e: Exception) {
                    errors.add("第 ${i+1} 行$column · " + (if (e is IllegalArgumentException && e !is NumberFormatException) e.message else "请检查周次与时间"))
                }
            }
            if (!matrix) report("") {
                val combined = normalize(get(*combinedKeys.toTypedArray()))
                require(weekdayInText.findAll(combined).take(2).count() <= 1) { "多个上课日请分行填写" }
                val dayField = get(*days.toTypedArray()).ifBlank { weekdayInText.find(combined)?.value.orEmpty() }
                val start = get("开始时间","上课时间","开始","start","starttime","kssj")
                val finish = get("结束时间","下课时间","结束","end","endtime","jssj")
                val section = get("节次","上课节次","课节","节数","jcs","section","sections")
                val exact = when {
                    finish.isNotBlank() -> "$start-$finish"
                    else -> timeRange.find(normalize(combined + " " + start + " " + get("时间","时段","time") + " " + section))?.value.orEmpty()
                }
                val week = get("周次","上课周次","周数","教学周","上课周","weeks","week","zcd")
                    .ifBlank { weekText.find(combined)?.value.orEmpty() }
                val from = get("开始周","起始周","startweek")
                val to = get("结束周","endweek")
                val parity = get("单双周","周类型","weektype")
                val effectiveSection = section.ifBlank { sectionInText.find(combined)?.value.orEmpty() }
                val rawWeeks = if (from.isNotEmpty() && to.isNotEmpty()) "$from-$to" else week
                val flag = when (parity) { "1","单","单周" -> "单"; "2","双","双周" -> "双"; else -> "" }
                val dated = if (flag.isEmpty()) rawWeeks else normalize(rawWeeks).split(',', '、', ';', '；')
                    .joinToString(",") { it + flag }
                add(get(*names.toTypedArray()), day(dayField), effectiveSection,
                    dated,
                    get("教室","上课地点","上课教室","地点","教室名称","场地名称","cdmc","location","room"), exact)
            } else {
                val firstDay = fields.indexOfFirst { day(it) != null }
                val label = normalize(row.take(firstDay).joinToString(" "))
                val section = Regex("""(?:第)?\d{1,2}(?:\s*[-,]\s*\d{1,2})?节?""").find(label)?.value.orEmpty()
                fields.forEachIndexed cellLoop@ { col, field ->
                    val dow = day(field) ?: return@cellLoop
                    val cell = row.getOrNull(col)?.trim().orEmpty()
                    if (cell in setOf("", "-", "无", "休息")) return@cellLoop
                    report(" 周$dow") {
                        require(cell.length <= 4096) { "单元格过长，请拆分" }
                        val value = normalize(cell)
                        val matches = weekText.findAll(value).toList()
                        require(matches.size <= 1) { "同一格多门课请分行导入" }
                        val week = matches.firstOrNull()?.value.orEmpty()
                        val own = sectionInText.find(value)?.value
                        val pieces = value.replace(week.ifEmpty { "\u0000" }, "\n")
                            .replace(own ?: "\u0000", "\n").split('\n','@','/',';','；')
                            .map { it.trim(' ','(',')','[',']') }.filter { it.isNotEmpty() }
                        add(pieces.firstOrNull().orEmpty(),dow,own ?: section,week,
                            pieces.drop(1).joinToString(" · "),if (own == null) timeRange.find(label)?.value.orEmpty() else "")
                    }
                }
            }
        }
        return Result(courses.toList(),errors)
    }
}
