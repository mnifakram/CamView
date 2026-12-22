package com.camviewtv

import android.app.Application
import com.camviewtv.security.AppLock

class CamViewApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLock.install(this)
    }
}
