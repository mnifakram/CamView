package com.camviewtv.data

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.core.content.edit
import com.camviewtv.R
import com.camviewtv.layout.LayoutCatalog
import com.camviewtv.player.QualityMode

/** How video is fitted into a tile whose shape differs from the camera's. */
enum class ScaleMode(val id: String, @StringRes val labelRes: Int) {
    FIT("fit", R.string.scale_fit),
    STRETCH("stretch", R.string.scale_stretch);

    companion object {
        fun fromId(id: String?): ScaleMode = entries.firstOrNull { it.id == id } ?: FIT
    }
}

/** Immutable snapshot of the settings that affect how streams are played. */
data class PlaybackSettings(
    val quality: QualityMode,
    val forceTcp: Boolean,
    val audioInFullScreen: Boolean,
)

/** User preferences plus the live-view state that should survive a TV power cycle. */
class AppSettings(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var quality: QualityMode
        get() = QualityMode.fromId(prefs.getString(KEY_QUALITY, null))
        set(value) = prefs.edit { putString(KEY_QUALITY, value.id) }

    /** RTP over the RTSP TCP connection: no packet loss artefacts on Wi-Fi. UDP has less overhead. */
    var forceTcp: Boolean
        get() = prefs.getBoolean(KEY_FORCE_TCP, true)
        set(value) = prefs.edit { putBoolean(KEY_FORCE_TCP, value) }

    var scaleMode: ScaleMode
        get() = ScaleMode.fromId(prefs.getString(KEY_SCALE, null))
        set(value) = prefs.edit { putString(KEY_SCALE, value.id) }

    var showNames: Boolean
        get() = prefs.getBoolean(KEY_SHOW_NAMES, true)
        set(value) = prefs.edit { putBoolean(KEY_SHOW_NAMES, value) }

    var audioInFullScreen: Boolean
        get() = prefs.getBoolean(KEY_AUDIO, false)
        set(value) = prefs.edit { putBoolean(KEY_AUDIO, value) }

    /** Seconds between automatic page changes; 0 disables the tour. */
    var pageTourSeconds: Int
        get() = prefs.getInt(KEY_TOUR, 0)
        set(value) = prefs.edit { putInt(KEY_TOUR, value) }

    var startOnBoot: Boolean
        get() = prefs.getBoolean(KEY_BOOT, false)
        set(value) = prefs.edit { putBoolean(KEY_BOOT, value) }

    var layoutId: String
        get() = prefs.getString(KEY_LAYOUT, null) ?: LayoutCatalog.DEFAULT.id
        set(value) = prefs.edit { putString(KEY_LAYOUT, value) }

    var page: Int
        get() = prefs.getInt(KEY_PAGE, 0)
        set(value) = prefs.edit { putInt(KEY_PAGE, value) }

    /**
     * The groups older versions showed in the live view (empty: all), removed as it is read. The
     * live view now follows each group's own shown or hidden setting.
     */
    fun takeLegacyLiveGroupIds(): Set<String> {
        // Copied: the set returned by SharedPreferences must not be modified or kept.
        val ids = prefs.getStringSet(KEY_LIVE_GROUPS, null)?.toSet() ?: return emptySet()
        prefs.edit { remove(KEY_LIVE_GROUPS) }
        return ids
    }

    fun playback() = PlaybackSettings(quality, forceTcp, audioInFullScreen)

    companion object {
        val TOUR_CHOICES = intArrayOf(0, 10, 20, 30, 60, 120)

        private const val KEY_QUALITY = "quality"
        private const val KEY_FORCE_TCP = "force_tcp"
        private const val KEY_SCALE = "scale"
        private const val KEY_SHOW_NAMES = "show_names"
        private const val KEY_AUDIO = "audio_full_screen"
        private const val KEY_TOUR = "page_tour_seconds"
        private const val KEY_BOOT = "start_on_boot"
        private const val KEY_LAYOUT = "layout"
        private const val KEY_PAGE = "page"
        private const val KEY_LIVE_GROUPS = "live_groups"
    }
}
