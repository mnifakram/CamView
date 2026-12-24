package com.camviewtv.ui

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import com.camviewtv.R
import com.camviewtv.model.Brand
import com.camviewtv.model.Camera
import com.camviewtv.model.Nvr
import com.camviewtv.model.RtspUrl
import com.camviewtv.model.StreamKind

/** Brand, address and channel of a camera, without credentials: "Reolink · 192.168.1.10 · channel 3". */
fun Context.cameraAddressDetail(camera: Camera): String {
    val address = when {
        camera.brand == Brand.CUSTOM || camera.customMainUrl.isNotBlank() ->
            camera.streamUrl(StreamKind.MAIN)?.let { RtspUrl.parse(it).url } ?: camera.customSubUrl
        else -> hostAndPort(camera.host, camera.port)
    }
    return if (camera.brand == Brand.CUSTOM) {
        getString(R.string.camera_row_detail, getString(camera.brand.labelRes), address)
    } else {
        getString(R.string.camera_row_channel, getString(camera.brand.labelRes), address, camera.channel)
    }
}

/** Address of an NVR: "192.168.1.10", with the port when it is not the usual one. */
fun nvrAddress(nvr: Nvr): String = hostAndPort(nvr.host, nvr.port)

private fun hostAndPort(host: String, port: Int) = if (port == RtspUrl.DEFAULT_PORT) host else "$host:$port"

/**
 * A camera in a pick list: its name, and a smaller, dimmer line with its address, so cameras with
 * the same name on different NVRs can be told apart.
 */
fun Context.cameraPickerLabel(camera: Camera): CharSequence {
    val label = SpannableStringBuilder(camera.name).append('\n')
    val detailStart = label.length
    label.append(cameraAddressDetail(camera))
    label.setSpan(RelativeSizeSpan(DETAIL_SCALE), detailStart, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    label.setSpan(ForegroundColorSpan(getColor(R.color.text_secondary)), detailStart, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    return label
}

private const val DETAIL_SCALE = 0.75f
