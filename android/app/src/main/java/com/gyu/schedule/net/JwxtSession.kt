package com.gyu.schedule.net

import android.content.Context
import android.util.Base64
import com.gyu.schedule.data.Course
import com.gyu.schedule.data.Prefs
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.util.concurrent.TimeUnit

/**
 * 连接学校强智教务系统（jsxsd）的客户端。
 *
 * 学校地址不再写死：由用户在登录页输入或搜索确认后存进本地设置（[Prefs.getBaseUrl]），
 * 这里所有请求都以该地址为根拼接 /jsxsd/ 下的路径，换学校只需改地址。
 *
 * 登录协议（按 jsxsd 页面 JS 还原）：
 * 1. GET  /jsxsd/                  拿 Cookie（bzb_jsxsd、SERVERID）
 * 2. GET  /jsxsd/verifycode.servlet 拿验证码图片（答案记在服务端会话里）
 * 3. POST /jsxsd/xk/LoginToXk      表单 loginMethod=LoginToXk、userAccount、
 *                                  userPassword（空）、RANDOMCODE、
 *                                  encoded = base64(学号) + "%%%" + base64(密码)
 * 成功后 302 到 /jsxsd/framework/xsMain.jsp。
 *
 * Cookie 会保存在本地，下次打开先拿旧会话直接拉课表，尽量少触发登录和验证码。
 */
class JwxtSession(context: Context, var username: String, var password: String) {

    private val appContext = context.applicationContext

    /** 学校教务系统根地址来自本地设置（用户输入或搜索确认），代码里不再写死任何学校网址。 */
    private val base: String = Prefs.getBaseUrl(appContext)
    private val baseHost: String = runCatching { base.toHttpUrl().host }.getOrDefault("")
    private val loginPage: String = "$base/jsxsd/"
    private val loginSubmit: String = "$base/jsxsd/xk/LoginToXk"
    private val captchaPath: String = "$base/jsxsd/verifycode.servlet"

    val isConfigured: Boolean = base.isNotBlank()

    private val cookieJar = PersistentCookieJar(appContext, baseHost)

    private val client = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .followRedirects(true)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    var studentName: String = ""
        private set

    /** 最近一次取到的验证码图片，手动输入验证码时用来展示。 */
    @Volatile
    var lastCaptchaImage: ByteArray? = null

    // ------------------------------------------------------------ 基础请求

    fun hasSession(): Boolean = cookieJar.isEmpty().not()

    fun clearCookies() = cookieJar.clear()

