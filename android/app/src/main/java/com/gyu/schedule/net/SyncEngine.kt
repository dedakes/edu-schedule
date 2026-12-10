package com.gyu.schedule.net

import android.content.Context
import android.graphics.BitmapFactory
import com.gyu.schedule.data.ChangeItem
import com.gyu.schedule.data.Course
import com.gyu.schedule.data.Prefs
import com.gyu.schedule.data.Schedule
import com.gyu.schedule.data.TermWeek
import com.gyu.schedule.ocr.CaptchaOcr
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 同步引擎：手机有网就自己登录教务系统、拉课表、比对变化。
 * 不经过任何服务器——登录、解析、验证码识别都在手机里完成。
 */
object SyncEngine {

    private const val MAX_ATTEMPTS = 3

    sealed class Result {
        data class Success(
            val schedule: Schedule,
            val changed: Boolean,
            val changes: List<ChangeItem>
        ) : Result()

        /** 自动识别验证码失败，需要用户看着图片自己输一次。 */
        data class NeedCaptcha(val image: ByteArray, val hint: String) : Result()

        data class Failure(val message: String, val code: String = "") : Result()
    }

    private var session: JwxtSession? = null
    private var sessionBase: String = ""

    private fun sessionOf(context: Context, username: String, password: String): JwxtSession {
        val base = Prefs.getBaseUrl(context)
        val existing = session
        if (existing != null && sessionBase == base) {
            existing.username = username
            existing.password = password
            return existing
        }
        // 学校地址变了（换了学校/重新登录），旧会话直接作废
        existing?.clearCookies()
        return JwxtSession(context.applicationContext, username, password).also {
            session = it
            sessionBase = base
        }
    }

    /** 退出登录 / 清除缓存时调用，断开已保存的会话。 */
    fun forget() {
        session?.clearCookies()
        session = null
    }

    /**
     * @param manualCaptcha 用户手动输入的验证码；为 null 时全程自动（含自动识别）。
     */
    fun sync(
        context: Context,
        username: String,
        password: String,
        manualCaptcha: String? = null,
        verifyOnly: Boolean = false
    ): Result {
        if (username.isBlank() || password.isBlank()) {
            return Result.Failure("还没有填写学号和密码", "no_account")
        }
        if (Prefs.getBaseUrl(context).isBlank()) {
            return Result.Failure("还没有设置学校教务系统网址，请返回登录页重新登录", "no_school")
        }
        val sess = sessionOf(context, username, password)

        if (manualCaptcha != null) {
            when (val outcome = sess.submitLogin(manualCaptcha.trim())) {
                is JwxtSession.LoginOutcome.Ok -> return fetchAndBuild(context, sess)
                is JwxtSession.LoginOutcome.BadCaptcha ->
                    return Result.NeedCaptcha(
                        sess.lastCaptchaImage ?: ByteArray(0),
                        "验证码不对，再试一次"
                    )
                is JwxtSession.LoginOutcome.BadPassword -> return Result.Failure(outcome.message, "bad_password")
                is JwxtSession.LoginOutcome.Network -> return Result.Failure(outcome.message, "network")
                is JwxtSession.LoginOutcome.Unknown -> return Result.Failure(outcome.message, "login_failed")
            }
        }

        // 1) 先拿上次的会话直接试，省掉验证码
        if (sess.hasSession() && !verifyOnly) {
            when (val fetch = sess.fetchSchedule()) {
                is JwxtSession.Fetch.Ok -> return buildSuccess(context, sess, fetch)
                is JwxtSession.Fetch.SessionLost -> sess.clearCookies()
                is JwxtSession.Fetch.Fail -> Unit
            }
        }

        // 2) 自动登录：取验证码 → 端上识别 → 提交，失败换一张重试
        CaptchaOcr.init(context)
        var lastMessage = ""
        for (attempt in 1..MAX_ATTEMPTS) {
            val image = try {
                sess.openLoginPage()
                sess.fetchCaptcha()
            } catch (throwable: Throwable) {
                return Result.Failure(
                    "连不上教务系统：${throwable.message ?: "请检查手机网络"}",
                    "network"
                )
            }
            sess.lastCaptchaImage = image

            val bitmap = BitmapFactory.decodeByteArray(image, 0, image.size)
            val candidates = if (bitmap != null) CaptchaOcr.recognize(bitmap) else emptyList()
            if (candidates.isEmpty()) {
                return Result.NeedCaptcha(image, "验证码没能自动识别，请照图输入")
            }

            when (val outcome = sess.submitLogin(candidates.first())) {
                is JwxtSession.LoginOutcome.Ok -> return fetchAndBuild(context, sess)
                is JwxtSession.LoginOutcome.BadCaptcha -> lastMessage = outcome.message
                is JwxtSession.LoginOutcome.BadPassword -> return Result.Failure(outcome.message, "bad_password")
                is JwxtSession.LoginOutcome.Network -> return Result.Failure(outcome.message, "network")
                is JwxtSession.LoginOutcome.Unknown -> lastMessage = outcome.message
            }
        }

        // 3) 自动重试都不成，换一张验证码让用户手动输
        return try {
            sess.openLoginPage()
            val image = sess.fetchCaptcha()
            sess.lastCaptchaImage = image
            Result.NeedCaptcha(image, lastMessage.ifBlank { "自动登录没成功，请手动输入验证码" })
        } catch (throwable: Throwable) {
            Result.Failure(lastMessage.ifBlank { "登录失败：${throwable.message}" }, "login_failed")
        }
    }

