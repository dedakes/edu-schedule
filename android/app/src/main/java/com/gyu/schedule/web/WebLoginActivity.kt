package com.gyu.schedule.web

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.gyu.schedule.MainActivity
import com.gyu.schedule.R
import com.gyu.schedule.data.Prefs
import com.gyu.schedule.work.SyncWorker
import org.json.JSONArray
import java.net.URI
import java.net.URLEncoder

/**
 * 内置浏览器：打开学校教务系统登录页，用户自己在网页里输账号、验证码。
 *
 * 两种进入方式：
 * - [MODE_URL]：用户直接给了网址，直接打开；
 * - [MODE_SEARCH]：只给学校名称，先用搜索引擎搜，再把结果里的链接抓出来让用户确认。
 *
 * 登录成功后：把网页里的学号密码、会话 Cookie 和学校根地址存进本地加密仓库，
 * 然后进课表页。所有数据只在本机，不经过任何服务器。
 */
class WebLoginActivity : AppCompatActivity() {

    companion object {
        const val MODE_URL = "url"
        const val MODE_SEARCH = "search"
        private const val EXTRA_MODE = "mode"
        private const val EXTRA_QUERY = "query"
        private const val BRIDGE_NAME = "CourseBridge"

        fun start(context: Context, mode: String, query: String) {
            context.startActivity(
                Intent(context, WebLoginActivity::class.java)
                    .putExtra(EXTRA_MODE, mode)
                    .putExtra(EXTRA_QUERY, query)
            )
        }
    }

    private lateinit var toolbar: MaterialToolbar
    private lateinit var webView: WebView
    private lateinit var pageProgress: ProgressBar
    private lateinit var statusText: TextView

    private var mode: String = MODE_URL
    private var query: String = ""

    /** 已经在浏览真实网页（而不是搜索结果页）。 */
    private var browsing = false
    private var resultsShown = false
    private var done = false

    private var capturedUser = ""
    private var capturedPass = ""
    private var loggedInUrl = ""

    /** 定时把登录表单里的学号密码读回原生层：不依赖「用户点了一下」这个瞬间。 */
    private val pollHandler = Handler(Looper.getMainLooper())
    private val pollTask = object : Runnable {
        override fun run() {
            if (!browsing || done || isFinishing) return
            webView.evaluateJavascript(READ_CREDENTIALS_JS, null)
            pollHandler.postDelayed(this, 700)
        }
    }

