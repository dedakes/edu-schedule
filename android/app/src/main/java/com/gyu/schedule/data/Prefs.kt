package com.gyu.schedule.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * 本地存储：账号、密码用 EncryptedSharedPreferences 加密保存；
 * 如果部分机型不支持（个别定制系统），自动降级为普通存储，保证功能可用。
 */
object Prefs {

    private const val FILE_SECURE = "schedule_secure"
    private const val FILE_PLAIN = "schedule_plain"

    private const val KEY_COOKIES = "session_cookies"
    private const val KEY_USERNAME = "username"
    private const val KEY_PASSWORD = "password"
    private const val KEY_HASH = "last_hash"
    private const val KEY_SCHEDULE = "last_schedule"
    private const val KEY_SYNC_AT = "last_sync_at"
    private const val KEY_AUTO_CHECK = "auto_check"
    private const val KEY_INTERVAL = "interval_hours"
    private const val KEY_TERM_START = "term_start"
    private const val KEY_WEEK = "current_week"
    private const val KEY_SCHEDULE_URL = "schedule_url"
    private const val KEY_TERM_PROMPT = "term_prompt_shown"
    private const val KEY_AGREEMENT = "agreement_version"
    private const val KEY_BASE_URL = "school_base_url"
    private const val KEY_UPDATE_AT = "update_check_at"
    private const val KEY_UPDATE_SKIP = "update_skip_tag"
    private const val KEY_UPDATE_PENDING = "update_pending_url"

    /** 协议同意的标记单独放普通存储：加密存储初始化失败降级时也要保留，避免反复弹窗。 */
    private const val FILE_STATE = "app_state"

    private var cached: SharedPreferences? = null

