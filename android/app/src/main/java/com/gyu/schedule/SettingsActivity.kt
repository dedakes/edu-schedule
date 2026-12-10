package com.gyu.schedule

import android.app.DatePickerDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.gyu.schedule.data.Prefs
import com.gyu.schedule.data.TermWeek
import com.gyu.schedule.net.SyncEngine
import com.gyu.schedule.net.UpdateChecker
import com.gyu.schedule.util.Network
import com.gyu.schedule.util.UpdateDialog
import com.gyu.schedule.web.WebSession
import com.gyu.schedule.work.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var accountText: TextView
    private lateinit var networkText: TextView
    private lateinit var lastSyncText: TextView
    private lateinit var termStartInput: TextInputEditText
    private lateinit var termHint: TextView
    private lateinit var intervalInput: TextInputEditText
    private lateinit var autoSwitch: SwitchCompat
    private lateinit var versionText: TextView
    private lateinit var updateStateText: TextView
    private lateinit var updateButton: MaterialButton
    private var checking = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        accountText = findViewById(R.id.accountText)
        networkText = findViewById(R.id.networkText)
        lastSyncText = findViewById(R.id.lastSyncText)
        termStartInput = findViewById(R.id.termStartInput)
        termHint = findViewById(R.id.termHint)
        intervalInput = findViewById(R.id.intervalInput)
        autoSwitch = findViewById(R.id.autoSwitch)
        versionText = findViewById(R.id.versionText)
        updateStateText = findViewById(R.id.updateStateText)
        updateButton = findViewById(R.id.updateButton)

        val username = Prefs.getUsername(this)
        val base = Prefs.getBaseUrl(this)
        accountText.text = when {
            username.isBlank() -> "未登录"
            base.isBlank() -> "学号：$username"
            else -> "学号：$username\n学校：${base.removePrefix("https://").removePrefix("http://")}"
        }
        termStartInput.setText(Prefs.getTermStart(this))
        termStartInput.setOnClickListener { pickTermStart() }
        findViewById<View>(R.id.termStartLayout).setOnClickListener { pickTermStart() }
        refreshTermHint()
        intervalInput.setText(Prefs.getIntervalHours(this).toString())
        autoSwitch.isChecked = Prefs.isAutoCheck(this)
        versionText.text = "课表 ${UpdateChecker.currentLabel}（versionCode ${BuildConfig.VERSION_CODE}）\n" +
            "更新源：github.com/${UpdateChecker.OWNER}/${UpdateChecker.REPO}（只读检查版本，不上传任何信息）\n" +
            "用内置浏览器登录学校教务系统：登录、验证码识别、课表解析都在手机里完成，不需要电脑和服务器。"

        refreshUpdateState()

        refreshStatus()

        findViewById<MaterialButton>(R.id.saveButton).setOnClickListener { save() }
        findViewById<MaterialButton>(R.id.termQuickButton).setOnClickListener {
            termStartInput.setText(TermWeek.today())
            refreshTermHint()
        }
        findViewById<MaterialButton>(R.id.dumpButton).setOnClickListener { shareRawPage() }
        findViewById<MaterialButton>(R.id.clearButton).setOnClickListener { confirmClear() }
        updateButton.setOnClickListener { checkUpdate() }
    }

    private fun refreshUpdateState() {
        val last = Prefs.getUpdateCheckAt(this)
        val whenText = if (last <= 0L) "还没检查过" else
            SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(last))
        updateStateText.text = "当前 ${UpdateChecker.currentLabel} · 上次检查 $whenText\n" +
            "有新版本会在这里提示，也可以在课表页自动弹出；下载走 GitHub 直链，装完即更新。"
    }

    private fun checkUpdate() {
        if (checking) return
        checking = true
        updateButton.isEnabled = false
        updateStateText.text = "正在向 GitHub 查询最新版本…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { UpdateChecker.check() }
            checking = false
            updateButton.isEnabled = true
            Prefs.setUpdateCheckAt(this@SettingsActivity, System.currentTimeMillis())
            when (result) {
                is UpdateChecker.Result.Found -> {
                    if (result.newer) {
                        updateStateText.text = "发现新版本 ${result.release.tag}，点下方按钮更新"
                        UpdateDialog.prompt(this@SettingsActivity, result.release, manual = true)
                    } else {
                        Prefs.setPendingUpdateUrl(this@SettingsActivity, "")
                        refreshUpdateState()
                        updateStateText.text = "已是最新版本 ${UpdateChecker.currentLabel}\n" +
                            "有新版本会在这里提示，也可以在课表页自动弹出；下载走 GitHub 直链，装完即更新。"
                        Toast.makeText(this@SettingsActivity, "已是最新版本", Toast.LENGTH_SHORT).show()
                    }
                }
                is UpdateChecker.Result.Failed -> {
                    refreshUpdateState()
                    UpdateDialog.showFailure(this@SettingsActivity, result.message)
                }
            }
        }
    }

    private fun refreshStatus() {
        val online = Network.isOnline(this)
        networkText.text = if (online) {
            "已联网（${Network.typeText(this)}）· 打开 App 会自动登录并核对课表"
        } else {
            "手机没有联网：课表只能看上次缓存的内容"
        }
        val last = Prefs.getLastSyncAt(this)
        val url = Prefs.getScheduleUrl(this)
        val base = Prefs.getBaseUrl(this)
        lastSyncText.text = when {
            last <= 0L -> "还没有成功同步过"
            url.isBlank() -> "上次同步：" + SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(last))
            else -> "上次同步：" + SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(last)) +
                "\n数据来自：" + if (base.isNotBlank()) url.removePrefix(base) else url
        }
    }

    /** 弹日历选开学日期；选哪天都行，保存时会归到那一周的周一。 */
    private fun pickTermStart() {
        val current = TermWeek.parse(termStartInput.text?.toString()?.trim().orEmpty())
        val base = Calendar.getInstance().apply { time = current ?: Date() }
        DatePickerDialog(
            this,
            { _, year, month, day ->
                val picked = Calendar.getInstance().apply {
                    set(year, month, day, 0, 0, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                termStartInput.setText(TermWeek.formatIt(TermWeek.mondayOf(picked.time)))
                refreshTermHint()
            },
            base.get(Calendar.YEAR),
            base.get(Calendar.MONTH),
            base.get(Calendar.DAY_OF_MONTH)
        ).apply { setTitle("选第一周里的任意一天") }.show()
    }

    private fun refreshTermHint() {
        val value = termStartInput.text?.toString()?.trim().orEmpty()
        termHint.text = if (value.isBlank()) {
            "还没设置。设置后打开 App 会自动停到当前这一周，表头也会带上日期。"
        } else {
            TermWeek.describe(value)
        }
    }

    private fun save() {
        val raw = termStartInput.text?.toString()?.trim().orEmpty()
        val termStart = when {
            raw.isEmpty() -> ""
            TermWeek.parse(raw) == null -> {
                Toast.makeText(this, "开学日期格式应为 2026-09-07", Toast.LENGTH_SHORT).show()
                return
            }
            else -> TermWeek.mondayOf(raw).orEmpty()
        }
        val interval = intervalInput.text?.toString()?.toIntOrNull() ?: 6

        Prefs.setTermStart(this, termStart)
        Prefs.setIntervalHours(this, interval)
        Prefs.setAutoCheck(this, autoSwitch.isChecked)

        if (autoSwitch.isChecked) {
            SyncWorker.schedulePeriodic(this)
        } else {
            SyncWorker.cancel(this)
        }
        Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show()
        finish()
    }

    /** 把上次抓到的课表页面分享出去，方便排查「解析不到课程」。 */
    private fun shareRawPage() {
        val file = File(filesDir, "last_schedule.html")
        if (!file.exists()) {
            Toast.makeText(this, "还没有课表页面可导出", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/html"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "课表页面（排查用）")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "导出课表页面"))
        }.onFailure {
            AlertDialog.Builder(this)
                .setTitle("导出失败")
                .setMessage("可以把文件路径记下来：${file.absolutePath}")
                .setPositiveButton("知道了", null)
                .show()
        }
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle("清除缓存并退出登录")
            .setMessage("会删除本机保存的学号、密码、登录会话、课表和浏览器登录痕迹，下次需要重新登录。")
            .setNegativeButton("取消", null)
            .setPositiveButton("清除") { _, _ ->
                SyncEngine.forget()
                Prefs.clearLogin(this)
                WebSession.clear(this)
                SyncWorker.cancel(this)
                val intent = Intent(this, LoginActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                startActivity(intent)
                finish()
            }
            .show()
    }
}
