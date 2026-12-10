package com.gyu.schedule.web

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView

/**
 * 内置浏览器的痕迹清理：退出登录时把网页 Cookie、localStorage、缓存全部清掉，
 * 下次打开必须重新登录教务系统。
 *
 * 只能在主线程调用（WebView / CookieManager 的限制）。
 */
object WebSession {

    fun clear(context: Context) {
        runCatching {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        }
        runCatching { WebStorage.getInstance().deleteAllData() }
        runCatching {
            WebView(context.applicationContext).apply {
                clearCache(true)
                clearFormData()
                clearHistory()
                destroy()
            }
        }
    }
}
