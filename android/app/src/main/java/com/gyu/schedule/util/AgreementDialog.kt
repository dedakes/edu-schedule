package com.gyu.schedule.util

import android.app.Activity
import android.view.LayoutInflater
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.gyu.schedule.R
import com.gyu.schedule.data.Prefs

/**
 * 首次启动的用户使用协议：讲清楚软件怎么运行、账号密码怎么保存，点「同意」才进得去。
 *
 * 同意状态记在本地 [Prefs]，之后启动不再打扰；条款有实质修改时把 [VERSION] 加一，
 * 老用户会再看到一次。
 */
object AgreementDialog {

    /** 协议版本：条款改了才加，加完之后所有用户都会重新确认一次。 */
    const val VERSION = 2

    /**
     * 没同意过就弹协议，返回 true 表示界面已经被协议占住，调用方应直接 return；
     * 返回 false 表示可以继续正常初始化。
     */
    fun showIfNeeded(activity: Activity, onAgree: () -> Unit, onDecline: () -> Unit): Boolean {
        if (Prefs.getAgreementVersion(activity) >= VERSION) return false
        if (activity.isFinishing || activity.isDestroyed) return false

        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_agreement, null)
        view.findViewById<TextView>(R.id.agreementText).text = AGREEMENT

        // 协议较长：滚动区高度跟着屏幕走，小屏上不至于把按钮挤出屏幕
        val metrics = activity.resources.displayMetrics
        val scrollHeight = (metrics.heightPixels * 0.55f).toInt()
            .coerceAtLeast((220 * metrics.density).toInt())
        val scroll = view.findViewById<ScrollView>(R.id.agreementScroll)
        scroll.layoutParams = scroll.layoutParams.apply { height = scrollHeight }

        val dialog = AlertDialog.Builder(activity)
            .setView(view)
            .setCancelable(false)
            .create()

        view.findViewById<Button>(R.id.declineButton).setOnClickListener {
            dialog.dismiss()
            onDecline()
        }
        view.findViewById<Button>(R.id.agreeButton).setOnClickListener {
            Prefs.setAgreementVersion(activity, VERSION)
            dialog.dismiss()
            onAgree()
        }

        dialog.setCanceledOnTouchOutside(false)
        dialog.show()
        return true
    }

    private val AGREEMENT = """
        《课表助手用户使用协议》

        更新日期：2026 年 12 月

        一、这个软件是做什么的
        课表助手是学生查看个人课表的工具，不是学校官方应用，也不绑定某一所学校。软件内置浏览器，你在里面打开自己学校的教务系统（网址由你输入，或输入学校名称后由软件搜索并列出候选链接、你确认后进入），登录后读取「学期理论课表」，并在课表发生变化（调课、换教室、补课）时提醒你。登录、验证码识别、课表解析全部在手机上完成，软件没有自己的服务器。

        二、学号和密码怎么处理
        1. 为免每次打开都手动登录，软件会在你于教务系统登录页点击登录时，读取你填写在该网页表单里的学号和密码，并保存在本机。
        2. 保存时使用系统提供的加密存储（AES-256）。个别机型不支持系统加密存储时，会降级为普通本地存储，这一点请知悉。
        3. 学号和密码不会上传到任何服务器，也不会用于登录教务系统以外的任何用途。
        4. 验证码识别在手机本地离线完成，验证码图片不会外传。
        5. 登录会话（Cookie）同样保存在本地，用于减少重复登录，不会外传。
        6. 退出登录会清空学号、密码、会话、课表缓存和内置浏览器的登录痕迹，下次需要重新登录；卸载软件或在系统设置里清除应用数据同样会删除。
        7. 请勿把已登录的手机借给他人，也不要向任何人透露学号和密码。软件在任何情况下都不会另行索要你的密码。

        三、软件会用到的权限与网络访问
        1. 网络、网络状态：打开教务系统网页、同步课表。
        2. 通知：课表变化时提醒你。拒绝通知只影响提醒，不影响课表读取。
        3. 内置浏览器访问的是你自己填写的学校网站，该网站自身如何收集信息由其负责，与本软件无关。

        四、你需要遵守的约定
        1. 只查询本人的课表等信息，不登录他人账号，不使用本软件批量抓取、转卖或传播他人信息。
        2. 不对教务系统进行压力测试、攻击，或做任何可能影响其正常运行的操作。
        3. 遵守学校规章制度和法律法规。因违规使用产生的一切后果由使用者自行承担。

        五、免责说明
        1. 课表、教师、教室等信息均来自学校教务系统，最终以教务系统显示为准，软件只负责把页面内容解析后展示。
        2. 教务系统改版、网络异常、手机系统限制等情况可能导致同步失败或显示延迟，软件不承担由此产生的后果。
        3. 本软件免费提供、按现状使用，不对因使用或无法使用本软件造成的间接损失负责。

        六、协议的更新
        后续版本可能调整本协议内容，调整后会在启动时重新提示；你继续使用即视为接受更新后的协议。

        点击「同意并继续」表示你已阅读并同意以上全部内容；点击「不同意并退出」将直接退出软件，不会读取任何信息。
    """.trimIndent()
}
