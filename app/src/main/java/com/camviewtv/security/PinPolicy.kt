package com.camviewtv.security

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** What a PIN may look like, and how long to wait after wrong attempts. */
object PinPolicy {
    const val MIN_LENGTH = 4
    const val MAX_LENGTH = 8

    /** Wrong attempts allowed before each further wrong attempt imposes a wait. */
    const val FREE_ATTEMPTS = 5
    const val FIRST_WAIT_MILLIS = 30_000L
    const val MAX_WAIT_MILLIS = 15 * 60_000L

    fun isValid(pin: String): Boolean = pin.length in MIN_LENGTH..MAX_LENGTH && pin.all { it in '0'..'9' }

    /** The wait imposed after the [failures]-th consecutive wrong attempt: 30 s, 1 min, 2 min… up to 15 min. */
    fun waitAfter(failures: Int): Long {
        if (failures < FREE_ATTEMPTS) return 0
        val doublings = (failures - FREE_ATTEMPTS).coerceAtMost(MAX_DOUBLINGS)
        return (FIRST_WAIT_MILLIS shl doublings).coerceAtMost(MAX_WAIT_MILLIS)
    }

    /**
     * Time left before another attempt is allowed. Capped at the wait the failures impose, so moving
     * the TV's clock backwards cannot lock the user out for longer.
     */
    fun remainingWait(nowMillis: Long, lockedUntilMillis: Long, failures: Int): Long =
        (lockedUntilMillis - nowMillis).coerceIn(0, waitAfter(failures))

    /** Wrong attempts left before waits start; 0 once every wrong attempt imposes one. */
    fun attemptsBeforeWait(failures: Int): Int = (FREE_ATTEMPTS - 1 - failures).coerceAtLeast(0)

    private const val MAX_DOUBLINGS = 10
}

/**
 * PBKDF2-HMAC-SHA256 with a random salt, so the PIN itself is never stored. A short PIN can still be
 * guessed offline from the hash: the real protection is the wait after wrong attempts and the app's
 * private, non-backed-up storage.
 */
object PinHasher {
    const val ITERATIONS = 10_000
    private const val SALT_BYTES = 16
    private const val KEY_BITS = 256

    fun newSalt(): ByteArray = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }

    fun hash(pin: String, salt: ByteArray, iterations: Int = ITERATIONS): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, KEY_BITS)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    /** Constant-time comparison, so timing does not reveal how much of the hash matched. */
    fun matches(pin: String, salt: ByteArray, iterations: Int, expected: ByteArray): Boolean =
        MessageDigest.isEqual(hash(pin, salt, iterations), expected)
}
