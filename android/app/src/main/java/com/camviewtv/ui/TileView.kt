package com.camviewtv.ui

import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.camviewtv.R
import com.camviewtv.data.ScaleMode
import com.camviewtv.model.Camera
import com.camviewtv.model.StreamKind
import com.camviewtv.player.CameraPlayer
import com.camviewtv.player.StreamFailure
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * One camera tile: the video surface plus name, HD/SD badge and connection status.
 *
 * A [SurfaceView] is used rather than a TextureView because it is composited by the display
 * hardware without an extra GPU copy, which matters when sixteen videos play at once.
 */
class TileView(context: Context) : FrameLayout(context), CameraPlayer.Listener {

    val surfaceView = SurfaceView(context)

    /** Covers the surface until the attached player renders, so a stale frame is never shown. */
    private val shutter = View(context).apply { setBackgroundColor(Color.BLACK) }
    private val nameLabel = overlayText(Gravity.START or Gravity.BOTTOM)
    private val badge = overlayText(Gravity.END or Gravity.TOP)
    private val statusText = TextView(context).apply {
        gravity = Gravity.CENTER
        setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        setPadding(dp(8), dp(8), dp(8), dp(8))
    }

    var scaleMode: ScaleMode = ScaleMode.FIT
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    var player: CameraPlayer? = null
        private set

