package com.gyu.schedule.net

import com.gyu.schedule.data.Course
import com.gyu.schedule.data.CourseMerger
import com.gyu.schedule.data.TermWeek
import org.jsoup.Jsoup
import java.util.Calendar
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/**
 * 课表 HTML 解析（对应后端 parser.py 的移植版）。
 *
 * 强智 jsxsd 的课表页是「节次 × 星期」的表格，单元格里用若干 div.kbcontent 放课程：
 *
 *     高等数学
 *     1-16周
 *     张三
 *     教1-101
 *
 * 不同版本排布略有差别，这里做了容错：先按表头找「星期X」列，再按行首节次文字
 * 推断第几节，单元格里逐行判断哪一行是周次 / 地点 / 教师。
 */
object ScheduleParser {

    data class Parsed(val courses: List<Course>, val warnings: List<String>)

    data class TermInfo(val xn: String, val xq: String, val label: String)

    private val WEEKDAY_MAP = mapOf(
        "一" to 1, "二" to 2, "三" to 3, "四" to 4,
        "五" to 5, "六" to 6, "日" to 7, "天" to 7
    )

    private val WEEK_TOKEN_RE =
        Regex("(\\d+(?:\\s*-\\s*\\d+)?(?:\\s*,\\s*\\d+(?:\\s*-\\s*\\d+)?)*)\\s*[（(]?\\s*周")

    /** 新版页面把节次写在周次后面：「1-5,7-18(周)[01-02节]」。 */
    private val SECTION_BRACKET_RE = Regex("\\[\\s*(\\d{1,2})\\s*(?:-\\s*(\\d{1,2}))?\\s*节\\s*]")

    private val LOCATION_HINT_RE =
        Regex("(楼|室|馆|场|中心|实验|机房|校区|教学楼|操场|体育馆|附中|A\\d|B\\d|C\\d|D\\d|E\\d)")

    private val TEACHER_RE = Regex("^[\\u4e00-\\u9fa5]{2,5}$")

    private val SECTION_SEP_RE = Regex("-{4,}|={4,}|＿{2,}")

    private val WEEKDAY_HEADER_RE = Regex("星期([一二三四五六日天])")

    // ---------------------------------------------------------------- 周次

    /** "1-16周" / "1-8周(单)" / "3-5,7,9周" → 周次列表 + 原文。 */
    fun parseWeeks(text: String): Pair<List<Int>, String> {
        if (text.isBlank() || !text.contains("周")) return emptyList<Int>() to ""
        val normalized = text
            .replace("，", ",")
            .replace("－", "-")
            .replace("—", "-")
            .replace("～", "-")
            .replace("~", "-")
            .replace(" ", "")

        val weeks = sortedSetOf<Int>()
        WEEK_TOKEN_RE.findAll(normalized).forEach { match ->
            match.groupValues[1].split(",").forEach part@{ part ->
                val piece = part.trim()
                if (piece.isEmpty()) return@part
                if (piece.contains("-")) {
                    val bounds = piece.split("-")
                    val start = bounds.getOrNull(0)?.toIntOrNull() ?: return@part
                    val end = bounds.getOrNull(1)?.toIntOrNull() ?: return@part
                    val from = minOf(start, end)
                    val to = minOf(maxOf(start, end), 30)
                    for (week in from..to) weeks.add(week)
                } else {
                    piece.toIntOrNull()?.let { weeks.add(it) }
                }
            }
        }

        val onlyOdd = normalized.contains("单") && !normalized.contains("双")
        val onlyEven = normalized.contains("双") && !normalized.contains("单")
        val result = when {
            onlyOdd -> weeks.filter { it % 2 == 1 }
            onlyEven -> weeks.filter { it % 2 == 0 }
            else -> weeks.toList()
        }
        return result to text.trim()
            .replace("（周)", "周")
            .replace("(周)", "周")
            .replace("（周）", "周")
            .replace("(周）", "周")
    }

    // ---------------------------------------------------------------- 节次

