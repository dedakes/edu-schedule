package com.gyu.schedule.util

import android.app.Activity
import android.graphics.BitmapFactory
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.gyu.schedule.R

/**
 * 验证码自动识别失败时的兜底：把教务系统给的验证码图片显示出来，让用户自己填。
 */
object CaptchaDialog {

    fun show(
        activity: Activity,
        hint: String,
        image: ByteArray,
        onConfirm: (String) -> Unit
    ) {
        if (activity.isFinishing) return
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_captcha, null)
        val hintView = view.findViewById<TextView>(R.id.hintText)
        val imageView = view.findViewById<ImageView>(R.id.captchaImage)
        val input = view.findViewById<EditText>(R.id.captchaInput)

        hintView.text = hint
        val bitmap = if (image.isNotEmpty()) {
            BitmapFactory.decodeByteArray(image, 0, image.size)
        } else {
            null
        }
        if (bitmap != null) imageView.setImageBitmap(bitmap) else imageView.visibility = View.GONE

        AlertDialog.Builder(activity)
            .setTitle("需要输入验证码")
            .setView(view)
            .setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ ->
                val code = input.text.toString().trim()
                if (code.isNotEmpty()) onConfirm(code)
            }
            .show()
    }
}