    /** 打开登录页，顺便让服务端种下会话 Cookie。 */
    fun openLoginPage(): String {
        val request = Request.Builder()
            .url(loginPage)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            return response.body?.string().orEmpty()
        }
    }

    /** 取验证码图片（JPEG 字节）。 */
    fun fetchCaptcha(): ByteArray {
        val url = "$captchaPath?t=${System.currentTimeMillis()}"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
            .header("Referer", loginPage)
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body ?: throw IllegalStateException("验证码为空")
            val bytes = body.bytes()
            lastCaptchaImage = bytes
            return bytes
        }
    }

    // ---------------------------------------------------------------- 登录

    sealed class LoginOutcome {
        object Ok : LoginOutcome()
        data class BadCaptcha(val message: String) : LoginOutcome()
        data class BadPassword(val message: String) : LoginOutcome()
        data class Network(val message: String) : LoginOutcome()
        data class Unknown(val message: String) : LoginOutcome()
    }

    /** 提交登录（用已经取到的验证码）。 */
    fun submitLogin(captchaCode: String): LoginOutcome {
        val form = FormBody.Builder()
            .add("loginMethod", "LoginToXk")
            .add("userAccount", username)
            .add("userPassword", "")
            .add("RANDOMCODE", captchaCode)
            .add("encoded", encodeInp(username) + "%%%" + encodeInp(password))
            .build()

        val request = Request.Builder()
            .url(loginSubmit)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .header("Referer", loginPage)
            .header("Origin", base)
            .header("Cache-Control", "max-age=0")
            .header("Upgrade-Insecure-Requests", "1")
            .post(form)
            .build()

        val html: String
        val finalUrl: String
        try {
            client.newCall(request).execute().use { response ->
                html = response.body?.string().orEmpty()
                finalUrl = response.request.url.toString()
            }
        } catch (throwable: Throwable) {
            return LoginOutcome.Network("连接教务系统失败：${throwable.message ?: "网络不可用"}")
        }

        val loggedIn = finalUrl.contains("xsMain") ||
            html.contains("xsMain") ||
            html.contains("退出系统") ||
            html.contains("注销")
        if (loggedIn) {
            studentName = ScheduleParser.parseStudentName(html)
            cookieJar.persist()
            return LoginOutcome.Ok
        }

        val message = extractLoginMessage(html)
        return when {
            message.contains("验证码") || message.contains("校验码") ->
                LoginOutcome.BadCaptcha(message.ifBlank { "验证码错误" })
            message.contains("密码") || message.contains("用户名") ||
                message.contains("账号") || message.contains("学号") || message.contains("用户不存在") ->
                LoginOutcome.BadPassword(message.ifBlank { "账号或密码错误" })
            message.contains("超过") || message.contains("锁定") ->
                LoginOutcome.BadPassword(message)
            else -> LoginOutcome.Unknown(message.ifBlank { "登录失败，教务系统没有返回原因" })
        }
    }

    // ---------------------------------------------------------------- 课表

    sealed class Fetch {
        data class Ok(
            val rawHtml: String,
            val courses: List<Course>,
            val warnings: List<String>,
            val termLabel: String
        ) : Fetch()

        object SessionLost : Fetch()
        data class Fail(val message: String) : Fetch()
    }

    /**
     * 拉课表。
     *
     * 顺序：
     * 1. 先按「培养管理 → 我的课表 → 学期理论课表」这个菜单去找真实地址（教务系统菜单是动态的，
     *    不同学院版本路径不一样，硬编码路径经常抓到别的页面）；
     * 2. 找不到菜单就退回几个常见的课表接口；
     * 3. 拿到页面后如果是个框架页，再进一层 iframe 取真正的内容。
     *
     * 会话失效返回 SessionLost，由上层决定是否重新登录。
     */
    fun fetchSchedule(): Fetch {
        val tried = mutableListOf<String>()
        lastTriedHtml = ""

        // 1) 上次取到课表的地址，正常情况一次就够
        val cached = Prefs.getScheduleUrl(appContext)
        if (!cached.isNullOrBlank()) {
            when (val result = tryUrl(cached, emptyMap(), tried)) {
                is Fetch.Ok -> {
                    lastSourceUrl = cached
                    return result
                }
                is Fetch.SessionLost -> return result
                else -> Unit
            }
        }

        // 2) 走菜单：培养管理 → 我的课表 → 学期理论课表，再退回常见接口
        val targets = LinkedHashSet<Pair<String, Map<String, String>>>()
        discoverMenuTargets().forEach { targets.add(it to emptyMap()) }
        targets.addAll(SCHEDULE_PATHS)

        var lastError = ""
        for ((pathOrUrl, defaults) in targets) {
            val fullUrl = if (pathOrUrl.startsWith("http")) pathOrUrl else base + pathOrUrl
            when (val result = tryUrl(fullUrl, defaults, tried)) {
                is Fetch.Ok -> {
                    lastSourceUrl = fullUrl
                    return result
                }
                is Fetch.SessionLost -> return result
                is Fetch.Fail -> lastError = result.message
            }
        }

        if (lastTriedHtml.isNotBlank()) lastSourceHtml = lastTriedHtml
        return Fetch.Fail(
            (lastError.ifBlank { "没有可用的课表地址" }) +
                "\n试过的地址：\n" + tried.distinct().take(5).joinToString("\n")
        )
    }

    /** 按 GET / POST 各试一次同一个地址，能解析出课表就算成功。 */
    private fun tryUrl(
        fullUrl: String,
        defaults: Map<String, String>,
        tried: MutableList<String>
    ): Fetch {
        var error = ""
        for (method in arrayOf("GET", "POST")) {
            tried.add("${method.lowercase()} $fullUrl")

            val builder = Request.Builder()
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .header("Referer", "$base/jsxsd/framework/xsMain.jsp")
                .header("Upgrade-Insecure-Requests", "1")

            val request: Request
            if (method == "GET") {
                val urlBuilder = fullUrl.toHttpUrl().newBuilder()
                defaults.forEach { (key, value) -> urlBuilder.addQueryParameter(key, value) }
                request = builder.url(urlBuilder.build()).get().build()
            } else {
                val form = FormBody.Builder().apply {
                    defaults.forEach { (key, value) -> add(key, value) }
                }.build()
                request = builder.url(fullUrl).post(form).build()
            }

            val html: String
            try {
                client.newCall(request).execute().use { response ->
                    html = response.body?.string().orEmpty()
                }
            } catch (throwable: Throwable) {
                error = "请求课表失败：${throwable.message ?: "网络不可用"}"
                continue
            }

            if (looksLikeLoginPage(html)) return Fetch.SessionLost

            tryParse(html)?.let { return it }
            tryParse(innerFrame(html))?.let { return it }

            if (html.isNotBlank()) lastTriedHtml = html
            error = ScheduleParser.parseSchedule(html).warnings.firstOrNull()
                ?: "这个地址里没找到课表表格"
        }
        return Fetch.Fail(error.ifBlank { "没有可用的课表地址" })
    }

    @Volatile
    private var lastTriedHtml: String = ""

    /** 把页面解析成课表；不是课表页（没课也没表头）就返回 null，继续试下一个地址。 */
    private fun tryParse(html: String?): Fetch.Ok? {
        if (html.isNullOrBlank()) return null
        val parsed = ScheduleParser.parseSchedule(html)
        if (parsed.courses.isEmpty()) {
            // 页面里压根没有课表表格时不要当成「这学期没课」
            if (!html.contains("星期")) return null
        }
        val term = ScheduleParser.parseTerms(html)
        if (studentName.isBlank()) studentName = ScheduleParser.parseStudentName(html)
        return Fetch.Ok(
            rawHtml = html,
            courses = parsed.courses,
            warnings = parsed.warnings,
            termLabel = term.label
        )
    }

    /** 教务系统很多功能页是「外壳 + iframe」，把 iframe 的 src 取出来再请求一次。 */
    private fun innerFrame(html: String?): String? {
        if (html.isNullOrBlank()) return null
        val src = runCatching {
            Jsoup.parse(html, base).selectFirst("iframe[src]")?.attr("src")
        }.getOrNull().orEmpty()
        if (src.isBlank()) return null
        val url = when {
            src.startsWith("http") -> src
            src.startsWith("/") -> base + src
            else -> "$base/jsxsd/$src"
        }
        return try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "$base/jsxsd/framework/xsMain.jsp")
                .get()
                .build()
            client.newCall(request).execute().use { it.body?.string() }
        } catch (throwable: Throwable) {
            null
        }
    }

    /** 在主页/菜单页里找「学期理论课表」的链接，找不到再退回「我的课表」。 */
    private fun discoverMenuTargets(): List<String> {
        val found = mutableListOf<String>()
        val entryPages = listOf(
            "/jsxsd/framework/xsMain.jsp",
            "/jsxsd/framework/xsMainV2.jsp",
            "/jsxsd/framework/xsMain_v2.jsp",
            "/jsxsd/main.jsp"
        )
        for (page in entryPages) {
            val html = try {
                val request = Request.Builder()
                    .url(base + page)
                    .header("User-Agent", USER_AGENT)
                    .header("Referer", loginPage)
                    .get()
                    .build()
                client.newCall(request).execute().use { it.body?.string() }
            } catch (throwable: Throwable) {
                null
            } ?: continue

            val doc = runCatching { Jsoup.parse(html, base) }.getOrNull() ?: continue
            val anchors = doc.select("a")
            for (keyword in listOf("学期理论课表", "我的课表", "学生课表查询")) {
                val href = anchors.firstOrNull { it.text().contains(keyword) }
                    ?.attr("abs:href").orEmpty()
                if (href.startsWith("http") && href.contains("/jsxsd/")) {
                    found.add(href)
                    break
                }
            }
            if (found.isNotEmpty()) return found
        }
        return found
    }

    /** 上次真正取到课表的地址 / 原始页面，方便在设置页排查。 */
    @Volatile
    var lastSourceUrl: String = ""

    @Volatile
    var lastSourceHtml: String = ""

    // ------------------------------------------------------------ 私有方法

    private fun looksLikeLoginPage(html: String): Boolean =
        html.contains("id=\"RANDOMCODE\"") && html.contains("用户登录")

    private fun extractLoginMessage(html: String): String {
        if (html.isBlank()) return ""
        runCatching {
            val doc = Jsoup.parse(html)
            val node = doc.getElementById("showMsg") ?: doc.selectFirst(".alert, .error, #error")
            val text = node?.text()?.trim().orEmpty()
            if (text.isNotEmpty()) return text
        }
        val alert = Regex("alert\\(\\s*['\"]([^'\"]+)['\"]\\s*\\)").find(html)
        if (alert != null) return alert.groupValues[1].replace("&nbsp;", " ").trim()
        return ""
    }

    private fun encodeInp(text: String): String =
        Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"

        val SCHEDULE_PATHS: List<Pair<String, Map<String, String>>> = listOf(
            // 培养管理 → 我的课表 → 学期理论课表（新版前端）
            "/jsxsd/pygl/xskbcx/xskbcx_cxXsKb.html" to mapOf("gnmkdm" to "N2151"),
            "/jsxsd/pygl/xskbcx/xskbcx_cxXsKb.html" to emptyMap(),
            "/jsxsd/kbcx/xskbcx_cxXsKb.html" to mapOf("gnmkdm" to "N2151"),
            // 老版课表查询
            "/jsxsd/xskb/xskb_list.do" to mapOf("gnmkdm" to "N2151", "zc" to "0", "sfFd" to "1"),
            "/jsxsd/xskb/xskb_list.do" to mapOf("gnmkdm" to "N2151"),
            "/jsxsd/xskb/xskb_list.do" to emptyMap()
        )
    }
}

/**
 * 把 Cookie 存到本地的 CookieJar。教务系统的会话 Cookie 就是登录态，
 * 存下来下次打开可以省掉一次验证码。
 */
private class PersistentCookieJar(
    private val context: Context,
    private val baseHost: String
) : CookieJar {

    private val store = linkedMapOf<String, String>()

    init {
        Prefs.getCookies(context).split("\n").forEach { line ->
            val index = line.indexOf('=')
            if (index > 0) {
                store[line.substring(0, index)] = line.substring(index + 1)
            }
        }
    }

    fun isEmpty(): Boolean = store.isEmpty()

    fun clear() {
        store.clear()
        Prefs.setCookies(context, "")
    }

    fun persist() {
        Prefs.setCookies(context, store.entries.joinToString("\n") { "${it.key}=${it.value}" })
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        var changed = false
        cookies.forEach {
            store[it.name] = it.value
            changed = true
        }
        if (changed) persist()
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> = store.mapNotNull { (name, value) ->
        runCatching {
            Cookie.Builder()
                .domain(baseHost.ifBlank { url.host })
                .path("/")
                .name(name)
                .value(value)
                .build()
        }.getOrNull()
    }
}
