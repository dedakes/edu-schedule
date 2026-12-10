package com.gyu.schedule

import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.gyu.schedule.ocr.CaptchaOcr
import com.gyu.schedule.util.AgreementDialog
import com.gyu.schedule.util.Network
import com.gyu.schedule.web.WebLoginActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.net.URI

/**
 * 登录页：不再在本页直接收学号密码，而是把用户送进内置浏览器登录学校教务系统。
 *
 * 两条路：给网址，或给学校名称让软件自己去搜。登录成功后由 [WebLoginActivity]
 * 把账号密码加密存到本机，然后进课表页。
 */
class LoginActivity : AppCompatActivity() {

    private lateinit var urlInput: TextInputEditText
    private lateinit var schoolInput: TextInputEditText
    private lateinit var statusText: TextView
    private lateinit var netStateText: TextView

    /** 协议弹窗挡在前面时 onStart 仍会跑，用这个标记让后面的逻辑等着。 */
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 兜底：万一协议还没同意就进到登录页，同样先确认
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
        setContentView(R.layout.activity_login)

        urlInput = findViewById(R.id.urlInput)
        schoolInput = findViewById(R.id.schoolInput)
        statusText = findViewById(R.id.statusText)
        netStateText = findViewById(R.id.netStateText)

        // 上次用过哪个学校：预填网址，方便直接再登录
        findViewById<MaterialButton>(R.id.openUrlButton).setOnClickListener { openByUrl() }
        findViewById<MaterialButton>(R.id.searchButton).setOnClickListener { searchSchool() }
        showNetworkState()

        // 后台先把验证码识别模型加载好（网页登录后如需自动重连会用上）
        lifecycleScope.launch(Dispatchers.IO) { CaptchaOcr.init(this@LoginActivity) }
    }

    override fun onStart() {
        super.onStart()
        if (!started) return
        showNetworkState()
    }

    private fun showNetworkState() {
        val online = Network.isOnline(this)
        netStateText.text = if (online) {
            "已联网（${Network.typeText(this)}）· 可以在下面用内置浏览器登录教务系统"
        } else {
            "手机没有联网：请打开 Wi-Fi 或移动数据后再登录"
        }
    }

    private fun openByUrl() {
        if (!Network.isOnline(this)) {
            statusText.text = "手机没有联网，打不开教务系统"
            showNetworkState()
            return
        }
        val url = normalizeUrl(urlInput.text?.toString().orEmpty())
        if (url == null) {
            statusText.text = "网址看起来不对，示例：https://jwxt.xxx.edu.cn"
            return
        }
        statusText.text = ""
        WebLoginActivity.start(this, WebLoginActivity.MODE_URL, url)
    }

    private fun searchSchool() {
        if (!Network.isOnline(this)) {
            statusText.text = "手机没有联网，搜不了学校"
            showNetworkState()
            return
        }
        val name = schoolInput.text?.toString()?.trim().orEmpty()
        if (name.isEmpty()) {
            statusText.text = "先填学校名称，比如「贵州大学」"
            return
        }
        statusText.text = ""
        WebLoginActivity.start(this, WebLoginActivity.MODE_SEARCH, name)
    }

    /** 补 http(s)、去掉末尾斜杠；host 里没有点的一律当输错。 */
    private fun normalizeUrl(raw: String): String? {
        var text = raw.trim()
        if (text.isEmpty()) return null
        if (!text.startsWith("http://") && !text.startsWith("https://")) {
            text = "https://$text"
        }
        val host = runCatching { URI(text).host }.getOrNull().orEmpty()
        if (host.isBlank() || !host.contains('.')) return null
        return text.trimEnd('/')
    }
}