    private fun sp(context: Context): SharedPreferences {
        cached?.let { return it }
        val prefs = try {
            val key = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                FILE_SECURE,
                key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (throwable: Throwable) {
            context.getSharedPreferences(FILE_PLAIN, Context.MODE_PRIVATE)
        }
        cached = prefs
        return prefs
    }

    /** 教务系统会话 Cookie（保存下来下次可以直接拉课表，少走一次验证码）。 */
    fun getCookies(context: Context): String = sp(context).getString(KEY_COOKIES, "") ?: ""
    fun setCookies(context: Context, value: String) =
        sp(context).edit().putString(KEY_COOKIES, value).apply()

    fun getUsername(context: Context): String = sp(context).getString(KEY_USERNAME, "") ?: ""
    fun setUsername(context: Context, value: String) =
        sp(context).edit().putString(KEY_USERNAME, value.trim()).apply()

    fun getPassword(context: Context): String = sp(context).getString(KEY_PASSWORD, "") ?: ""
    fun setPassword(context: Context, value: String) =
        sp(context).edit().putString(KEY_PASSWORD, value).apply()

    fun saveAccount(context: Context, username: String, password: String) {
        sp(context).edit()
            .putString(KEY_USERNAME, username.trim())
            .putString(KEY_PASSWORD, password)
            .apply()
    }

    fun hasAccount(context: Context): Boolean =
        getUsername(context).isNotEmpty() && getPassword(context).isNotEmpty()

    fun clearAccount(context: Context) {
        sp(context).edit()
            .remove(KEY_USERNAME)
            .remove(KEY_PASSWORD)
            .remove(KEY_HASH)
            .remove(KEY_SCHEDULE)
            .remove(KEY_SYNC_AT)
            .remove(KEY_COOKIES)
            .apply()
    }

    fun getLastHash(context: Context): String = sp(context).getString(KEY_HASH, "") ?: ""
    fun setLastHash(context: Context, value: String) =
        sp(context).edit().putString(KEY_HASH, value).apply()

    /**
     * 退出登录：账号、密码、会话 Cookie、课表缓存、来源地址、当前周全部清掉，
     * 下次进软件必须重新登录。开学时间、后台检查间隔等偏好保留。
     */
    fun clearLogin(context: Context) {
        sp(context).edit()
            .remove(KEY_USERNAME)
            .remove(KEY_PASSWORD)
            .remove(KEY_COOKIES)
            .remove(KEY_HASH)
            .remove(KEY_SCHEDULE)
            .remove(KEY_SYNC_AT)
            .remove(KEY_SCHEDULE_URL)
            .remove(KEY_WEEK)
            .apply()
    }

    /** 学校教务系统根地址（用户输入或搜索确认，如 https://jwxt.xxx.edu.cn），不再写死学校。 */
    fun getBaseUrl(context: Context): String {
        val saved = sp(context).getString(KEY_BASE_URL, "") ?: ""
        if (saved.isNotBlank()) return saved
        // 老版本升级上来时没有单独存地址，从已缓存的课表地址反推一个
        val scheduleUrl = getScheduleUrl(context)
        if (scheduleUrl.isBlank()) return ""
        return runCatching {
            val uri = java.net.URI(scheduleUrl)
            val host = uri.host ?: return ""
            val port = if (uri.port > 0) ":${uri.port}" else ""
            "${uri.scheme}://$host$port"
        }.getOrDefault("")
    }
    fun setBaseUrl(context: Context, value: String) {
        sp(context).edit().putString(KEY_BASE_URL, value.trim().trimEnd('/')).apply()
    }

    fun getScheduleJson(context: Context): String = sp(context).getString(KEY_SCHEDULE, "") ?: ""
    fun setScheduleJson(context: Context, value: String) =
        sp(context).edit().putString(KEY_SCHEDULE, value).apply()

    fun getLastSyncAt(context: Context): Long = sp(context).getLong(KEY_SYNC_AT, 0L)
    fun setLastSyncAt(context: Context, value: Long) =
        sp(context).edit().putLong(KEY_SYNC_AT, value).apply()

    fun isAutoCheck(context: Context): Boolean = sp(context).getBoolean(KEY_AUTO_CHECK, true)
    fun setAutoCheck(context: Context, value: Boolean) =
        sp(context).edit().putBoolean(KEY_AUTO_CHECK, value).apply()

    fun getIntervalHours(context: Context): Int = sp(context).getInt(KEY_INTERVAL, 6)
    fun setIntervalHours(context: Context, value: Int) =
        sp(context).edit().putInt(KEY_INTERVAL, value.coerceIn(1, 24)).apply()

    /** 开学第一周周一的日期（yyyy-MM-dd），用于算"现在第几周"。 */
    fun getTermStart(context: Context): String = sp(context).getString(KEY_TERM_START, "") ?: ""
    fun setTermStart(context: Context, value: String) =
        sp(context).edit().putString(KEY_TERM_START, value.trim()).apply()

    fun getCurrentWeek(context: Context): Int = sp(context).getInt(KEY_WEEK, 0)
    fun setCurrentWeek(context: Context, value: Int) =
        sp(context).edit().putInt(KEY_WEEK, value).apply()

    /** 上次真正取到课表的地址（培养管理 → 我的课表 → 学期理论课表 的那个链接）。 */
    fun getScheduleUrl(context: Context): String = sp(context).getString(KEY_SCHEDULE_URL, "") ?: ""
    fun setScheduleUrl(context: Context, value: String) =
        sp(context).edit().putString(KEY_SCHEDULE_URL, value).apply()

    /** 有没有问过「现在第几周」（只问一次）。 */
    fun isTermPromptShown(context: Context): Boolean =
        sp(context).getBoolean(KEY_TERM_PROMPT, false)
    fun setTermPromptShown(context: Context, value: Boolean) =
        sp(context).edit().putBoolean(KEY_TERM_PROMPT, value).apply()

    /** 上次检查更新的时间（毫秒），用来限制自动检查的频率。 */
    fun getUpdateCheckAt(context: Context): Long = sp(context).getLong(KEY_UPDATE_AT, 0L)
    fun setUpdateCheckAt(context: Context, value: Long) =
        sp(context).edit().putLong(KEY_UPDATE_AT, value).apply()

    /** 用户点了「以后再说」的那个版本 tag，同一个版本不再反复弹。 */
    fun getSkippedUpdateTag(context: Context): String =
        sp(context).getString(KEY_UPDATE_SKIP, "") ?: ""
    fun setSkippedUpdateTag(context: Context, value: String) =
        sp(context).edit().putString(KEY_UPDATE_SKIP, value.trim()).apply()

    /** 已经下好但还没装上的安装包地址，重进软件可以接着装，不用重下 40MB。 */
    fun getPendingUpdateUrl(context: Context): String =
        sp(context).getString(KEY_UPDATE_PENDING, "") ?: ""
    fun setPendingUpdateUrl(context: Context, value: String) =
        sp(context).edit().putString(KEY_UPDATE_PENDING, value.trim()).apply()

    /** 已同意的用户协议版本号（0 表示还没同意过）。 */
    fun getAgreementVersion(context: Context): Int =
        state(context).getInt(KEY_AGREEMENT, 0)
    fun setAgreementVersion(context: Context, value: Int) {
        state(context).edit().putInt(KEY_AGREEMENT, value).apply()
    }

    private fun state(context: Context): SharedPreferences =
        context.getSharedPreferences(FILE_STATE, Context.MODE_PRIVATE)
}