    private var askedManual = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_web_login)

        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_URL
        query = intent.getStringExtra(EXTRA_QUERY).orEmpty()
        browsing = mode == MODE_URL

        toolbar = findViewById(R.id.toolbar)
        webView = findViewById(R.id.webView)
        pageProgress = findViewById(R.id.pageProgress)
        statusText = findViewById(R.id.statusText)

        toolbar.setNavigationOnClickListener { goBack() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })

        setUpWebView()

        val startUrl = if (browsing) query else searchUrl(query)
        statusText.text = startUrl
        webView.loadUrl(startUrl)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setUpWebView() {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        // 有些学校的教务系统部分资源还是 http，兼容一下
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.addJavascriptInterface(Bridge(), BRIDGE_NAME)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                // 只放行 http/https，其余（intent://、tel: 等）一律拦掉，避免跳出 App
                val scheme = request?.url?.scheme?.lowercase().orEmpty()
                return scheme != "http" && scheme != "https"
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                pageProgress.visibility = View.VISIBLE
                if (!url.isNullOrBlank()) statusText.text = url
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                pageProgress.visibility = View.GONE
                val pageUrl = url ?: return
                statusText.text = pageUrl
                if (done) return

                if (!browsing) {
                    if (!resultsShown && isSearchPage(pageUrl)) scrapeResults()
                    return
                }
                injectCredentialHook()
                startPolling()
                detectLoggedIn(pageUrl)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    pageProgress.visibility = View.GONE
                    statusText.text = "打不开这个页面：${error?.description ?: "网络错误"}"
                }
            }
        }
    }

    // ------------------------------------------------------------ 搜索学校

    private fun searchUrl(school: String): String {
        val text = URLEncoder.encode("$school 教务系统 学生登录", "UTF-8")
        return "https://cn.bing.com/search?q=$text"
    }

    private fun isSearchPage(url: String): Boolean = url.contains("bing.com/search")

    /** 在搜索结果页里把站外链接抠出来，交给用户挑。 */
    private fun scrapeResults() {
        resultsShown = true
        webView.evaluateJavascript(SCRAPE_JS, null)
    }

    private fun handleSearchLinks(json: String) {
        if (browsing || isFinishing) return
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return
        val items = mutableListOf<Pair<String, String>>()
        for (index in 0 until array.length()) {
            val node = array.optJSONObject(index) ?: continue
            val title = node.optString("t").trim()
            val url = node.optString("h").trim()
            if (title.isNotEmpty() && url.startsWith("http")) items.add(title to url)
        }
        if (items.isEmpty()) {
            statusText.text = "没搜到可用链接，换个说法再试，或直接填网址"
            return
        }

        val ranked = items
            .sortedByDescending { (title, url) -> score(title, url) }
            .take(12)
        val labels = ranked.map { (title, url) -> "$title\n$url" }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("选学校教务系统入口")
            .setItems(labels) { _, which ->
                val (_, url) = ranked[which]
                browsing = true
                statusText.text = url
                webView.loadUrl(url)
            }
            .setNegativeButton("直接填网址") { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }

    private fun score(title: String, url: String): Int {
        var value = 0
        val text = title + url
        if (text.contains("教务")) value += 3
        if (text.contains("jwxt") || text.contains("jwc") || text.contains("jw.")) value += 3
        if (text.contains(".edu.cn")) value += 2
        if (text.contains("登录")) value += 1
        return value
    }

    // ------------------------------------------------------------ 登录检测

    /** 每次页面加载完都挂一次钩子：用户点登录时把表单里的学号密码读出来。 */
    private fun injectCredentialHook() {
        webView.evaluateJavascript(HOOK_JS, null)
    }

    private fun detectLoggedIn(pageUrl: String) {
        if (loggedInUrl.isNotBlank()) {
            tryComplete()
            return
        }
        if (pageUrl.contains("verifycode")) return
        // 多数教务系统登录后会跳进 /framework/xsMain.jsp 这类框架页，URL 本身就能判定
        if (looksLoggedInByUrl(pageUrl)) {
            markLoggedIn(pageUrl)
            return
        }
        // 框架页的正文在子 frame 里，脚本要连 frame 一起扫
        webView.evaluateJavascript(LOGIN_CHECK_JS) { value ->
            if (!isFinishing && loggedInUrl.isBlank() && value != null && value.contains("1")) {
                markLoggedIn(pageUrl)
            }
        }
    }

    private fun looksLoggedInByUrl(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.contains("login") || lower.contains("verifycode")) return false
        return lower.contains("/framework/") ||
            lower.contains("xsmain") ||
            lower.contains("/jsxsd/xk/") ||
            lower.contains("index_initmenu") ||
            lower.contains("/xtgl/index") ||
            lower.contains("main.jsp")
    }

    private fun markLoggedIn(pageUrl: String) {
        if (loggedInUrl.isNotBlank()) return
        loggedInUrl = pageUrl
        statusText.text = "已登录教务系统，正在读取账号信息…"
        tryComplete()
        // 已经进了课表页却还没读到账号密码：等几秒兜底，别卡在这里
        if (!done) {
            pollHandler.postDelayed({
                if (!done && !isFinishing) promptCredentials()
            }, 5000)
        }
    }

    private fun startPolling() {
        if (done) return
        pollHandler.removeCallbacks(pollTask)
        pollHandler.postDelayed(pollTask, 600)
    }

    private fun stopPolling() {
        pollHandler.removeCallbacks(pollTask)
    }

    /** 网页已经登录成功，但登录框里的账号密码没读到：让用户补一次。 */
    private fun promptCredentials() {
        if (askedManual || done || isFinishing) return
        askedManual = true
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val userInput = EditText(this).apply {
            hint = "学号 / 账号"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val passInput = EditText(this).apply {
            hint = "密码"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(userInput)
        box.addView(passInput)

        AlertDialog.Builder(this)
            .setTitle("补充账号密码")
            .setMessage("网页这边已经登录成功，但没读到登录框里的账号密码。填一次就会加密保存在本机，下次进来自动登录。")
            .setView(box)
            .setPositiveButton("保存并进入") { _, _ ->
                val account = userInput.text.toString().trim()
                val password = passInput.text.toString()
                if (account.isEmpty() || password.isEmpty()) {
                    Toast.makeText(this, "账号和密码都要填", Toast.LENGTH_SHORT).show()
                    askedManual = false
                } else {
                    capturedUser = account
                    capturedPass = password
                    statusText.text = "正在保存账号…"
                    tryComplete()
                }
            }
            .setNegativeButton("稍后", null)
            .show()
    }

    private fun handleCredential(user: String, pass: String) {
        val account = user.trim()
        if (account.isEmpty() || pass.isEmpty()) return
        // 只认正在浏览的网页里提交的表单
        if (!browsing) return

        capturedUser = account
        capturedPass = pass
        tryComplete()
    }

    private fun tryComplete() {
        if (done) return
        if (loggedInUrl.isBlank() || capturedUser.isBlank() || capturedPass.isBlank()) return
        done = true
        stopPolling()

        val base = baseOf(loggedInUrl)
        if (base.isBlank()) {
            done = false
            return
        }

        Prefs.setBaseUrl(this, base)
        Prefs.saveAccount(this, capturedUser, capturedPass)
        Prefs.setScheduleUrl(this, "")
        Prefs.setCookies(this, readCookies(base))
        SyncWorker.schedulePeriodic(this)

        statusText.text = "登录成功，账号已加密保存在本机，正在读取课表…"
        Toast.makeText(this, "登录成功，正在读取课表", Toast.LENGTH_SHORT).show()

        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finish()
    }

    /** CookieManager 里这个站点的 Cookie，按「name=value」逐行存进本地仓库。 */
    private fun readCookies(base: String): String {
        val raw = CookieManager.getInstance().getCookie(base).orEmpty()
        return raw.split(";").mapNotNull { part ->
            val text = part.trim()
            val index = text.indexOf('=')
            if (index > 0) text.substring(0, index) + "=" + text.substring(index + 1) else null
        }.joinToString("\n")
    }

    private fun baseOf(url: String): String {
        val uri = runCatching { URI(url) }.getOrNull() ?: return ""
        val host = uri.host ?: return ""
        val port = if (uri.port > 0) ":${uri.port}" else ""
        val scheme = uri.scheme ?: "https"
        return "$scheme://$host$port"
    }

    private fun goBack() {
        if (webView.canGoBack()) webView.goBack() else finish()
    }

    override fun onDestroy() {
        stopPolling()
        runCatching {
            webView.removeJavascriptInterface(BRIDGE_NAME)
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.destroy()
        }
        super.onDestroy()
    }

    /** 网页里看到密码框时，把学号密码传回原生层。 */
    private inner class Bridge {

        @JavascriptInterface
        fun onCredential(user: String?, pass: String?) {
            runOnUiThread { handleCredential(user.orEmpty(), pass.orEmpty()) }
        }

        @JavascriptInterface
        fun onSearchLinks(json: String?) {
            runOnUiThread { handleSearchLinks(json.orEmpty()) }
        }
    }

    private val HOOK_JS = """
        (function(){
          if (window.__ctHook) return 'ok';
          window.__ctHook = true;
          window.__ctLastPwd = '';
          document.addEventListener('input', function(e){
            var t = e.target;
            if (t && t.tagName === 'INPUT' && (t.type || '').toLowerCase() === 'password') {
              window.__ctLastPwd = t.value;
            }
          }, true);
          function val(list){
            for (var i = 0; i < list.length; i++) {
              var el = document.querySelector(list[i]);
              if (el && el.value) return el.value;
            }
            return '';
          }
          function grab(){
            var u = val(['#userAccount','input[name=userAccount]','input[name=username]','input[name=account]','input[id*=account]','input[id*=user]','input[type=text]']);
            var p = val(['#userPassword','input[name=userPassword]','input[name=password]','input[type=password]']);
            if (!p) p = window.__ctLastPwd || '';
            if (u && p) window.CourseBridge.onCredential(u, p);
          }
          document.addEventListener('submit', grab, true);
          document.addEventListener('click', function(){ grab(); }, true);
          document.addEventListener('keydown', function(e){ if (e.key === 'Enter') grab(); }, true);
          return 'ok';
        })()
    """.trimIndent()

    private val LOGIN_CHECK_JS = """
        (function(){
          function hit(doc){
            if (!doc || !doc.body) return false;
            var t = doc.body.innerText || doc.body.textContent || '';
            if (!t) return false;
            return t.indexOf('退出系统') >= 0 || t.indexOf('安全退出') >= 0 || t.indexOf('注销') >= 0;
          }
          if (hit(document)) return '1';
          try {
            for (var i = 0; i < window.frames.length; i++) {
              try { if (hit(window.frames[i].document)) return '1'; } catch (e) {}
            }
          } catch (e) {}
          return '0';
        })()
    """.trimIndent()

    /** 定时读登录框：只要两个框都有值就回传，不靠按钮点击事件。 */
    private val READ_CREDENTIALS_JS = """
        (function(){
          function val(doc, list){
            for (var i = 0; i < list.length; i++) {
              var el = doc.querySelector(list[i]);
              if (el && el.value) return el.value;
            }
            return '';
          }
          function grab(doc){
            if (!doc) return false;
            var u = val(doc, ['#userAccount','input[name=userAccount]','input[name=username]','input[name=account]','input[id*=account]','input[id*=user]']);
            var p = val(doc, ['#userPassword','input[name=userPassword]','input[name=password]','input[type=password]']);
            if (u && p) { try { window.CourseBridge.onCredential(u, p); return true; } catch (e) {} }
            return false;
          }
          if (grab(document)) return 'ok';
          try {
            for (var i = 0; i < window.frames.length; i++) {
              var d = null;
              try { d = window.frames[i].document; } catch (e) { d = null; }
              if (d && grab(d)) return 'ok';
            }
          } catch (e) {}
          return 'ok';
        })()
    """.trimIndent()

    private val SCRAPE_JS = """
        (function(){
          var out = [];
          var seen = {};
          var as = document.querySelectorAll('a[href]');
          for (var i = 0; i < as.length && out.length < 40; i++) {
            var a = as[i];
            var h = a.href || '';
            var t = (a.innerText || a.textContent || '').replace(/\s+/g, ' ').trim();
            if (h.indexOf('http') !== 0) continue;
            if (h.indexOf('bing.com') >= 0 || h.indexOf('microsoft.com') >= 0) continue;
            if (t.length < 2) continue;
            if (seen[h]) continue;
            seen[h] = 1;
            out.push({t: t.substring(0, 80), h: h});
          }
          window.CourseBridge.onSearchLinks(JSON.stringify(out));
          return 'ok';
        })()
    """.trimIndent()
}
