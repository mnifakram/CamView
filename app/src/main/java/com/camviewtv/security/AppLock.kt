package com.camviewtv.security

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import com.camviewtv.ui.PinActivity

/**
 * Keeps the app behind the PIN, when one is set.
 *
 * The app unlocks for as long as one of its screens is visible, and locks again as soon as none is:
 * Home, switching app, the TV going to standby or the app being closed. While locked, every screen
 * hides its content and the PIN screen is shown on top. Screens with a PIN set are also marked
 * secure, so the TV's recent-apps list and screenshots cannot show the cameras.
 */
object AppLock {

    /** Screens shown while locked (the PIN screen itself). */
    interface Exempt

    private var unlocked = false
    private var startedActivities = 0

    fun isLocked(context: Context): Boolean = !unlocked && PinStore(context).isPinSet

    /** Called by the PIN screen once the right PIN was entered, or a new PIN was set. */
    fun unlock() {
        unlocked = true
    }

    fun install(application: Application) {
        application.registerActivityLifecycleCallbacks(Gate)
    }

    private object Gate : Application.ActivityLifecycleCallbacks {

        override fun onActivityStarted(activity: Activity) {
            startedActivities++
            if (activity is Exempt) return
            val pinSet = PinStore(activity).isPinSet
            if (pinSet) {
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
            val locked = pinSet && !unlocked
            activity.findViewById<View>(android.R.id.content).visibility = if (locked) View.INVISIBLE else View.VISIBLE
            if (locked) {
                activity.startActivity(Intent(activity, PinActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
            }
        }

        override fun onActivityStopped(activity: Activity) {
            startedActivities--
            if (startedActivities == 0 && !activity.isChangingConfigurations) unlocked = false
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }
}
