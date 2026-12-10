package com.gyu.schedule.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.gyu.schedule.data.Prefs
import com.gyu.schedule.net.SyncEngine
import com.gyu.schedule.util.Network
import com.gyu.schedule.util.Notify
import java.util.concurrent.TimeUnit

/**
 * 后台定时检查：手机有网就自己登录教务系统拉一次课表，有变化就发通知。
 * 全程在手机上完成，不需要电脑配合。
 */
class SyncWorker(appContext: Context, params: WorkerParameters) :
    CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        if (!Prefs.isAutoCheck(context) || !Prefs.hasAccount(context)) {
            return Result.success()
        }
        if (!Network.isOnline(context)) {
            return Result.success()
        }
        return when (
            val result = SyncEngine.sync(
                context,
                Prefs.getUsername(context),
                Prefs.getPassword(context)
            )
        ) {
            is SyncEngine.Result.Success -> {
                SyncEngine.persist(context, result.schedule)
                if (result.changed) {
                    Notify.showChange(context, result.changes, result.schedule.termLabel)
                }
                Result.success()
            }
            // 需要人工输验证码 / 网络问题：不打扰用户，等下次或下次打开 App
            else -> Result.success()
        }
    }

    companion object {
        private const val WORK_NAME = "schedule-periodic-sync"

        fun schedulePeriodic(context: Context) {
            val hours = Prefs.getIntervalHours(context).coerceIn(1, 24)
            val request = PeriodicWorkRequestBuilder<SyncWorker>(hours.toLong(), TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
                request
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}
