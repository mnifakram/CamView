package com.camviewtv.security

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.core.content.edit

/** The outcome of entering a PIN. */
sealed interface PinCheck {
    data object Correct : PinCheck

    /** Wrong; [waitMillis] is the wait now imposed (0 if none), [attemptsBeforeWait] what is left before waits start. */
    data class Wrong(val attemptsBeforeWait: Int, val waitMillis: Long) : PinCheck

    /** Not checked: the wait after earlier wrong attempts has not passed. */
    data class MustWait(val remainingMillis: Long) : PinCheck
}

/**
 * The app's PIN, kept as a salted hash in private storage (excluded from backups), plus the count of
 * wrong attempts so the wait survives restarting the app.
 */
class PinStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("app_lock", Context.MODE_PRIVATE)

    val isPinSet: Boolean get() = prefs.contains(KEY_HASH)

    /** Digits in the PIN, so the lock screen can check it as soon as the last one is entered. */
    val pinLength: Int get() = prefs.getInt(KEY_LENGTH, PinPolicy.MIN_LENGTH)

    fun setPin(pin: String) {
        require(PinPolicy.isValid(pin)) { "PIN must be ${PinPolicy.MIN_LENGTH}-${PinPolicy.MAX_LENGTH} digits" }
        val salt = PinHasher.newSalt()
        prefs.edit {
            putString(KEY_HASH, encode(PinHasher.hash(pin, salt)))
            putString(KEY_SALT, encode(salt))
            putInt(KEY_ITERATIONS, PinHasher.ITERATIONS)
            putInt(KEY_LENGTH, pin.length)
            remove(KEY_FAILURES)
            remove(KEY_LOCKED_UNTIL)
        }
    }

    fun clearPin() = prefs.edit { clear() }

    fun remainingWait(nowMillis: Long = System.currentTimeMillis()): Long =
        PinPolicy.remainingWait(nowMillis, prefs.getLong(KEY_LOCKED_UNTIL, 0), failures)

    fun check(pin: String, nowMillis: Long = System.currentTimeMillis()): PinCheck {
        val hash = prefs.getString(KEY_HASH, null) ?: return PinCheck.Correct
        val remaining = remainingWait(nowMillis)
        if (remaining > 0) return PinCheck.MustWait(remaining)

        val salt = decode(prefs.getString(KEY_SALT, null).orEmpty())
        val iterations = prefs.getInt(KEY_ITERATIONS, PinHasher.ITERATIONS)
        if (PinHasher.matches(pin, salt, iterations, decode(hash))) {
            prefs.edit {
                remove(KEY_FAILURES)
                remove(KEY_LOCKED_UNTIL)
            }
            return PinCheck.Correct
        }

        val failures = failures + 1
        val wait = PinPolicy.waitAfter(failures)
        prefs.edit {
            putInt(KEY_FAILURES, failures)
            putLong(KEY_LOCKED_UNTIL, nowMillis + wait)
        }
        return PinCheck.Wrong(PinPolicy.attemptsBeforeWait(failures), wait)
    }

    private val failures: Int get() = prefs.getInt(KEY_FAILURES, 0)

    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun decode(text: String): ByteArray = Base64.decode(text, Base64.NO_WRAP)

    private companion object {
        const val KEY_HASH = "pin_hash"
        const val KEY_SALT = "pin_salt"
        const val KEY_ITERATIONS = "pin_iterations"
        const val KEY_LENGTH = "pin_length"
        const val KEY_FAILURES = "failures"
        const val KEY_LOCKED_UNTIL = "locked_until"
    }
}
