package com.camviewtv.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CameraNamingTest {

    @Test
    fun firstCameraOfAGroupIsNumberOne() {
        assertEquals("Administration 1", CameraNaming.nextName("Administration", emptyList()))
    }

    @Test
    fun nextNameIsOneAboveTheHighestSoDeletingNeverRepeatsANumber() {
        assertEquals("Administration 4", CameraNaming.nextName("Administration", listOf("Administration 1", "Administration 3")))
        assertEquals("Administration 3", CameraNaming.nextName("Administration", listOf("Front door", "Administration 2")))
    }

    @Test
    fun onlyTheGroupNameAndAPlainNumberIsAnAutomaticName() {
        assertEquals(12, CameraNaming.automaticNumber("Yard 12", "Yard"))
        assertNull(CameraNaming.automaticNumber("Yard", "Yard"))
        assertNull(CameraNaming.automaticNumber("Yard gate", "Yard"))
        assertNull(CameraNaming.automaticNumber("Yard 02", "Yard"))
        assertNull(CameraNaming.automaticNumber("Yard -1", "Yard"))
        assertNull(CameraNaming.automaticNumber("Backyard 1", "Yard"))
        assertNull(CameraNaming.automaticNumber("Yard 99999999999", "Yard"))
    }
}
