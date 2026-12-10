package com.gyu.schedule.data

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 开学时间 ↔ 第几周 的换算。
 *
 * 开学时间统一存成「第一周周一」的 `yyyy-MM-dd`：用户在设置里随便点哪天都行，
 * 保存时会自动归到那一周的周一，免得手填日期差一天就整体错一周。
 */
object TermWeek {

    const val MAX_WEEK = 30

    private const val DAY_MS = 24L * 60 * 60 * 1000

    private fun format(): SimpleDateFormat =
        SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).apply { isLenient = false }

    fun parse(text: String): Date? {
        if (text.isBlank()) return null
        return runCatching { format().parse(text.trim()) }.getOrNull()
    }

    /** 归到 date 所在那一周的周一 0 点。 */
    fun mondayOf(date: Date): Date {
        val calendar = Calendar.getInstance().apply {
            time = date
            firstDayOfWeek = Calendar.MONDAY
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        // Calendar.MONDAY = 2，换算成「本周第几天」：周一 0 … 周日 6
        val offset = (calendar.get(Calendar.DAY_OF_WEEK) + 5) % 7
        calendar.add(Calendar.DAY_OF_MONTH, -offset)
        return calendar.time
    }

    fun mondayOf(text: String): String? = parse(text)?.let { formatIt(mondayOf(it)) }

    fun formatIt(date: Date): String = format().format(date)

    fun today(): String = formatIt(mondayOf(Date()))

    /** 现在（或指定时刻）是第几周；开学日之前返回 1，解析不了返回 0。 */
    fun weekOf(termStart: String, now: Long = System.currentTimeMillis()): Int {
        val start = parse(termStart) ?: return 0
        val days = (now - start.time) / DAY_MS
        if (days < 0) return 1
        return (days / 7 + 1).toInt().coerceIn(1, MAX_WEEK)
    }

    /** 已知「今天在第 week 周」，倒推开学的那个周一。 */
    fun startFromWeek(week: Int): String {
        val calendar = Calendar.getInstance().apply {
            time = mondayOf(Date())
            add(Calendar.DAY_OF_MONTH, -(week.coerceIn(1, MAX_WEEK) - 1) * 7)
        }
        return formatIt(calendar.time)
    }

    /** 第 week 周周一到周日的日期，形如 12/7。 */
    fun datesOfWeek(termStart: String, week: Int): List<String> {
        val start = parse(termStart) ?: return emptyList()
        val calendar = Calendar.getInstance().apply {
            time = start
            add(Calendar.DAY_OF_MONTH, (week - 1) * 7)
        }
        return (0..6).map { offset ->
            val day = calendar.clone() as Calendar
            day.add(Calendar.DAY_OF_MONTH, offset)
            "${day.get(Calendar.MONTH) + 1}/${day.get(Calendar.DAY_OF_MONTH)}"
        }
    }

    /** 设置页显示的一句话说明。 */
    fun describe(termStart: String, now: Long = System.currentTimeMillis()): String {
        val start = parse(termStart) ?: return "还没设置：设置后打开 App 会自动停在当前这一周"
        val week = weekOf(termStart, now)
        return "第一周周一 ${formatIt(start)} · 今天在第 $week 周"
    }
}