    /** 由行首文字（"第一二节"、"第一大节"、"1-2节"、"3,4"）推断起止节次。 */
    private fun rowSections(label: String, rowIndex: Int, rowTotal: Int): Pair<Int, Int> {
        var nums = Regex("\\d+").findAll(label).map { it.value.toInt() }.toList()
        // 真实页面的节次列写的是「第一二节」「第九十节」，没有阿拉伯数字，要按中文数字拆
        if (nums.isEmpty()) nums = chineseNumbers(label)
        if (nums.size >= 2) return minOf(nums[0], nums[1]) to maxOf(nums[0], nums[1])
        if (nums.size == 1) return nums[0] to nums[0]
        return when {
            rowTotal == 5 -> listOf(1 to 2, 3 to 4, 5 to 6, 7 to 8, 9 to 10)[minOf(rowIndex, 4)]
            rowTotal == 6 -> listOf(1 to 2, 3 to 4, 5 to 6, 7 to 8, 9 to 10, 11 to 12)[minOf(rowIndex, 5)]
            rowTotal >= 10 -> (rowIndex + 1) to (rowIndex + 1)
            else -> (rowIndex * 2 + 1) to (rowIndex * 2 + 2)
        }
    }

    /** 「第一二节」→ [1,2]、「第九十节」→ [9,10]、「第十一十二节」→ [11,12]。 */
    private fun chineseNumbers(text: String): List<Int> {
        var s = text
        mapOf("十一" to 11, "十二" to 12, "十三" to 13, "十四" to 14).forEach { (key, value) ->
            s = s.replace(key, "$value,")
        }
        s = s.replace("十", "10,")
        listOf('一', '二', '三', '四', '五', '六', '七', '八', '九')
            .forEachIndexed { index, char -> s = s.replace(char.toString(), "${index + 1},") }
        return Regex("\\d+").findAll(s).map { it.value.toInt() }.toList()
    }

    // ---------------------------------------------------------------- 单元格

    private fun buildCourse(
        lines: List<String>,
        day: Int,
        secStart: Int,
        secEnd: Int
    ): Course? {
        if (lines.isEmpty()) return null
        val name = lines[0].trim()
        if (name.isEmpty() || name == "-" || name == "—") return null

        var weeks: List<Int> = emptyList()
        var weekText = ""
        val others = mutableListOf<String>()
        lines.drop(1).forEach { line ->
            if (weekText.isEmpty()) {
                val (parsed, raw) = parseWeeks(line)
                if (parsed.isNotEmpty()) {
                    weeks = parsed
                    weekText = raw
                    return@forEach
                }
            }
            if (line.isNotBlank()) others.add(line.trim())
        }

        var locationIndex: Int? = others.indexOfFirst { item ->
            LOCATION_HINT_RE.containsMatchIn(item) && !TEACHER_RE.matches(item)
        }.takeIf { it >= 0 }
        if (locationIndex == null && others.size >= 2) locationIndex = others.size - 1

        val location = locationIndex?.let { others[it] } ?: ""
        val rest = others.filterIndexed { index, _ -> index != locationIndex }
        val teacher = cleanTeacher(rest.firstOrNull().orEmpty())

        return Course(
            name = name,
            teacher = teacher,
            location = location,
            day = day,
            start = secStart,
            end = secEnd,
            weeks = weeks,
            weekText = weekText.ifBlank { compressWeeks(weeks) }
        )
    }

    /** "朱杰副教授" → "朱杰"；"孙浩强讲师,赵娜其他" → "孙浩强,赵娜"。 */
    private fun cleanTeacher(raw: String): String {
        if (raw.isBlank()) return ""
        return raw.split(",", "，", "、")
            .map { piece ->
                piece.trim().replace(
                    Regex("(副教授|教授|讲师|助教|高级实验师|实验师|研究员|其他)$"), ""
                )
            }
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(",")
    }

    /** 周次列表 → "1-5,7-18周"。 */
    private fun compressWeeks(weeks: List<Int>): String {
        val sorted = weeks.distinct().sorted()
        if (sorted.isEmpty()) return ""
        val parts = mutableListOf<String>()
        var from = sorted.first()
        var to = from
        for (index in 1..sorted.size) {
            val current = sorted.getOrNull(index)
            if (current != null && current == to + 1) {
                to = current
                continue
            }
            parts.add(if (from == to) "$from" else "$from-$to")
            if (current != null) {
                from = current
                to = current
            }
        }
        return parts.joinToString(",") + "周"
    }

    private fun isHidden(element: Element): Boolean {
        val style = element.attr("style").lowercase().replace(" ", "")
        return style.contains("display:none") || element.attr("hidden").isNotEmpty()
    }

