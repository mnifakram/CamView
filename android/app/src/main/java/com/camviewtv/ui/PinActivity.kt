package com.camviewtv.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import com.camviewtv.R
import com.camviewtv.security.AppLock
import com.camviewtv.security.PinCheck
import com.camviewtv.security.PinPolicy
import com.camviewtv.security.PinStore

/**
 * Enters a PIN with the remote: to unlock the app, or to set, change or remove the PIN.
 *
 * Digits come from the remote's number keys or the on-screen keypad (arrows and OK). Back deletes
 * the last digit; with nothing entered it leaves (closing the app when it is locked). When
 * unlocking, the PIN is checked as soon as its last digit is entered.
 */
class PinActivity : ComponentActivity(), AppLock.Exempt {

    enum class Mode { UNLOCK, SET, CHANGE, REMOVE }

    private enum class Step { CURRENT, NEW, CONFIRM }

    private lateinit var store: PinStore
    private lateinit var mode: Mode
    private lateinit var step: Step

    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var dots: TextView
    private lateinit var message: TextView

    private val entered = StringBuilder()
    private var newPin = ""

    /** The message currently shows the wait countdown, to be cleared once the wait is over. */
    private var showingWait = false

    private val handler = Handler(Looper.getMainLooper())
    private val waitTicker = object : Runnable {
        override fun run() = showWaitIfNeeded()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pin)
        store = PinStore(this)
        mode = intent.getStringExtra(EXTRA_MODE)?.let { name -> Mode.entries.firstOrNull { it.name == name } } ?: Mode.UNLOCK
        // Nothing to check against (the PIN was removed meanwhile): changing it becomes setting it.
        if (!store.isPinSet && mode == Mode.CHANGE) mode = Mode.SET
        if (!store.isPinSet && mode != Mode.SET) {
            finishWith(Activity.RESULT_OK)
            return
        }