    /** Draw the focus frame; off in full screen, where the frame would only hide the picture's edge. */
    var showFocusFrame: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                foreground = if (value) ContextCompat.getDrawable(context, R.drawable.tile_frame) else null
            }
        }

    private var longPressHandled = false
    private var videoAspect = 0f

    /** True once the current player has drawn a frame into the surface. */
    private var hasPicture = false
    private var textSizedForHeight = -1
    private var showName = true
    private var label = ""

    private val countdown = object : Runnable {
        override fun run() {
            renderStatus()
            val status = player?.status
            if (status is CameraPlayer.Status.Retrying) postDelayed(this, 1_000)
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
        isFocusable = true
        isClickable = true
        foreground = ContextCompat.getDrawable(context, R.drawable.tile_frame)
        addView(surfaceView)
        addView(shutter, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(statusText, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(nameLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.BOTTOM))
        addView(badge, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.TOP))
        showEmpty()
    }

    /** Shows [camera] in this tile; [number] is its 1-based channel position. */
    fun bind(camera: Camera?, number: Int, showName: Boolean) {
        this.showName = showName
        label = if (camera == null) "" else context.getString(R.string.tile_label, number, camera.name)
        nameLabel.text = label
        nameLabel.visibility = if (showName && camera != null) VISIBLE else GONE
        contentDescription = label
        if (camera == null) showEmpty()
    }

    /** Connects this tile to [newPlayer] (or to nothing), handing over the video surface. */
    fun attachPlayer(newPlayer: CameraPlayer?) {
        val old = player
        if (old === newPlayer) return
        if (old != null) {
            old.detach(surfaceView)
            // The player may already have been handed to another tile; leave that tile's listener alone.
            if (old.listener === this) old.listener = null
        }
        player = newPlayer
        videoAspect = 0f
        hasPicture = false
        if (newPlayer == null) {
            showEmpty()
            return
        }
        surfaceView.visibility = VISIBLE
        newPlayer.attach(surfaceView)
        newPlayer.listener = this
    }

    override fun onStatusChanged(player: CameraPlayer, status: CameraPlayer.Status) {
        if (player !== this.player) return
        removeCallbacks(countdown)
        if (status == CameraPlayer.Status.Playing) hasPicture = true
        renderStatus()
        renderBadge()
        if (status is CameraPlayer.Status.Retrying) postDelayed(countdown, 1_000)
    }

    override fun onVideoSizeChanged(player: CameraPlayer, width: Int, height: Int, pixelRatio: Float) {
        if (player !== this.player) return
        videoAspect = width * pixelRatio / height
        requestLayout()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val width = right - left
        val height = bottom - top
        if (width <= 0 || height <= 0) return
        var surfaceWidth = width
        var surfaceHeight = height
        if (scaleMode == ScaleMode.FIT && videoAspect > 0f) {
            val tileAspect = width.toFloat() / height
            if (videoAspect > tileAspect) {
                surfaceHeight = (width / videoAspect).roundToInt()
            } else {
                surfaceWidth = (height * videoAspect).roundToInt()
            }
        }
        val x = (width - surfaceWidth) / 2
        val y = (height - surfaceHeight) / 2
        surfaceView.layout(x, y, x + surfaceWidth, y + surfaceHeight)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Text is sized before the children are measured, so the labels are measured at their final size.
        val height = MeasureSpec.getSize(heightMeasureSpec)
        if (height != textSizedForHeight) {
            textSizedForHeight = height
            // Scale text with the tile so a 4x4 grid stays readable and a full-screen tile not oversized.
            val labelPx = (height * 0.05f).coerceIn(sp(12f), sp(20f))
            nameLabel.setTextSize(TypedValue.COMPLEX_UNIT_PX, labelPx)
            badge.setTextSize(TypedValue.COMPLEX_UNIT_PX, labelPx * 0.85f)
            statusText.setTextSize(TypedValue.COMPLEX_UNIT_PX, (height * 0.06f).coerceIn(sp(13f), sp(24f)))
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /**
     * Holding OK on a TV remote produces auto-repeated key-downs (or one flagged as long press).
     * Treat that as a long click too, in addition to the framework's own timer, so tile options
     * open reliably on every remote.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (isOkKey(keyCode)) {
            if (event.repeatCount == 0 && !event.isLongPress) {
                longPressHandled = false
            } else {
                if (!longPressHandled) {
                    longPressHandled = true
                    cancelLongPress()
                    performLongClick()
                }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (isOkKey(keyCode) && longPressHandled) {
            // The long press was handled: this release must not also count as a click.
            longPressHandled = false
            isPressed = false
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun isOkKey(keyCode: Int) =
        keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER

    override fun onDetachedFromWindow() {
        removeCallbacks(countdown)
        super.onDetachedFromWindow()
    }

    private fun showEmpty() {
        removeCallbacks(countdown)
        surfaceView.visibility = INVISIBLE
        hasPicture = false
        statusText.visibility = GONE
        renderShutter()
        badge.visibility = GONE
    }

    private fun renderStatus() {
        val status = player?.status
        val text = when (status) {
            null, CameraPlayer.Status.Playing -> null
            // While reconnecting, keep explaining the last failure rather than flicker to "Connecting…".
            CameraPlayer.Status.Connecting -> when (val failure = player?.lastFailure) {
                null -> context.getString(R.string.status_connecting)
                else -> if (failure.kind == StreamFailure.Kind.EMPTY_CHANNEL) failureText(failure)
                else context.getString(R.string.status_reconnecting, failureText(failure))
            }
            CameraPlayer.Status.Buffering -> null
            is CameraPlayer.Status.Retrying -> {
                val seconds = max(0L, (status.retryAtMs - SystemClock.elapsedRealtime() + 999) / 1000).toInt()
                val template = if (status.failure.kind == StreamFailure.Kind.EMPTY_CHANNEL) R.string.status_checking_again else R.string.status_retrying
                context.getString(template, failureText(status.failure), seconds)
            }
            is CameraPlayer.Status.Stopped -> context.getString(R.string.status_stopped, failureText(status.failure))
        }
        statusText.text = text
        statusText.visibility = if (text == null) GONE else VISIBLE
        renderShutter()
    }

    /**
     * Black until the first picture, so a new camera never shows a stale frame. After that the last
     * picture stays visible through reconnects (no flashing), dimmed while a status is shown so the
     * text is readable and the frozen picture is not mistaken for live video.
     */
    private fun renderShutter() {
        val statusShown = statusText.isVisible
        when {
            player == null || !hasPicture -> {
                shutter.alpha = 1f
                shutter.visibility = VISIBLE
            }
            statusShown -> {
                shutter.alpha = FROZEN_PICTURE_DIM
                shutter.visibility = VISIBLE
            }
            else -> shutter.visibility = GONE
        }
    }

    private fun renderBadge() {
        val current = player
        val showing = current?.status == CameraPlayer.Status.Playing || current?.status == CameraPlayer.Status.Buffering
        if (current == null || !showing) {
            badge.visibility = GONE
            return
        }
        val hd = current.activeStream == StreamKind.MAIN
        badge.text = context.getString(if (hd) R.string.badge_hd else R.string.badge_sd)
        badge.background.setTint(ContextCompat.getColor(context, if (hd) R.color.badge_hd else R.color.badge_sd))
        badge.visibility = if (showName) VISIBLE else GONE
    }

    private fun failureText(failure: StreamFailure): String {
        val res = when (failure.kind) {
            StreamFailure.Kind.DECODER -> R.string.failure_decoder
            StreamFailure.Kind.AUTH -> R.string.failure_auth
            StreamFailure.Kind.NOT_FOUND -> R.string.failure_not_found
            StreamFailure.Kind.BUSY -> R.string.failure_busy
            StreamFailure.Kind.UNKNOWN_HOST -> R.string.failure_unknown_host
            StreamFailure.Kind.UNREACHABLE -> R.string.failure_unreachable
            StreamFailure.Kind.NO_VIDEO -> R.string.failure_no_video
            StreamFailure.Kind.SLOW -> R.string.failure_slow
            StreamFailure.Kind.EMPTY_CHANNEL -> R.string.failure_empty_channel
            StreamFailure.Kind.STALLED -> R.string.failure_stalled
            StreamFailure.Kind.ENDED -> R.string.failure_ended
            StreamFailure.Kind.NOT_CONFIGURED -> R.string.failure_not_configured
            StreamFailure.Kind.OTHER -> {
                val code = failure.rtspStatus ?: return context.getString(R.string.failure_other)
                return context.getString(R.string.failure_other_code, code)
            }
        }
        return context.getString(res)
    }

    private fun overlayText(gravity: Int) = TextView(context).apply {
        this.gravity = gravity
        setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        background = ContextCompat.getDrawable(context, R.drawable.label_background)?.mutate()
        setPadding(dp(6), dp(2), dp(6), dp(2))
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    override fun onViewAdded(child: View?) {
        super.onViewAdded(child)
        if (child === nameLabel || child === badge) {
            (child.layoutParams as LayoutParams).setMargins(dp(6), dp(6), dp(6), dp(6))
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    private companion object {
        /** Opacity of the black layer over a frozen picture while a status message is shown. */
        const val FROZEN_PICTURE_DIM = 0.6f
    }
}
