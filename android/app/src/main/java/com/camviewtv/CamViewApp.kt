package com.camviewtv

import android.app.Application
import com.camviewtv.data.AppSettings
import com.camviewtv.data.CameraRepository
import com.camviewtv.security.AppLock

class CamViewApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLock.install(this)
        val legacyLiveGroups = AppSettings(this).takeLegacyLiveGroupIds()
        if (legacyLiveGroups.isNotEmpty()) CameraRepository.get(this).applyLegacyLiveSelection(legacyLiveGroups)
    }
}
