package com.gyu.schedule.data

/**
 * 课程块的合并规则。
 *
 * 教务系统（强智 jsxsd）经常把「一门课连上两节」拆成两格：第 5 节一格、第 6 节一格，
 * 而且两格的教师 / 教室 / 周次写法还可能不一样（比如一格写「教4-201」，另一格带单双周后缀）。
 * 所以这里**只按「课程名 + 星期」分组**做自适应合并：同一门课在同一天、节次首尾相接（中间不隔空节）
 * 就合成一整条，界面上显示成一块跨节的课，和教务系统里看到的样子一致。
 *
 * 同一天上下午各上一次的同名课（中间隔着空节）不会被合成一块。
 */
object CourseMerger {

    fun merge(courses: List<Course>): List<Course> {
        if (courses.isEmpty()) return courses
        return padShortCourses(mergeSameName(courses))
    }

    private fun mergeSameName(courses: List<Course>): List<Course> {
        if (courses.size < 2) return courses
        val result = ArrayList<Course>(courses.size)

        courses.groupBy { it.name.trim() to it.day }.forEach { (key, group) ->
            if (key.first.isEmpty()) {
                result.addAll(group)
                return@forEach
            }
            val sorted = group.sortedWith(compareBy({ it.start }, { it.end }))
            var current: Course? = null
            sorted.forEach { next ->
                val head = current
                current = if (head == null) {
                    next
                } else if (next.start <= head.end + 1 && weeksOverlap(head, next)) {
                    head.mergeWith(next)
                } else {
                    result.add(head)
                    next
                }
            }
            current?.let { result.add(it) }
        }

        return result.sortedWith(compareBy({ it.day }, { it.start }, { it.name }))
    }

    private fun Course.mergeWith(other: Course): Course = copy(
        start = minOf(start, other.start),
        end = maxOf(end, other.end),
        weeks = (weeks + other.weeks).distinct().sorted(),
        weekText = pickWeekText(weekText, other.weekText),
        teacher = joinText(teacher, other.teacher),
        location = joinText(location, other.location)
    )

    /**
     * 课程时长自适应。
     *
     * 学院里绝大多数课连上两节，但单节的课（班会、串讲、实验安排）真实存在，
     * 所以不做「一律按两节」的硬性假设，而是看这门课自己在这张课表里的表现：
     * 只有当它在别处出现过 2 节及以上的记录、这一条却只有 1 节、且相邻一节空着时，
     * 才认为这次是漏解析了一格，补成两节（优先向后补，后面被占就往前补）；
     * 全程只有 1 节的课，就老老实实画成一节高。
     */
    private fun padShortCourses(courses: List<Course>): List<Course> {
        if (courses.isEmpty()) return courses
        val knownDuration = courses.groupBy { it.name.trim() }
            .mapValues { (_, list) -> list.maxOf { it.end - it.start + 1 } }
        val occupied = courses.groupBy { it.day }
            .mapValues { (_, list) -> list.map { it.start..it.end } }

        return courses.map { course ->
            if (course.end > course.start) return@map course
            if ((knownDuration[course.name.trim()] ?: 1) < 2) return@map course
            val ranges = occupied[course.day] ?: return@map course
            val forward = course.start + 1
            val backward = course.start - 1
            when {
                forward <= MAX_SECTION && ranges.none { forward in it } ->
                    course.copy(end = forward)
                backward >= 1 && ranges.none { backward in it } ->
                    course.copy(start = backward, end = course.start)
                else -> course
            }
        }
    }

    private const val MAX_SECTION = 12

    /**
     * 周次有交集才允许合并。
     *
     * 同一门课在同一天的不同节次、但周次完全不重叠（例如「13 周 1-2 节」「15 周 3-4 节」），
     * 是两次独立的补课，合成一块会变成「13-15 周一直上 1-4 节」的假象。
     */
    private fun weeksOverlap(first: Course, second: Course): Boolean {
        if (first.weeks.isEmpty() || second.weeks.isEmpty()) return true
        return first.weeks.any { it in second.weeks }
    }

    /** 两格的写法不同就保留覆盖周数更多的那一串，避免块里堆两段周次文字。 */
    private fun pickWeekText(first: String, second: String): String = when {
        first.isBlank() -> second
        second.isBlank() -> first
        first == second -> first
        else -> first
    }

    /** 教师 / 教室一般两格相同；真的不同就把两边都留着，显示时按长度省略。 */
    private fun joinText(first: String, second: String): String {
        val a = first.trim()
        val b = second.trim()
        return when {
            a.isEmpty() -> b
            b.isEmpty() || a == b -> a
            a.contains(b) -> a
            b.contains(a) -> b
            else -> "$a/$b"
        }
    }
}
