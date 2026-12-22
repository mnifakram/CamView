package com.camviewtv.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import com.camviewtv.data.PlaybackSettings
import com.camviewtv.model.Brand
import com.camviewtv.model.Camera
import com.camviewtv.model.StreamKind

/**
 * Plays one camera stream for as long as it is on screen, and keeps it alive on its own:
 * reconnects with back-off after errors, restarts stalled streams, stays close to live (see
 * [keepCloseToLive]), and drops to the sub stream when the TV cannot decode the main one
 * (TV chips usually have only a handful of hardware decoders).
 *
 * Must be used from the main thread.
 */
@OptIn(UnstableApi::class)
class CameraPlayer(
    private val context: Context,
    val camera: Camera,
    requestedStream: StreamKind,
    private val settings: PlaybackSettings,
    private val withAudio: Boolean,
) {

    sealed interface Status {
        data object Connecting : Status
        data object Playing : Status
        data object Buffering : Status
        data class Retrying(val failure: StreamFailure, val retryAtMs: Long) : Status

        /** Not retried automatically (for example wrong password, to avoid locking the account). */
        data class Stopped(val failure: StreamFailure) : Status
    }

    interface Listener {
        fun onStatusChanged(player: CameraPlayer, status: Status)
        fun onVideoSizeChanged(player: CameraPlayer, width: Int, height: Int, pixelRatio: Float)
    }

    /** The stream being played; can become [StreamKind.SUB] after a decoder fallback. */
    var activeStream: StreamKind = requestedStream
        private set

    /** True when [activeStream] was lowered from what was requested. */
    val isDegraded: Boolean get() = activeStream != requestedStreamKind

    private val requestedStreamKind = requestedStream

    var status: Status = Status.Connecting
        private set(value) {
            field = value
            listener?.onStatusChanged(this, value)
        }

    /**
     * Why the stream last failed, kept while reconnecting so the tile can keep explaining it
     * instead of flickering to "Connecting…". Cleared once a picture arrives.
     */
    var lastFailure: StreamFailure? = null
        private set

    var listener: Listener? = null
        set(value) {
            field = value
            value?.onStatusChanged(this, status)
            if (videoWidth > 0) value?.onVideoSizeChanged(this, videoWidth, videoHeight, pixelRatio)
        }

    private val handler = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var surfaceView: SurfaceView? = null
    private var started = false
    private var released = false
    private var failures = 0
    private var hasEverPlayed = false
    private var mediaArrived = false
    private var nextResyncAllowedAtMs = 0L

    private var videoWidth = 0
    private var videoHeight = 0
    private var pixelRatio = 1f

    private var bufferingSinceMs = 0L
    private var lastPositionMs = -1L
    private var positionStuckSinceMs = 0L
    private var speed = 1f

    private val reconnectRunnable = Runnable { connect() }
    private val watchdogRunnable = object : Runnable {
        override fun run() {
            watchdog()
            handler.postDelayed(this, WATCHDOG_INTERVAL_MS)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    bufferingSinceMs = SystemClock.elapsedRealtime()
                    if (status == Status.Playing) status = Status.Buffering
                }
                Player.STATE_READY -> {
                    bufferingSinceMs = 0
                    if (status == Status.Buffering) status = Status.Playing
                }
                // A live camera stream never ends on its own: the camera or NVR closed the session.
                Player.STATE_ENDED -> scheduleRetry(StreamFailure(StreamFailure.Kind.ENDED))
                Player.STATE_IDLE -> Unit
            }
        }

        override fun onRenderedFirstFrame() {
            failures = 0
            hasEverPlayed = true
            lastFailure = null
            status = Status.Playing
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width <= 0 || videoSize.height <= 0) return
            videoWidth = videoSize.width
            videoHeight = videoSize.height
            pixelRatio = videoSize.pixelWidthHeightRatio
            listener?.onVideoSizeChanged(this@CameraPlayer, videoWidth, videoHeight, pixelRatio)
        }

        override fun onPlayerError(error: PlaybackException) = handleError(error)
    }

    fun start() {
        check(!released) { "Player was released" }
        if (started) return
        started = true
        connect()
        handler.postDelayed(watchdogRunnable, WATCHDOG_INTERVAL_MS)
    }

    fun attach(view: SurfaceView) {
        if (surfaceView === view) return
        surfaceView?.let { player?.clearVideoSurfaceView(it) }
        surfaceView = view
        player?.setVideoSurfaceView(view)
    }

    fun detach(view: SurfaceView) {
        if (surfaceView !== view) return
        player?.clearVideoSurfaceView(view)
        surfaceView = null
    }

    /** Retries immediately, also after a [Status.Stopped] error. */
    fun reconnectNow() {
        if (released) return
        failures = 0
        connect()
    }

    fun release() {
        if (released) return
        released = true
        handler.removeCallbacksAndMessages(null)
        listener = null
        releaseExoPlayer()
        surfaceView = null
    }

    /**
     * Ends the current session. The ExoPlayer is released rather than stopped: stopping tears the
     * RTSP session down while its playback thread keeps running, and Media3 crashes that thread
     * (taking the app with it) when a slow camera's reply to an earlier PLAY arrives afterwards.
     * Releasing also ends the thread, so such a late reply is dropped.
     *
     * The surface is detached first: that call waits until the old decoder has let go of it,
     * whereas release gives up waiting after a short timeout on a busy TV, and the next session's
     * decoder then fails to attach to a surface that is still in use.
     */
    private fun releaseExoPlayer() {
        val exo = player ?: return
        player = null
        exo.removeListener(playerListener)
        surfaceView?.let(exo::clearVideoSurfaceView)
        exo.release()
    }

    private fun createExoPlayer(): ExoPlayer {
        val quality = settings.quality
        val startBuffer = quality.startBufferMs
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ MIN_BUFFER_MS,
                /* maxBufferMs = */ MAX_BUFFER_MS,
                /* bufferForPlaybackMs = */ startBuffer,
                /* bufferForPlaybackAfterRebufferMs = */ startBuffer * 2,
            )
            // Caps memory per tile; a 16-camera grid must stay well within a TV's RAM.
            .setTargetBufferBytes(if (activeStream == StreamKind.MAIN) MAIN_BUFFER_BYTES else SUB_BUFFER_BYTES)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        val renderers = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
        return ExoPlayer.Builder(context, renderers)
            .setLoadControl(loadControl)
            .build()
            .apply {
                // Disabled tracks are not even set up over RTSP, which saves bandwidth and decoders.
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !withAudio)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_METADATA, true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_IMAGE, true)
                    .build()
                volume = if (withAudio) 1f else 0f
                // Never let a camera stream switch the TV's display refresh rate.
                videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
                playWhenReady = true
            }
    }

    /** Starts a new session on a fresh ExoPlayer (see [releaseExoPlayer] for why it is not reused). */
    private fun connect() {
        handler.removeCallbacks(reconnectRunnable)
        releaseExoPlayer()
        val url = camera.streamUrl(activeStream)
        if (url == null) {
            status = Status.Stopped(StreamFailure(StreamFailure.Kind.NOT_CONFIGURED))
            return
        }
        speed = 1f
        val exo = createExoPlayer().also {
            it.addListener(playerListener)
            surfaceView?.let(it::setVideoSurfaceView)
            player = it
        }
        status = Status.Connecting
        mediaArrived = false
        resetWatchdog()
        val source = RtspMediaSource.Factory()
            .setForceUseRtpTcp(settings.forceTcp)
            .setTimeoutMs(RTSP_TIMEOUT_MS)
            .setUserAgent(USER_AGENT)
            .setSocketFactory(socketFactory)
            .createMediaSource(MediaItem.fromUri(url))
        exo.setMediaSource(source)
        exo.prepare()
    }

    private fun handleError(error: PlaybackException) {
        val failure = StreamFailure.classify(error)
        Log.w(TAG, "${camera.name} ($activeStream): $failure", error)
        if (failure.kind == StreamFailure.Kind.DECODER && activeStream == StreamKind.MAIN && camera.hasStream(StreamKind.SUB)) {
            // The new player's memory budget follows the stream (see createExoPlayer).
            Log.i(TAG, "${camera.name}: main stream cannot be decoded, falling back to sub stream")
            activeStream = StreamKind.SUB
            connect()
            return
        }
        if (failure.kind == StreamFailure.Kind.AUTH) {
            releaseExoPlayer()
            status = Status.Stopped(failure)
            return
        }
        scheduleRetry(failure)
    }

    private fun scheduleRetry(failure: StreamFailure) {
        if (released) return
        releaseExoPlayer()
        // A wrong path or an empty NVR channel will not fix itself quickly; do not hammer the camera.
        val slow = failure.kind == StreamFailure.Kind.NOT_FOUND || failure.kind == StreamFailure.Kind.EMPTY_CHANNEL
        val delay = if (slow) RETRY_DELAYS_MS.last() else RETRY_DELAYS_MS[failures.coerceAtMost(RETRY_DELAYS_MS.size - 1)]
        failures++
        lastFailure = failure
        status = Status.Retrying(failure, SystemClock.elapsedRealtime() + delay)
        handler.removeCallbacks(reconnectRunnable)
        handler.postDelayed(reconnectRunnable, delay)
    }

    private fun resetWatchdog() {
        bufferingSinceMs = SystemClock.elapsedRealtime()
        lastPositionMs = -1
        positionStuckSinceMs = 0
    }

    private fun watchdog() {
        val exo = player ?: return
        if (status is Status.Retrying || status is Status.Stopped) return
        val now = SystemClock.elapsedRealtime()
        val backlog = backlogMs(exo)
        if (backlog == null) {
            // The camera sent nothing for the RTSP timeout, so Media3 ended the stream. Reconnect
            // now rather than play out a stale buffer and wait for the stall timeout.
            scheduleRetry(StreamFailure(noPictureKind()))
            return
        }
        if (exo.bufferedPosition > 0) mediaArrived = true
        when (exo.playbackState) {
            Player.STATE_BUFFERING -> {
                if (bufferingSinceMs > 0 && now - bufferingSinceMs > STALL_TIMEOUT_MS) {
                    scheduleRetry(StreamFailure(noPictureKind()))
                } else if (backlog > settings.quality.targetLatencyMs + RESYNC_BEHIND_MS) {
                    // Waiting with a long backlog: the TV is decoding slower than the camera sends.
                    resyncToLive(backlog)
                }
            }
            Player.STATE_READY -> {
                val position = exo.currentPosition
                if (position != lastPositionMs) {
                    lastPositionMs = position
                    positionStuckSinceMs = now
                } else if (now - positionStuckSinceMs > STALL_TIMEOUT_MS) {
                    scheduleRetry(StreamFailure(StreamFailure.Kind.STALLED))
                    return
                }
                keepCloseToLive(backlog)
            }
            else -> Unit
        }
    }

    private fun noPictureKind(): StreamFailure.Kind = StreamFailure.noPicture(
        wasPlaying = status != Status.Connecting,
        hasEverPlayed = hasEverPlayed,
        isNvrChannel = camera.brand != Brand.CUSTOM,
        mediaArrived = mediaArrived,
    )

    /**
     * How far behind live the picture is: received video not yet shown. A camera keeps sending
     * whether or not the TV keeps up, so this is the backlog to drain.
     *
     * Null once the camera stopped sending: Media3 then ends the live stream and reports its
     * buffered position as unknown ([ExoPlayer.getTotalBufferedDuration] overflows in that case,
     * so it is not used).
     */
    private fun backlogMs(exo: ExoPlayer): Long? {
        val buffered = exo.bufferedPosition
        if (buffered == C.TIME_UNSET) return null
        return (buffered - exo.currentPosition).coerceAtLeast(0)
    }

    /**
     * Keeps the picture close to real time, given the [backlog] from [backlogMs].
     * A small backlog (after a network hiccup) is drained by playing slightly faster, which is
     * barely visible. A large one means the TV is decoding slower than real time; playing faster
     * would only make that worse, so the stream is restarted at live (see [resyncToLive]).
     */
    private fun keepCloseToLive(backlog: Long) {
        val target = settings.quality.targetLatencyMs
        when {
            backlog > target + RESYNC_BEHIND_MS -> resyncToLive(backlog)
            backlog > target + CATCH_UP_START_MS -> setSpeed(CATCH_UP_SPEED)
            backlog <= target -> setSpeed(1f)
        }
    }

    /**
     * Drops a large backlog by starting a new session, which begins at live.
     *
     * Seeking is deliberately not used: when a seek cannot be served from the buffer, Media3 asks
     * the camera to PAUSE and PLAY again, which Dahua NVRs refuse and which crashes Media3's RTSP
     * client when a slow NVR answers late. Rate-limited per camera so a TV that cannot keep up
     * does not flood the NVR with new sessions.
     */
    private fun resyncToLive(backlog: Long) {
        val now = SystemClock.elapsedRealtime()
        if (now < nextResyncAllowedAtMs) return
        nextResyncAllowedAtMs = now + RESYNC_MIN_INTERVAL_MS
        Log.d(TAG, "${camera.name}: $backlog ms behind live, reconnecting at live")
        connect()
    }

    private fun setSpeed(newSpeed: Float) {
        if (newSpeed == speed) return
        speed = newSpeed
        player?.playbackParameters = PlaybackParameters(newSpeed)
    }

    private companion object {
        const val TAG = "CameraPlayer"
        const val USER_AGENT = "CamViewTV"
        const val RTSP_TIMEOUT_MS = 10_000L
        const val CONNECT_TIMEOUT_MS = 5_000
        val socketFactory = CameraSocketFactory(CONNECT_TIMEOUT_MS)
        const val MIN_BUFFER_MS = 2_000
        const val MAX_BUFFER_MS = 8_000
        const val MAIN_BUFFER_BYTES = 12 * 1024 * 1024
        const val SUB_BUFFER_BYTES = 3 * 1024 * 1024
        const val WATCHDOG_INTERVAL_MS = 1_000L
        const val STALL_TIMEOUT_MS = 15_000L
        const val CATCH_UP_START_MS = 700
        const val CATCH_UP_SPEED = 1.1f
        // A last resort for a TV that cannot decode in real time: new sessions are not free for
        // the NVR (a burst of them makes Reolink NVRs refuse connections), so they stay rare.
        const val RESYNC_BEHIND_MS = 8_000
        const val RESYNC_MIN_INTERVAL_MS = 180_000L
        val RETRY_DELAYS_MS = longArrayOf(2_000, 4_000, 8_000, 15_000, 30_000)
    }
}
