package com.camviewtv.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinPolicyTest {

    @Test
    fun acceptsFourToEightAsciiDigitsOnly() {
        assertTrue(PinPolicy.isValid("0000"))
        assertTrue(PinPolicy.isValid("12345678"))
        assertFalse(PinPolicy.isValid("123"))
        assertFalse(PinPolicy.isValid("123456789"))
        assertFalse(PinPolicy.isValid("12a4"))
        assertFalse(PinPolicy.isValid("١٢٣٤")) // Arabic-Indic digits: not typed by the keypad.
    }

    @Test
    fun firstWrongAttemptsAreFreeThenWaitsDoubleUpToTheCap() {
        for (failures in 0 until PinPolicy.FREE_ATTEMPTS) assertEquals(0L, PinPolicy.waitAfter(failures))
        assertEquals(30_000L, PinPolicy.waitAfter(5))
        assertEquals(60_000L, PinPolicy.waitAfter(6))
        assertEquals(120_000L, PinPolicy.waitAfter(7))
        assertEquals(PinPolicy.MAX_WAIT_MILLIS, PinPolicy.waitAfter(10))
        assertEquals(PinPolicy.MAX_WAIT_MILLIS, PinPolicy.waitAfter(1_000))
    }

    @Test
    fun countsDownTheAttemptsLeftBeforeAWait() {
        assertEquals(3, PinPolicy.attemptsBeforeWait(1))
        assertEquals(0, PinPolicy.attemptsBeforeWait(4))
        assertEquals(0, PinPolicy.attemptsBeforeWait(9))
    }

    @Test
    fun remainingWaitCannotExceedTheImposedWaitWhenTheClockMovesBack() {
        val lockedUntil = 1_000_000L + 30_000L
        assertEquals(10_000L, PinPolicy.remainingWait(1_020_000L, lockedUntil, failures = 5))
        assertEquals(0L, PinPolicy.remainingWait(2_000_000L, lockedUntil, failures = 5))
        // Clock set back by a day: still at most the 30 s that five failures impose.
        assertEquals(30_000L, PinPolicy.remainingWait(1_000_000L - 86_400_000L, lockedUntil, failures = 5))
    }

    @Test
    fun hashIsSaltedAndOnlyMatchesTheSamePin() {
        val salt = PinHasher.newSalt()
        val hash = PinHasher.hash("2468", salt)
        assertArrayEquals(hash, PinHasher.hash("2468", salt))
        assertTrue(PinHasher.matches("2468", salt, PinHasher.ITERATIONS, hash))
        assertFalse(PinHasher.matches("2469", salt, PinHasher.ITERATIONS, hash))
        assertFalse(PinHasher.hash("2468", PinHasher.newSalt()).contentEquals(hash))
    }
}
