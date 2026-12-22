package com.camviewtv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.camviewtv.data.AppSettings
import com.camviewtv.ui.LiveActivity

/** Opens the live view after the TV boots, when the user turned that on in Settings. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!AppSettings(context).startOnBoot) return
        // Allowed on Android 8/9 TVs; newer versions block background activity starts, and the user
        // can then pin the app to the home screen instead.
        context.startActivity(Intent(context, LiveActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
