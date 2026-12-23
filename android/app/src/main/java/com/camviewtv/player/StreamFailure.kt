package com.camviewtv.player

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Why a stream is not playing, in terms a viewer can act on. The UI turns [kind] into text.
 *
 * @property rtspStatus the RTSP status code the camera answered with, when there was one.
 */
data class StreamFailure(val kind: Kind, val rtspStatus: Int? = null) {

    enum class Kind {
        /** The TV has no free decoder, or cannot decode this codec/resolution. */
        DECODER,

        /** Wrong username or password. Not retried, so the camera does not lock the account. */
        AUTH,

        /** The camera answered but has no such stream (wrong channel or path). */
        NOT_FOUND,

        /** The camera refuses more viewers. */
        BUSY,

        /** The address does not resolve. */
        UNKNOWN_HOST,

        /** Camera offline, wrong address, or network down. */
        UNREACHABLE,

        /** Connected, but no picture arrived in time. */
        NO_VIDEO,

        /**
         * Video is arriving, but too slowly to show a picture: a weak network link to the camera
         * or NVR, or a TV too busy to decode it.
         */
        SLOW,

        /**
         * An NVR channel that accepts the connection but has never sent a picture: almost always
         * a channel with no camera plugged in. Checked again only occasionally.
         */
        EMPTY_CHANNEL,

        /** The picture stopped updating. */
        STALLED,

        /** The camera or NVR closed the session. */
        ENDED,

        /** The camera has no address configured for this stream. */
        NOT_CONFIGURED,

        OTHER,
    }

    companion object {
        private val DECODER_ERRORS = setOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        )

        @OptIn(UnstableApi::class)
        fun classify(error: PlaybackException): StreamFailure {
            if (error.errorCode in DECODER_ERRORS) return StreamFailure(Kind.DECODER)
            var cause: Throwable? = error.cause
            while (cause != null) {
                when (cause) {
                    is RtspMediaSource.RtspPlaybackException -> return fromRtspMessage(cause.message.orEmpty())
                    is UnknownHostException -> return StreamFailure(Kind.UNKNOWN_HOST)
                    is ConnectException, is NoRouteToHostException, is SocketTimeoutException ->
                        return StreamFailure(Kind.UNREACHABLE)
                }
                cause = cause.cause
            }
            return when (error.errorCode) {
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> StreamFailure(Kind.UNREACHABLE)
                else -> StreamFailure(Kind.OTHER)
            }
        }

        /**
         * Why no picture arrived within the stall timeout.
         *
         * @param wasPlaying the stream had been showing a picture since it last connected
         * @param hasEverPlayed the stream showed a picture at some point since it was started
         * @param isNvrChannel the stream is a brand preset channel, as opposed to a custom URL
         * @param mediaArrived some video was received since the stream last connected
         */
        fun noPicture(wasPlaying: Boolean, hasEverPlayed: Boolean, isNvrChannel: Boolean, mediaArrived: Boolean): Kind = when {
            wasPlaying -> Kind.STALLED
            mediaArrived -> Kind.SLOW
            // An NVR accepts sessions on channels with no camera and then sends nothing at all.
            !hasEverPlayed && isNvrChannel -> Kind.EMPTY_CHANNEL
            else -> Kind.NO_VIDEO
        }

        /** Media3 reports RTSP failures as "<METHOD> <status code>", for example "DESCRIBE 401". */
        fun fromRtspMessage(message: String): StreamFailure {
            val code = message.trim().substringAfterLast(' ').toIntOrNull()
            val kind = when (code) {
                401, 403 -> Kind.AUTH
                404 -> Kind.NOT_FOUND
                453, 503 -> Kind.BUSY
                else -> Kind.OTHER
            }
            return StreamFailure(kind, code)
        }
    }
}