    /**
     * 真实「学期理论课表」的结构：一门课一个 `<div class="kbcontent">`，
     * 字段靠 `<font>` 的属性区分——
     * `title='教师'`、`title='周次(节次)'`（形如 `1-5,7-18(周)[01-02节]`）、`title='教室'`；
     * 另外还有 `name='jxlmc'`（教学楼）、`name='tzdbh'`（通知单编号）、`name='ktmcstr'`（班级）、
     * `name='bzstr'`（备注）等等，这些是隐藏字段，不该当成教师或教室。
     */
    private fun structuredCourses(
        block: Element,
        day: Int,
        secStart: Int,
        secEnd: Int
    ): List<Course> {
        val fonts = block.select("font")
        if (fonts.isEmpty()) return emptyList()

        val result = mutableListOf<Course>()
        var name = ""
        var teacher = ""
        var location = ""
        var weekText = ""
        var weeks: List<Int> = emptyList()
        var start = secStart
        var end = secEnd

        fun flush() {
            if (name.isBlank()) return
            result.add(
                Course(
                    name = name,
                    teacher = cleanTeacher(teacher),
                    location = location,
                    day = day,
                    start = start,
                    end = end,
                    weeks = weeks,
                    weekText = weekText.ifBlank { compressWeeks(weeks) }
                )
            )
            name = ""
            teacher = ""
            location = ""
            weekText = ""
            weeks = emptyList()
            start = secStart
            end = secEnd
        }

        // 一个 div 里可能顺着塞了好几门课：每出现一个「没有 title/name 的 font」就是新的一门课
        fonts.forEach { font ->
            if (isHidden(font)) return@forEach
            val text = font.text().replace('\u00a0', ' ').trim()
            if (text.isEmpty()) return@forEach
            val title = font.attr("title").trim()
            val field = font.attr("name").trim()
            when {
                field == "jxlmc" || field == "tzdbh" || field == "ktmcstr" ||
                    field == "bzstr" || field == "xsks" || field == "wkxx" -> Unit
                title == "教师" -> if (teacher.isBlank()) teacher = text
                title == "教室" -> if (location.isBlank()) location = text
                title.contains("周次") -> {
                    val (parsed, raw) = parseWeeks(text)
                    if (parsed.isNotEmpty()) {
                        weeks = parsed
                        weekText = raw.replace(SECTION_BRACKET_RE, "").trim()
                        SECTION_BRACKET_RE.find(text)?.let { match ->
                            val from = match.groupValues[1].toIntOrNull()
                            val to = match.groupValues[2].toIntOrNull() ?: from
                            if (from != null) {
                                start = minOf(from, to ?: from)
                                end = maxOf(from, to ?: from)
                            }
                        }
                    }
                }
                title.isNotEmpty() || field.isNotEmpty() -> Unit
                else -> {
                    flush()
                    name = text
                }
            }
        }
        flush()
        return result
    }

    /** 同一个格子里同一门课的多个 div（详情版 / 简版）合成一条，周次取并集。 */
    private fun mergeSameCell(courses: List<Course>): List<Course> {
        val grouped = linkedMapOf<String, Course>()
        courses.forEach { course ->
            val key = "${course.name.trim()}|${course.day}|${course.start}|${course.end}"
            val old = grouped[key]
            grouped[key] = if (old == null) {
                course
            } else {
                val weeks = (old.weeks + course.weeks).distinct().sorted()
                old.copy(
                    teacher = old.teacher.ifBlank { course.teacher },
                    location = old.location.ifBlank { course.location },
                    weeks = weeks,
                    weekText = if (weeks == old.weeks) old.weekText else compressWeeks(weeks)
                )
            }
        }
        return grouped.values.toList()
    }

    /** 把 <br> 变成换行，再按连续横线切出多门课。 */
    private fun cellCourses(cell: Element, day: Int, secStart: Int, secEnd: Int): List<Course> {
        val blocks = cell.select("div[class*=kbcontent]").toList().filter { it.text().isNotBlank() }
        val courses = mutableListOf<Course>()

        val sources: List<Element> = blocks.ifEmpty { listOf(cell) }
        sources.forEach { block ->
            val structured = structuredCourses(block, day, secStart, secEnd)
            if (structured.isNotEmpty()) {
                courses.addAll(structured)
                return@forEach
            }
            val text = textWithBreaks(block)
            SECTION_SEP_RE.split(text).forEach { chunk ->
                val lines = chunk.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
                buildCourse(lines, day, secStart, secEnd)?.let { courses.add(it) }
            }
        }
        return mergeSameCell(courses)
    }