        title = findViewById(R.id.title)
        subtitle = findViewById(R.id.subtitle)
        dots = findViewById(R.id.dots)
        message = findViewById(R.id.message)
        findViewById<TextView>(R.id.footer).setText(if (mode == Mode.UNLOCK) R.string.pin_footer_unlock else R.string.pin_footer_set)
        buildKeypad(findViewById(R.id.keypad))

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (entered.isNotEmpty()) deleteDigit() else leave()
            }
        })

        showStep(if (mode == Mode.SET) Step.NEW else Step.CURRENT)
    }

    override fun onStart() {
        super.onStart()
        showWaitIfNeeded()
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(waitTicker)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val digit = when (keyCode) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> keyCode - KeyEvent.KEYCODE_0
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> keyCode - KeyEvent.KEYCODE_NUMPAD_0
            else -> -1
        }
        if (digit >= 0) {
            addDigit('0' + digit)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_CLEAR) {
            deleteDigit()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun buildKeypad(keypad: LinearLayout) {
        val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf(KEY_DELETE, "0", KEY_OK))
        val size = resources.getDimensionPixelSize(R.dimen.pin_key_size)
        val height = resources.getDimensionPixelSize(R.dimen.pin_key_height)
        val gap = resources.getDimensionPixelSize(R.dimen.pin_key_gap)
        var first: View? = null
        for (keys in rows) {
            // Not baseline-aligned: the word keys use smaller text and would otherwise sit lower.
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
            }
            for (key in keys) {
                val button = TextView(this, null, 0, R.style.PinKey)
                when (key) {
                    KEY_DELETE -> {
                        button.setText(R.string.pin_key_delete)
                        button.textSize = ACTION_KEY_TEXT_SP
                        button.setOnClickListener { deleteDigit() }
                    }
                    KEY_OK -> {
                        button.setText(R.string.pin_key_ok)
                        button.textSize = ACTION_KEY_TEXT_SP
                        button.setOnClickListener { submit(explicit = true) }
                    }
                    else -> {
                        button.text = key
                        button.setOnClickListener { addDigit(key[0]) }
                    }
                }
                row.addView(button, LinearLayout.LayoutParams(size, height).apply { setMargins(gap, gap, gap, gap) })
                if (first == null) first = button
            }
            keypad.addView(row)
        }
        first?.requestFocus()
    }

    private fun showStep(next: Step) {
        step = next
        entered.clear()
        when (next) {
            Step.CURRENT -> {
                title.setText(if (mode == Mode.UNLOCK) R.string.pin_locked_title else R.string.pin_current_title)
                subtitle.text = if (mode == Mode.UNLOCK) getString(R.string.pin_locked_subtitle) else null
            }
            Step.NEW -> {
                title.setText(R.string.pin_new_title)
                subtitle.setText(R.string.pin_new_subtitle)
            }
            Step.CONFIRM -> {
                title.setText(R.string.pin_confirm_title)
                subtitle.setText(R.string.pin_confirm_subtitle)
            }
        }
        subtitle.visibility = if (subtitle.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        updateDots()
    }

    private val expectedLength: Int?
        get() = when (step) {
            Step.CURRENT -> store.pinLength
            Step.CONFIRM -> newPin.length
            Step.NEW -> null
        }

    private fun addDigit(digit: Char) {
        if (waiting() || entered.length >= (expectedLength ?: PinPolicy.MAX_LENGTH)) return
        entered.append(digit)
        if (message.text.isNotEmpty() && !waiting()) message.text = null
        updateDots()
        if (entered.length == expectedLength) submit(explicit = false)
    }

    private fun deleteDigit() {
        if (entered.isEmpty()) return
        entered.setLength(entered.length - 1)
        updateDots()
    }

    private fun submit(explicit: Boolean) {
        if (waiting()) return
        val pin = entered.toString()
        when (step) {
            Step.CURRENT -> checkCurrent(pin, explicit)
            Step.NEW -> {
                if (!PinPolicy.isValid(pin)) {
                    message.setText(R.string.pin_too_short)
                    return
                }
                newPin = pin
                showStep(Step.CONFIRM)
            }
            Step.CONFIRM -> {
                if (pin.length < newPin.length) return
                if (pin != newPin) {
                    newPin = ""
                    showStep(Step.NEW)
                    message.setText(R.string.pin_mismatch)
                    return
                }
                store.setPin(pin)
                AppLock.unlock()
                toast(if (mode == Mode.CHANGE) R.string.pin_changed else R.string.pin_set_done)
                finishWith(Activity.RESULT_OK)
            }
        }
    }

    private fun checkCurrent(pin: String, explicit: Boolean) {
        // OK with a partial PIN is not counted as a wrong attempt.
        if (pin.length < store.pinLength) {
            if (explicit && pin.isNotEmpty()) message.text = resources.getQuantityString(R.plurals.pin_progress_known, store.pinLength, pin.length, store.pinLength)
            return
        }
        when (val result = store.check(pin)) {
            PinCheck.Correct -> onCurrentPinCorrect()
            is PinCheck.Wrong -> {
                showStep(Step.CURRENT)
                message.text = when {
                    result.waitMillis > 0 -> waitText(result.waitMillis)
                    result.attemptsBeforeWait == 0 -> getString(R.string.pin_wrong_last_free)
                    result.attemptsBeforeWait <= WARN_BELOW_ATTEMPTS ->
                        resources.getQuantityString(R.plurals.pin_wrong_attempts_left, result.attemptsBeforeWait, result.attemptsBeforeWait)
                    else -> getString(R.string.pin_wrong)
                }
                showWaitIfNeeded()
            }
            is PinCheck.MustWait -> {
                showStep(Step.CURRENT)
                showWaitIfNeeded()
            }
        }
    }

    private fun onCurrentPinCorrect() {
        when (mode) {
            Mode.UNLOCK -> {
                AppLock.unlock()
                finishWith(Activity.RESULT_OK)
            }
            Mode.CHANGE -> showStep(Step.NEW)
            Mode.REMOVE -> {
                store.clearPin()
                toast(R.string.pin_removed)
                finishWith(Activity.RESULT_OK)
            }
            Mode.SET -> showStep(Step.NEW)
        }
    }

    private fun waiting() = step == Step.CURRENT && store.remainingWait() > 0

    /** Shows the time left before another try, ticking every second, or clears it once it has passed. */
    private fun showWaitIfNeeded() {
        handler.removeCallbacks(waitTicker)
        if (step != Step.CURRENT) return
        val remaining = store.remainingWait()
        if (remaining > 0) {
            message.text = waitText(remaining)
            showingWait = true
            handler.postDelayed(waitTicker, TICK_MILLIS)
        } else if (showingWait) {
            message.text = null
            showingWait = false
        }
    }

    private fun waitText(millis: Long) =
        getString(R.string.pin_wait, DateUtils.formatElapsedTime((millis + TICK_MILLIS - 1) / TICK_MILLIS))

    private fun updateDots() {
        val length = expectedLength
        val count = entered.length
        dots.text = if (length != null) {
            FILLED.repeat(count) + EMPTY.repeat(length - count)
        } else {
            FILLED.repeat(count) + EMPTY.repeat((PinPolicy.MIN_LENGTH - count).coerceAtLeast(0))
        }
        dots.contentDescription = if (length != null) {
            resources.getQuantityString(R.plurals.pin_progress_known, length, count, length)
        } else {
            resources.getQuantityString(R.plurals.pin_progress_unknown, count, count)
        }
    }

    private fun leave() {
        if (mode == Mode.UNLOCK) {
            // Closing the PIN screen must not reveal what is behind it: close the whole app instead.
            finishAffinity()
        } else {
            finishWith(Activity.RESULT_CANCELED)
        }
    }

    private fun finishWith(result: Int) {
        setResult(result)
        finish()
    }

    private fun toast(textRes: Int) = Toast.makeText(this, textRes, Toast.LENGTH_SHORT).show()

    companion object {
        private const val EXTRA_MODE = "mode"
        private const val KEY_DELETE = "delete"
        private const val KEY_OK = "ok"
        private const val ACTION_KEY_TEXT_SP = 19f
        private const val TICK_MILLIS = 1000L
        private const val WARN_BELOW_ATTEMPTS = 2
        private const val FILLED = "●"
        private const val EMPTY = "○"

        fun intent(context: Context, mode: Mode): Intent =
            Intent(context, PinActivity::class.java).putExtra(EXTRA_MODE, mode.name)
    }
}
