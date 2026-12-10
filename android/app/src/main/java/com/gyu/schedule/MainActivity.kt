package com.gyu.schedule

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.gyu.schedule.data.Course
import com.gyu.schedule.data.Prefs
import com.gyu.schedule.data.Schedule
import com.gyu.schedule.data.TermWeek
import com.gyu.schedule.net.SyncEngine
import com.gyu.schedule.net.UpdateChecker
import com.gyu.schedule.ocr.CaptchaOcr
import com.gyu.schedule.ui.ScheduleGridView
import com.gyu.schedule.util.AgreementDialog
import com.gyu.schedule.util.CaptchaDialog
import com.gyu.schedule.util.Network
import com.gyu.schedule.util.Notify
import com.gyu.schedule.util.UpdateDialog
import com.gyu.schedule.web.WebSession
import com.gyu.schedule.work.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var toolbar: MaterialToolbar
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var statusText: TextView
    private lateinit var termText: TextView
    private lateinit var grid: ScheduleGridView
    private lateinit var weekGroup: ChipGroup
    private lateinit var banner: LinearLayout
    private lateinit var bannerTitle: TextView
    private lateinit var bannerText: TextView
    private lateinit var emptyText: TextView

    private var schedule: Schedule? = null
    private var currentWeek: Int = 1
    private var syncing = false
    private var manualWeek = 0
    private var suppressWeekCallback = false
    private var termStartShown = ""

    /** 协议弹窗挡在前面时 onStart 仍会跑，用这个标记让后面的逻辑等着。 */
    private var started = false

    /** 这一屏只自动查一次更新。 */
    private var updateChecked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 首次启动：先确认用户使用协议，不同意就直接退出，什么都不读
        val gated = AgreementDialog.showIfNeeded(
            this,
            onAgree = { startUp() },
            onDecline = { finishAffinity() }
        )
        if (gated) return

        startUp()
    }

    private fun startUp() {
        started = true
        if (!Prefs.hasAccount(this) || Prefs.getBaseUrl(this).isBlank()) {
            goLogin()
            return
        }

        setContentView(R.layout.activity_main)
        bindViews()
        requestNotificationPermission()

        // 提前把验证码识别模型加载好，进程序时不用等
        lifecycleScope.launch(Dispatchers.IO) { CaptchaOcr.init(this@MainActivity) }

        schedule = Schedule.fromJson(Prefs.getScheduleJson(this))
        currentWeek = resolveCurrentWeek()
        termStartShown = Prefs.getTermStart(this)

        if (schedule == null) {
            statusText.text = "正在首次读取课表…"
        } else {
            render()
        }
    }

    override fun onStart() {
        super.onStart()
        if (!started) return
        if (!Prefs.hasAccount(this) || Prefs.getBaseUrl(this).isBlank()) {
            goLogin()
            return
        }
        val age = System.currentTimeMillis() - Prefs.getLastSyncAt(this)
        // 每次进入程序都先跟教务系统核对一次（5 分钟内不重复请求）
        if (age > 5 * 60 * 1000L) {
            syncNow(manual = false)
        }
        autoCheckUpdate()
    }

    /** 自动检查 GitHub 上的新版本：6 小时内只查一次，静默失败，不打扰看课表。 */
    private fun autoCheckUpdate() {
        if (updateChecked) return
        updateChecked = true
        val now = System.currentTimeMillis()
        if (now - Prefs.getUpdateCheckAt(this) < 6 * 60 * 60 * 1000L) return
        Prefs.setUpdateCheckAt(this, now)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { UpdateChecker.check() }
            if (isFinishing || isDestroyed) return@launch
            when (result) {
                is UpdateChecker.Result.Found -> {
                    if (!result.newer) {
                        // 已经是最新：之前记下的待装包可以忘了
                        Prefs.setPendingUpdateUrl(this@MainActivity, "")
                        return@launch
                    }
                    if (Prefs.getSkippedUpdateTag(this@MainActivity) == result.release.tag) return@launch
                    UpdateDialog.prompt(this@MainActivity, result.release, manual = false)
                }
                is UpdateChecker.Result.Failed -> Unit
            }
        }
    }

    /** 从设置页回来时，开学时间可能变了，重新定位当前周并重画。 */
    override fun onResume() {
        super.onResume()
        val data = schedule ?: return
        val week = resolveCurrentWeek()
        if (week != currentWeek || Prefs.getTermStart(this) != termStartShown) {
            currentWeek = week
            termStartShown = Prefs.getTermStart(this)
            buildWeekChips(data)
            applyWeek(week, data)
        }
    }

    private fun bindViews() {
        toolbar = findViewById(R.id.toolbar)
        swipe = findViewById(R.id.swipe)
        statusText = findViewById(R.id.statusText)
        termText = findViewById(R.id.termText)
        grid = findViewById(R.id.grid)
        weekGroup = findViewById(R.id.weekGroup)
        banner = findViewById(R.id.banner)
        bannerTitle = findViewById(R.id.bannerTitle)
        bannerText = findViewById(R.id.bannerText)
        emptyText = findViewById(R.id.emptyText)

        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_refresh -> {
                    syncNow(manual = true)
                    true
                }
                R.id.action_settings -> {
                    startActivity(Intent(this, SettingsActivity::class.java))
                    true
                }
                R.id.action_logout -> {
                    confirmLogout()
                    true
                }
                else -> false
            }
        }

        swipe.setOnRefreshListener { syncNow(manual = true) }

        grid.onCourseClick = { course -> showCourseDetail(course) }
    }

    // ---------------------------------------------------------------- 渲染
    private fun render() {
        val data = schedule ?: return
        val label = listOf(data.termLabel, data.studentName)
            .filter { it.isNotBlank() }
            .joinToString("  ·  ")
        termText.text = if (label.isBlank()) "" else label

        buildWeekChips(data)
        grid.schedule = data
        applyWeek(currentWeek, data)
    }

    /** 切换周次时统一刷新网格、日期条和空状态。 */
    private fun applyWeek(week: Int, data: Schedule) {
        grid.week = week
        grid.today = ScheduleGridView.todayWeekday()
        grid.isCurrentWeek = week == resolveCurrentWeek()
        grid.weekDates = weekDatesOf(week)
        val count = data.coursesOf(week).size
        emptyText.visibility = if (count == 0) View.VISIBLE else View.GONE
    }

    /** 这一周周一到周日的日期（如 12/7），用来画表头第二行。 */
    private fun weekDatesOf(week: Int): List<String> =
        TermWeek.datesOfWeek(Prefs.getTermStart(this), week)

    private fun buildWeekChips(data: Schedule) {
        suppressWeekCallback = true
        weekGroup.removeAllViews()
        val maxWeek = data.maxWeek.coerceIn(1, 30)
        if (currentWeek > maxWeek) currentWeek = maxWeek
        val density = resources.displayMetrics.density
        var currentChip: Chip? = null

        for (week in 1..maxWeek) {
            val chip = Chip(this).apply {
                text = "${week}周"
                isCheckable = true
                isChecked = week == currentWeek
                isClickable = true
                isCheckedIconVisible = false
                textSize = 12.5f
                setEnsureMinTouchTargetSize(false)
                chipMinHeight = 32f * density
                chipCornerRadius = 16f * density
                chipStartPadding = 10f * density
                chipEndPadding = 10f * density
                chipStrokeWidth = 1f * density
                chipStrokeColor = ContextCompat.getColorStateList(context, R.color.chip_stroke)
                chipBackgroundColor = ContextCompat.getColorStateList(context, R.color.chip_bg)
                setTextColor(ContextCompat.getColorStateList(context, R.color.chip_text))
                setOnClickListener {
                    currentWeek = week
                    manualWeek = week
                    Prefs.setCurrentWeek(this@MainActivity, week)
                    applyWeek(week, data)
                }
            }
            if (week == currentWeek) currentChip = chip
            weekGroup.addView(chip)
        }
        suppressWeekCallback = false

        // 打开时把当前周滚到可见位置
        currentChip?.let { chip ->
            weekGroup.post {
                runCatching {
                    chip.requestRectangleOnScreen(
                        Rect(chip.left - 48, chip.top, chip.right + 48, chip.bottom), false
                    )
                }
            }
        }
    }

    private fun showCourseDetail(course: Course) {
        val lines = listOf(
            course.timeText(),
            if (course.weekText.isNotBlank()) course.weekText else "周次未知",
            if (course.teacher.isNotBlank()) "教师：${course.teacher}" else "",
            if (course.location.isNotBlank()) "地点：${course.location}" else ""
        ).filter { it.isNotBlank() }.joinToString("\n")

        AlertDialog.Builder(this)
            .setTitle(course.name)
            .setMessage(lines)
            .setPositiveButton("知道了", null)
            .show()
    }

    // ---------------------------------------------------------------- 同步
    private fun syncNow(manual: Boolean, captchaCode: String? = null) {
        if (syncing) return
        if (!Network.isOnline(this)) {
            statusText.text = "手机没有联网：请打开 Wi-Fi 或移动数据，有网就会自动登录教务系统"
            swipe.isRefreshing = false
            return
        }
        syncing = true
        if (manual) swipe.isRefreshing = true
        statusText.text = if (captchaCode == null) "正在登录教务系统并检查课表…" else "正在用验证码重新登录…"

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                SyncEngine.sync(
                    this@MainActivity,
                    Prefs.getUsername(this@MainActivity),
                    Prefs.getPassword(this@MainActivity),
                    captchaCode
                )
            }
            syncing = false
            swipe.isRefreshing = false

            when (result) {
                is SyncEngine.Result.Success -> handleSuccess(result, manual)
                is SyncEngine.Result.NeedCaptcha -> {
                    statusText.text = "验证码自动识别失败，请手动输入"
                    askCaptcha(result)
                }
                is SyncEngine.Result.Failure -> {
                    val suffix = when (result.code) {
                        "network" -> "（检查一下手机网络）"
                        "bad_password" -> "（密码可能在教务系统改过）"
                        "parse_failed" -> "（已登录成功，但没读到课程，可在设置里导出页面排查）"
                        else -> ""
                    }
                    statusText.text = "同步失败：${result.message}$suffix"
                }
            }
        }
    }

    private fun handleSuccess(result: SyncEngine.Result.Success, manual: Boolean) {
        val previousHash = Prefs.getLastHash(this)
        val firstTime = previousHash.isEmpty()
        val newSchedule = result.schedule

        schedule = newSchedule
        if (newSchedule.hash.isNotBlank()) {
            SyncEngine.persist(this, newSchedule)
        }
        currentWeek = resolveCurrentWeek()
        render()

        val time = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date())
        val warnings = newSchedule.warnings.filter { it.isNotBlank() }
        statusText.text = buildString {
            append("课表已与教务系统同步 · ")
            append(time)
            if (warnings.isNotEmpty()) {
                append("\n注意：")
                append(warnings.joinToString("；"))
            }
        }

        if (result.changed && !firstTime) {
            val detail = if (result.changes.isEmpty()) {
                "课表内容和上次不一样，请确认。"
            } else {
                result.changes.joinToString("\n") { it.text }
            }
            banner.visibility = View.VISIBLE
            bannerTitle.text = "课表有更新"
            bannerText.text = detail
            Notify.showChange(this, result.changes, newSchedule.termLabel)
        } else {
            banner.visibility = View.GONE
        }

        if (manual && !result.changed) {
            statusText.text = "课表没有变化 · $time"
        }

        // 还不知道开学时间：问一次，之后用户可以随时在设置里改
        if (Prefs.getTermStart(this).isBlank() && !Prefs.isTermPromptShown(this)) {
            Prefs.setTermPromptShown(this, true)
            askTermStart()
        }
    }

    private fun askTermStart() {
        AlertDialog.Builder(this)
            .setTitle("现在第几周？")
            .setMessage(
                "选一下开学日期（第一周的那一周就行），打开 App 会自动停到当前那一周，表头也会显示日期。\n\n" +
                    "以后想改：右上角菜单 → 设置 → 开学时间。"
            )
            .setNegativeButton("以后再说", null)
            .setPositiveButton("去设置") { _, _ ->
                startActivity(Intent(this, SettingsActivity::class.java))
            }
            .show()
    }

    private fun askCaptcha(result: SyncEngine.Result.NeedCaptcha) {
        CaptchaDialog.show(this, result.hint, result.image) { code ->
            syncNow(manual = true, captchaCode = code)
        }
    }

    // ---------------------------------------------------------------- 其它
    private fun confirmLogout() {
        AlertDialog.Builder(this)
            .setTitle("退出登录")
            .setMessage("会清空本机保存的学号、密码、登录会话和课表缓存，也会清掉内置浏览器的登录痕迹，下次需要重新登录。")
            .setNegativeButton("取消", null)
            .setPositiveButton("退出") { _, _ ->
                SyncEngine.forget()
                Prefs.clearLogin(this)
                WebSession.clear(this)
                SyncWorker.cancel(this)
                goLogin()
            }
            .show()
    }

    private fun goLogin() {
        startActivity(Intent(this, LoginActivity::class.java))
        finish()
    }

    private fun resolveCurrentWeek(): Int {
        if (manualWeek > 0) return manualWeek
        val computed = TermWeek.weekOf(Prefs.getTermStart(this))
        if (computed > 0) return computed
        val saved = Prefs.getCurrentWeek(this)
        return if (saved > 0) saved else 1
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    1001
                )
            }
        }
    }
}
