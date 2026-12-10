package com.gyu.schedule.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.gyu.schedule.data.Prefs
import com.gyu.schedule.net.UpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 发现新版本后的提示、下载、拉起系统安装器。
 * 下载走 GitHub 发布页的 apk 直链，文件落在 cache/update/ 下，装完可以随时删。
 */
object UpdateDialog {

    private const val NOTE_LIMIT = 800

    /** 有新版本时弹窗。manual=true 表示用户自己点的「检查更新」，此时「以后再说」不记为跳过。 */
    fun prompt(activity: AppCompatActivity, release: UpdateChecker.Release, manual: Boolean) {
        if (activity.isFinishing || activity.isDestroyed) return
        val notes = release.notes.trim().take(NOTE_LIMIT).ifBlank { "（这个版本没有写更新说明）" }
        val message = buildString {
            append("当前版本 ").append(UpdateChecker.currentLabel)
            append(" → 最新 ").append(release.tag).append("\n\n")
            append(notes)
            if (release.apkSize > 0) {
                append("\n\n安装包 ").append(String.format("%.1f MB", release.apkSize / 1024.0 / 1024.0))
            }
            append("\n\nGitHub 直链：\n").append(release.pageUrl)
        }

        AlertDialog.Builder(activity)
            .setTitle("发现新版本 ${release.tag}")
            .setMessage(message)
            .setPositiveButton("立即更新") { _, _ -> downloadAndInstall(activity, release) }
            .setNeutralButton("复制直链") { _, _ ->
                val link = release.apkUrl.ifBlank { release.pageUrl }
                copy(activity, link)
                Toast.makeText(activity, "直链已复制，可以发到微信里用浏览器下载", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("以后再说") { _, _ ->
                if (!manual) Prefs.setSkippedUpdateTag(activity, release.tag)
            }
            .show()
    }

    /** 检查失败（手动检查时用）。 */
    fun showFailure(activity: AppCompatActivity, message: String) {
        AlertDialog.Builder(activity)
            .setTitle("检查更新失败")
            .setMessage("$message\n\n也可以直接打开 GitHub 发布页看：\n${UpdateChecker.RELEASES_PAGE}")
            .setPositiveButton("知道了", null)
            .setNeutralButton("打开发布页") { _, _ -> openUrl(activity, UpdateChecker.RELEASES_PAGE) }
            .show()
    }

    fun openUrl(context: Context, url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            Toast.makeText(context, "没有可用的浏览器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun copy(context: Context, text: String) {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        manager?.setPrimaryClip(ClipData.newPlainText("课表更新直链", text))
    }

    // ------------------------------------------------------------ 下载
    private fun downloadAndInstall(activity: AppCompatActivity, release: UpdateChecker.Release) {
        if (release.apkUrl.isBlank()) {
            // 没有 apk 资产时退回到发布页，至少能手动下载
            AlertDialog.Builder(activity)
                .setTitle("没有找到安装包直链")
                .setMessage("这个版本可能只放了源码，去发布页看看：\n${release.pageUrl}")
                .setPositiveButton("打开发布页") { _, _ -> openUrl(activity, release.pageUrl) }
                .setNegativeButton("取消", null)
                .show()
            return
        }

        val dir = File(activity.cacheDir, "update").apply { mkdirs() }
        val fileName = release.apkName.ifBlank { "course-update.apk" }
        val target = File(dir, fileName)

        // 上次已经下完（大小对得上）就直接装，不用再等 40MB
        if (target.exists() && release.apkSize > 0 && target.length() == release.apkSize) {
            install(activity, target)
            return
        }

        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val percent = TextView(activity).apply {
            text = "0%"
            setPadding(0, 8, 0, 0)
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * activity.resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(progressBar)
            addView(percent)
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("正在下载 ${release.tag}")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("取消", null)
            .create()
        var cancelled = false
        dialog.setOnDismissListener { cancelled = true }
        dialog.show()

        activity.lifecycleScope.launch {
            val error = withContext(Dispatchers.IO) {
                runCatching {
                    download(release, target) { done, total ->
                        activity.runOnUiThread {
                            val value = if (total > 0) (done * 100 / total).toInt() else 0
                            progressBar.progress = value
                            percent.text = "$value%"
                        }
                    }
                    null
                }.getOrElse { it.message ?: "下载失败" }
            }
            dialog.setOnDismissListener(null)
            dialog.dismiss()
            if (cancelled) return@launch
            if (error != null) {
                AlertDialog.Builder(activity)
                    .setTitle("下载失败")
                    .setMessage("$error\n\n可以用浏览器直接下载：\n${release.apkUrl}")
                    .setPositiveButton("用浏览器打开") { _, _ -> openUrl(activity, release.apkUrl) }
                    .setNegativeButton("取消", null)
                    .show()
                return@launch
            }
            Prefs.setPendingUpdateUrl(activity, release.apkUrl)
            install(activity, target)
        }
    }

    private fun download(
        release: UpdateChecker.Release,
        target: File,
        onProgress: (Long, Long) -> Unit
    ) {
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder()
            .url(release.apkUrl)
            .header("Accept", "application/octet-stream")
            .header("User-Agent", "CourseTable-Android")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            val body = response.body ?: error("下载内容为空")
            val total = if (release.apkSize > 0) release.apkSize else body.contentLength()
            val temp = File(target.parentFile, target.name + ".part")
            temp.delete()
            body.byteStream().use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    var lastShown = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        done += read
                        if (done - lastShown > 512 * 1024 || done == total) {
                            lastShown = done
                            onProgress(done, total)
                        }
                    }
                    output.flush()
                }
            }
            if (total > 0 && temp.length() != total) {
                temp.delete()
                error("下载不完整（${temp.length()}/$total 字节），请重试")
            }
            target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }
    }

    // ------------------------------------------------------------ 安装
    private fun install(activity: AppCompatActivity, file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            AlertDialog.Builder(activity)
                .setTitle("还差一步：允许安装应用")
                .setMessage("安装包已经下好了。系统要求先允许「我的课表」安装应用，去设置里打开这一项，回来再点一次更新就行。")
                .setPositiveButton("去设置") { _, _ ->
                    runCatching {
                        activity.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:${activity.packageName}")
                            )
                        )
                    }.onFailure {
                        Toast.makeText(activity, "请到系统设置里允许安装未知来源应用", Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
        }.onFailure {
            Toast.makeText(activity, "打不开安装器：${it.message}", Toast.LENGTH_LONG).show()
        }
    }
}
