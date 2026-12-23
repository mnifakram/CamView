package com.camviewtv.model

import java.util.UUID

/**
 * A configured camera (or one channel of an NVR).
 *
 * For a brand preset the stream URLs are derived from [host], [port] and [channel].
 * [customMainUrl] / [customSubUrl] override the preset when set, and are the only source for
 * [Brand.CUSTOM]. Custom URLs are stored without credentials; [username] and [password] are
 * injected when the URL is played.
 */
data class Camera(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val brand: Brand,
    val host: String = "",
    val port: Int = RtspUrl.DEFAULT_PORT,
    val username: String = "",
    val password: String = "",
    val channel: Int = 1,
    val customMainUrl: String = "",
    val customSubUrl: String = "",
    /** Id of the [CameraGroup] this camera belongs to, or null when it is in no group. */
    val groupId: String? = null,
    /** Left out of the live view (still saved, and shown again on request). */
    val hiddenFromLive: Boolean = false,
) {
    /** Playable URL with credentials, or null if this stream is not configured. */
    fun streamUrl(kind: StreamKind): String? {
        val custom = if (kind == StreamKind.MAIN) customMainUrl else customSubUrl
        if (custom.isNotBlank()) return RtspUrl.withCredentials(custom.trim(), username, password)
        val path = brand.streamPath(kind, channel) ?: return null
        if (host.isBlank()) return null
        return RtspUrl.build(host.trim(), port, path, username, password)
    }

    fun hasStream(kind: StreamKind): Boolean = streamUrl(kind) != null

    /**
     * The stream to actually play when [preferred] is wanted: falls back to the other stream when
     * only one is configured (custom cameras often have a single URL).
     */
    fun resolveStream(preferred: StreamKind): StreamKind? {
        if (hasStream(preferred)) return preferred
        val other = if (preferred == StreamKind.MAIN) StreamKind.SUB else StreamKind.MAIN
        return if (hasStream(other)) other else null
    }

    /**
     * A new camera on the next channel of the same device, with the same login, for adding the
     * cameras of an NVR one after another. Null when the stream does not depend on the channel
     * (custom URLs) or this is already the last channel.
     */
    fun forNextChannel(name: String): Camera? {
        val usesChannel = brand != Brand.CUSTOM && customMainUrl.isBlank() && customSubUrl.isBlank()
        if (!usesChannel || channel >= MAX_CHANNEL) return null
        return copy(id = UUID.randomUUID().toString(), name = name, channel = channel + 1)
    }

    companion object {
        const val MIN_CHANNEL = 1
        const val MAX_CHANNEL = 64
    }
}
