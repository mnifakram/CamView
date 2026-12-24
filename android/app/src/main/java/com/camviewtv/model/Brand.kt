package com.camviewtv.model

import androidx.annotation.StringRes
import com.camviewtv.R
import java.util.Locale

/**
 * Camera vendor presets. Each preset knows the RTSP path of its main (high resolution) and
 * sub (low resolution) stream, so the user only has to type the IP address and credentials.
 *
 * Channel numbers are 1-based, matching what the vendors show in their apps and NVR menus.
 */
enum class Brand(val id: String, @StringRes val labelRes: Int, val shortName: String) {
    /** Reolink cameras, NVRs and Home Hubs: `/Preview_01_main`, `/Preview_01_sub`. */
    REOLINK("reolink", R.string.brand_reolink, "Reolink"),

    /**
     * Dahua and its OEMs (Amcrest, Lorex, ...):
     * `/cam/realmonitor?channel=1&subtype=0|1&unicast=true&proto=Onvif`. The last two parameters
     * select Dahua's standard (ONVIF) RTSP mode; some Dahua NVRs refuse the plain form.
     */
    DAHUA("dahua", R.string.brand_dahua, "Dahua"),

    /** Hikvision and its OEMs: `/Streaming/Channels/101` (main) and `/102` (sub). */
    HIKVISION("hikvision", R.string.brand_hikvision, "Hikvision"),

    /** Anything else: the user types the stream URLs. */
    CUSTOM("custom", R.string.brand_custom, "RTSP");

    /** Path (with query) of the stream, or null when the brand has no preset. */
    fun streamPath(kind: StreamKind, channel: Int): String? = when (this) {
        REOLINK -> {
            val suffix = if (kind == StreamKind.MAIN) "main" else "sub"
            // Locale.ROOT: an Arabic or Persian TV locale would otherwise format non-ASCII digits.
            String.format(Locale.ROOT, "/Preview_%02d_%s", channel, suffix)
        }
        DAHUA -> {
            val subtype = if (kind == StreamKind.MAIN) 0 else 1
            "/cam/realmonitor?channel=$channel&subtype=$subtype&unicast=true&proto=Onvif"
        }
        HIKVISION -> {
            val stream = if (kind == StreamKind.MAIN) 1 else 2
            "/Streaming/Channels/${channel * 100 + stream}"
        }
        CUSTOM -> null
    }

    companion object {
        fun fromId(id: String?): Brand = entries.firstOrNull { it.id == id } ?: CUSTOM
    }
}

/** Which of the camera's two encoder outputs to play. */
enum class StreamKind {
    /** Full resolution stream: sharp, but expensive to decode. */
    MAIN,

    /** Low resolution stream: cheap to decode, ideal for multi-camera grids. */
    SUB,
}