    private fun textWithBreaks(node: Node): String {
        val builder = StringBuilder()
        fun walk(current: Node) {
            when (current) {
                is TextNode -> builder.append(current.wholeText)
                is Element -> {
                    val tag = current.tagName().lowercase()
                    // 新版「学期理论课表」用 <p>/<div> 分行，不换行的话课名和教师会粘在一起
                    if (tag in BLOCK_TAGS) {
                        builder.append('\n')
                        current.childNodes().forEach { walk(it) }
                        builder.append('\n')
                    } else {
                        current.childNodes().forEach { walk(it) }
                    }
                }
                else -> current.childNodes().forEach { walk(it) }
            }
        }
        walk(node)
        return builder.toString()
    }

    private val BLOCK_TAGS = setOf("br", "p", "div", "li", "tr", "td")

    // ---------------------------------------------------------------- 页面

    private fun findTable(doc: Document): Element? {
        doc.selectFirst("table#timetable")?.let { return it }
        doc.selectFirst("table#kbtable")?.let { return it }

        // 兜底：挑「星期」表头最多的那张表，别被页面上的搜索表单表格骗了
        var best: Element? = null
        var bestScore = 0
        doc.select("table").forEach { table ->
            val rows = table.select("tr")
            if (rows.size < 3) return@forEach
            val score = rows.take(3).sumOf { row ->
                row.select("th,td").count { cell -> WEEKDAY_HEADER_RE.containsMatchIn(cell.text()) }
            }
            if (score > bestScore) {
                bestScore = score
                best = table
            }
        }
        return if (bestScore >= 5) best else null
    }

    fun parseSchedule(html: String): Parsed {
        val warnings = mutableListOf<String>()
        val doc = runCatching { Jsoup.parse(html) }.getOrElse {
            return Parsed(emptyList(), listOf("课表页面内容异常，无法解析"))
        }

        val table = findTable(doc)
        if (table == null) {
            val body = doc.text()
            warnings.add(
                if (body.contains("没有") && body.contains("课表")) "教务系统返回：暂无课表数据"
                else "页面里没有找到课表表格，可能登录状态失效或页面结构变了"
            )
            return Parsed(emptyList(), warnings)
        }

        val rows = table.select("tr")
        if (rows.isEmpty()) return Parsed(emptyList(), listOf("课表表格是空的"))

        // 1) 找表头，确定「第几列 = 星期几」
        var dayCols: Map<Int, Int> = emptyMap()
        var headerIndex = -1
        for (index in 0 until minOf(3, rows.size)) {
            val found = linkedMapOf<Int, Int>()
            rows[index].select("th,td").forEachIndexed { column, cell ->
                val match = WEEKDAY_HEADER_RE.find(cell.text())
                if (match != null) {
                    WEEKDAY_MAP[match.groupValues[1]]?.let { found[column] = it }
                }
            }
            if (found.size >= 5) {
                dayCols = found
                headerIndex = index
                break
            }
        }
        if (dayCols.isEmpty()) {
            dayCols = (1..7).associateWith { it }
            headerIndex = 0
            warnings.add("表头没识别到「星期X」，按默认 7 列解析")
        }

        val dataRows = rows.drop(headerIndex + 1).filter { it.select("th,td").isNotEmpty() }
        val totalRows = dataRows.size
        val collected = mutableListOf<Course>()

        // 有些课表用 rowspan 把一个单元格竖着占两行（两节课），
        // 这里记住「哪一列还被上方单元格占着」，否则后面的星期会整体错位、课也只落到一节上
        val occupied = mutableMapOf<Int, Int>()

        dataRows.forEachIndexed { index, row ->
            val cells = row.select("th,td")
            val label = cells.firstOrNull()?.text().orEmpty()
            val (secStart, secEnd) = rowSections(label, index, totalRows)
            val perRow = (secEnd - secStart + 1).coerceAtLeast(1)

            var column = 0
            cells.forEach { cell ->
                while ((occupied[column] ?: 0) > 0) column++

                val colSpan = cell.attr("colspan").toIntOrNull()?.coerceIn(1, 7) ?: 1
                val rowSpan = cell.attr("rowspan").toIntOrNull()?.coerceIn(1, 12) ?: 1
                val cellEnd = secEnd + (rowSpan - 1) * perRow

                val day = dayCols[column]
                if (day != null) {
                    collected.addAll(cellCourses(cell, day, secStart, cellEnd))
                }
                if (rowSpan > 1) {
                    for (col in column until column + colSpan) occupied[col] = rowSpan
                }
                column += colSpan
            }

            occupied.keys.toList().forEach { col ->
                val left = (occupied[col] ?: 0) - 1
                if (left <= 0) occupied.remove(col) else occupied[col] = left
            }
        }

        // 2) 同一门课在合并单元格 / 一行多个 div 里会重复出现，先按「课程名 + 星期 + 节次」合成一条
        val courses = mergeAdjacent(mergeSameCell(collected))

        if (courses.isEmpty()) {
            warnings.add("课表页解析到 0 门课，可能需要按实际页面调整解析规则")
        }
        return Parsed(courses, warnings)
    }