    private fun fetchAndBuild(context: Context, sess: JwxtSession): Result =
        when (val fetch = sess.fetchSchedule()) {
            is JwxtSession.Fetch.Ok -> buildSuccess(context, sess, fetch)
            is JwxtSession.Fetch.SessionLost -> Result.Failure("登录状态失效了，请再刷新一次", "session_lost")
            is JwxtSession.Fetch.Fail -> Result.Failure(fetch.message, "parse_failed")
        }

    private fun buildSuccess(
        context: Context,
        sess: JwxtSession,
        fetch: JwxtSession.Fetch.Ok
    ): Result {
        val schedule = Schedule(
            termLabel = fetch.termLabel.ifBlank { "当前学期" },
            hash = hashOf(fetch.courses),
            fetchedAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date()),
            studentName = sess.studentName,
            courses = fetch.courses,
            warnings = fetch.warnings
        )

        val previous = Schedule.fromJson(Prefs.getScheduleJson(context))
        val changes = diff(previous?.courses ?: emptyList(), fetch.courses)
        persist(context, schedule)
        runCatching { Prefs.setScheduleUrl(context, sess.lastSourceUrl) }

        // 用户没设过开学时间时，用课表页面上的「当前第 X 周」倒推一个，先停在正确的那一周
        if (Prefs.getTermStart(context).isBlank()) {
            runCatching {
                ScheduleParser.parseWeekHint(fetch.rawHtml)?.let { week ->
                    Prefs.setTermStart(context, TermWeek.startFromWeek(week))
                }
            }
        }

        // 留一份原始页面，解析出问题时可以导出给开发者看
        runCatching {
            File(context.filesDir, "last_schedule.html").writeText(fetch.rawHtml)
        }

        return Result.Success(schedule, changes.isNotEmpty(), changes)
    }

    /** 课表内容指纹，用来判断有没有变化。 */
    private fun hashOf(courses: List<Course>): String {
        val canonical = courses
            .sortedWith(compareBy({ it.day }, { it.start }, { it.name }))
            .joinToString("|") {
                listOf(
                    it.name, it.day.toString(), it.start.toString(), it.end.toString(),
                    it.weeks.joinToString(","), it.teacher, it.location
                ).joinToString("~")
            }
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun timeText(course: Course): String {
        val dayText = "一二三四五六日".getOrNull(course.day - 1)?.let { "周$it" } ?: "未知"
        return "$dayText 第${course.start}-${course.end}节"
    }

    /** 新旧课表比对，输出可以直接展示的中文说明。 */
    private fun diff(oldCourses: List<Course>, newCourses: List<Course>): List<ChangeItem> {
        if (oldCourses.isEmpty()) return emptyList()
        val oldMap = oldCourses.groupBy { it.name }.mapValues { it.value.first() }
        val newMap = newCourses.groupBy { it.name }.mapValues { it.value.first() }
        val items = mutableListOf<ChangeItem>()

        newMap.forEach { (name, course) ->
            val before = oldMap[name]
            if (before == null) {
                items.add(ChangeItem("added", "新增课程：$name（${timeText(course)}）"))
                return@forEach
            }
            val parts = mutableListOf<String>()
            if (before.day != course.day || before.start != course.start || before.end != course.end) {
                parts.add("时间 ${timeText(before)} → ${timeText(course)}")
            }
            if (before.weeks != course.weeks) {
                parts.add(
                    "周次 ${before.weekText.ifBlank { "未知" }} → ${course.weekText.ifBlank { "未知" }}"
                )
            }
            if (before.location != course.location) {
                parts.add("地点 ${before.location.ifBlank { "未填" }} → ${course.location.ifBlank { "未填" }}")
            }
            if (before.teacher != course.teacher) {
                parts.add("教师 ${before.teacher.ifBlank { "未填" }} → ${course.teacher.ifBlank { "未填" }}")
            }
            if (parts.isNotEmpty()) {
                items.add(ChangeItem("changed", "$name：" + parts.joinToString("；")))
            }
        }

        oldMap.forEach { (name, course) ->
            if (!newMap.containsKey(name)) {
                items.add(ChangeItem("removed", "取消课程：$name（原 ${timeText(course)}）"))
            }
        }
        return items
    }

    /** 把同步结果写进本地缓存。 */
    fun persist(context: Context, schedule: Schedule) {
        Prefs.setScheduleJson(context, schedule.toJson())
        Prefs.setLastHash(context, schedule.hash)
        Prefs.setLastSyncAt(context, System.currentTimeMillis())
    }
}
