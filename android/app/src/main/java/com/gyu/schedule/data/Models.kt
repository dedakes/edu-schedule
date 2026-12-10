package com.gyu.schedule.data

import com.google.gson.JsonParser

data class Course(
    val name: String,
    val teacher: String,
    val location: String,
    val day: Int,
    val start: Int,
    val end: Int,
    val weeks: List<Int>,
    val weekText: String
) {
    fun timeText(): String = "周${"一二三四五六日".getOrElse(day - 1) { '?' }} 第$start-$end 节"
}

data class Schedule(
    val termLabel: String = "",
    val hash: String = "",
    val fetchedAt: String = "",
    val studentName: String = "",
    val courses: List<Course> = emptyList(),
    val warnings: List<String> = emptyList()
) {
    val maxWeek: Int
        get() = courses.flatMap { it.weeks }.maxOrNull() ?: 20

    val maxSection: Int
        get() = courses.maxOfOrNull { it.end } ?: 12

    /** 某一周要显示的课：过滤周次后再合并相邻节次，缓存里旧的拆块数据也能正常显示。 */
    fun coursesOf(week: Int): List<Course> =
        CourseMerger.merge(courses.filter { it.weeks.isEmpty() || week in it.weeks })

    fun toJson(): String {
        val root = com.google.gson.JsonObject()
        root.addProperty("termLabel", termLabel)
        root.addProperty("hash", hash)
        root.addProperty("fetchedAt", fetchedAt)
        root.addProperty("studentName", studentName)
        val array = com.google.gson.JsonArray()
        courses.forEach { course ->
            val item = com.google.gson.JsonObject()
            item.addProperty("name", course.name)
            item.addProperty("teacher", course.teacher)
            item.addProperty("location", course.location)
            item.addProperty("day", course.day)
            item.addProperty("start", course.start)
            item.addProperty("end", course.end)
            item.addProperty("weekText", course.weekText)
            val weeks = com.google.gson.JsonArray()
            course.weeks.forEach { weeks.add(it) }
            item.add("weeks", weeks)
            array.add(item)
        }
        root.add("courses", array)
        val warns = com.google.gson.JsonArray()
        warnings.forEach { warns.add(it) }
        root.add("warnings", warns)
        return root.toString()
    }

    companion object {
        fun fromJson(json: String?): Schedule? {
            if (json.isNullOrBlank()) return null
            return try {
                val root = JsonParser.parseString(json).asJsonObject
                val courses = buildList {
                    root.getAsJsonArray("courses")?.forEach { element ->
                        val item = element.asJsonObject
                        add(
                            Course(
                                name = item.get("name")?.asString ?: "",
                                teacher = item.get("teacher")?.asString ?: "",
                                location = item.get("location")?.asString ?: "",
                                day = item.get("day")?.asInt ?: 0,
                                start = item.get("start")?.asInt ?: 0,
                                end = item.get("end")?.asInt ?: 0,
                                weeks = item.getAsJsonArray("weeks")?.map { it.asInt } ?: emptyList(),
                                weekText = item.get("weekText")?.asString ?: ""
                            )
                        )
                    }
                }
                Schedule(
                    termLabel = root.get("termLabel")?.asString ?: "",
                    hash = root.get("hash")?.asString ?: "",
                    fetchedAt = root.get("fetchedAt")?.asString ?: "",
                    studentName = root.get("studentName")?.asString ?: "",
                    courses = courses,
                    warnings = root.getAsJsonArray("warnings")?.map { it.asString } ?: emptyList()
                )
            } catch (throwable: Throwable) {
                null
            }
        }
    }
}

data class ChangeItem(val type: String, val text: String)
