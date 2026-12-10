package com.gyu.schedule.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.gyu.schedule.MainActivity
import com.gyu.schedule.R
import com.gyu.schedule.data.ChangeItem

object Notify {

    private const val CHANNEL_ID = "schedule_updates"
    private const val NOTIFY_ID = 1001

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "课表变更提醒",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "教务系统课表发生变化时通知你"
            }
            context.getSystemService(NotificationManager::class.java)
                ?.createNotificationChannel(channel)
        }
    }

    fun showChange(context: Context, changes: List<ChangeItem>, termLabel: String) {
        val detail = if (changes.isEmpty()) {
            "课表内容和上次不一样，打开确认一下"
        } else {
            changes.joinToString("\n") { it.text }
        }
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(
                if (termLabel.isBlank()) "课表有更新" else "课表有更新（$termLabel）"
            )
            .setContentText(changes.firstOrNull()?.text ?: "课表发生变化")
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pending)

        try {
            NotificationManagerCompat.from(context).notify(NOTIFY_ID, builder.build())
        } catch (throwable: SecurityException) {
            // 用户没给通知权限，忽略即可
        }
    }
}