    /**
     * 合并相邻节次：教务系统常把「一门两节课」拆成两行（第5节一格、第6节一格），
     * 具体规则见 [CourseMerger]——只按课程名 + 星期判断，教师/教室/周次写法不同也照样合并。
     */
    private fun mergeAdjacent(courses: List<Course>): List<Course> = CourseMerger.merge(courses)

    /** 从下拉框里取学年 / 学期。 */
    fun parseTerms(html: String): TermInfo {
        val doc = runCatching { Jsoup.parse(html) }.getOrNull() ?: return TermInfo("", "", "")
        var xn = ""
        var xq = ""

        doc.selectFirst("select[name=xn]")?.let { select ->
            select.select("option").firstOrNull { it.hasAttr("selected") }?.let {
                xn = it.attr("value").trim()
            }
        }
        doc.selectFirst("select[name=xq]")?.let { select ->
            select.select("option").firstOrNull { it.hasAttr("selected") }?.let {
                xq = it.attr("value").trim()
            }
        }

        var label = if (xn.isNotBlank() && xq.isNotBlank()) "$xn 学年第 $xq 学期" else ""
        if (label.isBlank()) {
            val match = Regex("(20\\d{2}-20\\d{2})\\s*学年\\s*第?([一二1-4])\\s*学期")
                .find(doc.text())
            if (match != null) {
                xn = match.groupValues[1]
                label = "${match.groupValues[1]} 学年 第${match.groupValues[2]}学期"
            }
        }
        // 真实「学期理论课表」页面上没有学年学期下拉框，按当前月份给个合理的默认值
        if (label.isBlank()) label = guessTermLabel()
        return TermInfo(xn, xq, label)
    }

    private fun guessTermLabel(): String {
        val calendar = Calendar.getInstance()
        val month = calendar.get(Calendar.MONTH) + 1
        val year = calendar.get(Calendar.YEAR)
        return when {
            month in 9..12 -> "$year-${year + 1} 学年 第1学期"
            month == 1 -> "${year - 1}-$year 学年 第1学期"
            else -> "${year - 1}-$year 学年 第2学期"
        }
    }

    /**
     * 页面里如果写着「当前第 12 周」或在周次下拉框里选了某一周，就顺手取出来，
     * 作为「今天在第几周」的默认值（用户没自己设开学时间时才用）。
     */
    fun parseWeekHint(html: String): Int? {
        val doc = runCatching { Jsoup.parse(html) }.getOrNull() ?: return null
        val fromSelect = doc.selectFirst("select[name=zc]")
            ?.select("option")
            ?.firstOrNull { it.hasAttr("selected") }
            ?.text()
            ?.filter { it.isDigit() }
            ?.toIntOrNull()
        if (fromSelect != null && fromSelect in 1..TermWeek.MAX_WEEK) return fromSelect

        val text = doc.text()
        val patterns = listOf(
            Regex("当前\\s*第\\s*(\\d{1,2})\\s*周"),
            Regex("第\\s*(\\d{1,2})\\s*周\\s*[（(]\\s*本周"),
            Regex("本周\\s*第\\s*(\\d{1,2})\\s*周")
        )
        for (pattern in patterns) {
            val value = pattern.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (value != null && value in 1..TermWeek.MAX_WEEK) return value
        }
        return null
    }

    fun parseStudentName(html: String): String {
        // 只在前半部分（课表表格之前）找，课表里的「【第三教学楼】【体育场地】」不能当人名
        val head = html.substringBefore("id=\"timetable\"", html).substringBefore("id='timetable'", html)
        val text = runCatching { Jsoup.parse(head).text() }.getOrNull().orEmpty()
        if (text.isBlank()) return ""
        Regex("【([\\u4e00-\\u9fa5]{2,4})】").find(text)?.let { match ->
            val name = match.groupValues[1]
            if (!name.contains("楼") && !name.contains("场") && !name.contains("室") &&
                !name.contains("中心") && !name.contains("馆")
            ) {
                return name
            }
        }
        Regex("([\\u4e00-\\u9fa5]{2,4})同学").find(text)?.let { return it.groupValues[1] }
        return ""
    }
}
