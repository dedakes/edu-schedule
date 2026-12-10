package com.gyu.schedule

import android.app.Application
import com.gyu.schedule.util.Notify
import com.gyu.schedule.work.SyncWorker

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notify.createChannel(this)
        SyncWorker.schedulePeriodic(this)
    }
}
