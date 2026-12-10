package com.gyu.schedule.net

import com.google.gson.JsonParser
import com.gyu.schedule.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 检查 GitHub Releases 上有没有新版本。
 *
 * 更新源是公开仓库 dedakes/edu-schedule 的 latest release：
 * 只读 https://api.github.com/repos/... 拿 tag 与 apk 资产直链，不需要账号，也不上传任何信息。
 */
object UpdateChecker {

    const val OWNER = "dedakes"
    const val REPO = "edu-schedule"

    /**
     * 同一个小版本要连续再发几次时用的修订号：发布正式版本时为 0，tag 就是 v2.1.0；
     * 同一版本号下再修一次才改成 1、2…
     */
    const val CURRENT_REVISION = 0

    const val RELEASES_PAGE = "https://github.com/$OWNER/$REPO/releases"
    private const val API_LATEST = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"

    /** 例如 v2.1.0，或同一版本号下的 v2.1.0-1 */
    val currentLabel: String
        get() = if (CURRENT_REVISION > 0) {
            "v${BuildConfig.VERSION_NAME}-$CURRENT_REVISION"
        } else {
            "v${BuildConfig.VERSION_NAME}"
        }

    data class Release(
        val tag: String,
        val title: String,
        val notes: String,
        val pageUrl: String,
        val apkUrl: String,
        val apkName: String,
        val apkSize: Long
    )

    sealed class Result {
        data class Found(val release: Release, val newer: Boolean) : Result()
        data class Failed(val message: String) : Result()
    }

    fun check(): Result {
        val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder()
            .url(API_LATEST)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "CourseTable-Android")
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.code == 404) {
                    return Result.Failed("更新源暂时不可用（仓库未公开或还没有发布版本）")
                }
                if (!response.isSuccessful) {
                    return Result.Failed("检查更新失败（HTTP ${response.code}）")
                }
                val json = JsonParser.parseString(body).asJsonObject
                val tag = json.get("tag_name")?.asString.orEmpty().ifBlank { return Result.Failed("更新源返回的数据不完整") }
                val title = json.get("name")?.asString.orEmpty().ifBlank { tag }
                val notes = json.get("body")?.asString.orEmpty()
                val pageUrl = json.get("html_url")?.asString.orEmpty().ifBlank { "$RELEASES_PAGE/tag/$tag" }

                var apkUrl = ""
                var apkName = ""
                var apkSize = 0L
                json.getAsJsonArray("assets")?.forEach { element ->
                    val asset = element.asJsonObject
                    val name = asset.get("name")?.asString.orEmpty()
                    if (apkUrl.isBlank() && name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.get("browser_download_url")?.asString.orEmpty()
                        apkName = name
                        apkSize = asset.get("size")?.asLong ?: 0L
                    }
                }
                Result.Found(Release(tag, title, notes, pageUrl, apkUrl, apkName, apkSize), isNewer(tag))
            }
        } catch (t: Throwable) {
            Result.Failed("检查更新失败：${t.message ?: "网络异常"}")
        }
    }

    /** 远端 tag（v2.1.0）比当前这一版新吗。 */
    fun isNewer(tag: String): Boolean {
        val remote = parseTag(tag)
        val local = BuildConfig.VERSION_NAME.split('.').map { it.toIntOrNull() ?: 0 }
        val byName = compareNumbers(remote.first, local)
        return if (byName != 0) byName > 0 else remote.second > CURRENT_REVISION
    }

    private fun parseTag(tag: String): Pair<List<Int>, Int> {
        val text = tag.trim().removePrefix("v").removePrefix("V")
        val main = text.substringBefore('-')
        val revision = text.substringAfter('-', "").toIntOrNull() ?: 0
        val numbers = main.split('.').map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        return numbers to revision
    }

    private fun compareNumbers(a: List<Int>, b: List<Int>): Int {
        val size = maxOf(a.size, b.size)
        for (index in 0 until size) {
            val left = a.getOrElse(index) { 0 }
            val right = b.getOrElse(index) { 0 }
            if (left != right) return left.compareTo(right)
        }
        return 0
    }
}
