package com.camviewtv.player

import androidx.annotation.StringRes
import com.camviewtv.R
import com.camviewtv.model.StreamKind

/**
 * The user-facing trade-off between smoothness, resource use and picture quality.
 *
 * Decoding is by far the most expensive thing the app does, so the main lever is which of the
 * camera's two streams is decoded: the sub stream (typically 640x360) costs a fraction of the
 * main stream (1080p to 4K). The buffer sizes trade latency against tolerance to network jitter.
 */
enum class QualityMode(
    val id: String,
    @StringRes val labelRes: Int,
    @StringRes val descriptionRes: Int,
    /** Playback starts once this much video is buffered. */
    val startBufferMs: Int,
    /** Buffer the player tries to keep; it speeds up slightly when it falls further behind live. */
    val targetLatencyMs: Int,
) {
    FLUENT(
        id = "fluent",
        labelRes = R.string.quality_fluent,
        descriptionRes = R.string.quality_fluent_description,
        startBufferMs = 150,
        targetLatencyMs = 600,
    ),
    BALANCED(
        id = "balanced",
        labelRes = R.string.quality_balanced,
        descriptionRes = R.string.quality_balanced_description,
        startBufferMs = 300,
        targetLatencyMs = 1_000,
    ),
    CLEAR(
        id = "clear",
        labelRes = R.string.quality_clear,
        descriptionRes = R.string.quality_clear_description,
        startBufferMs = 600,
        targetLatencyMs = 1_800,
    );

    /** Which stream to request for a tile, given how many tiles share the screen. */
    fun preferredStream(tilesOnScreen: Int): StreamKind = when (this) {
        FLUENT -> StreamKind.SUB
        BALANCED -> if (tilesOnScreen <= 1) StreamKind.MAIN else StreamKind.SUB
        CLEAR -> StreamKind.MAIN
    }

    companion object {
        fun fromId(id: String?): QualityMode = entries.firstOrNull { it.id == id } ?: BALANCED
    }
}
