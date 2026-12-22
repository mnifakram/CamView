package com.camviewtv.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostAddressTest {

    @Test
    fun acceptsDottedIpv4Addresses() {
        listOf("192.168.1.64", "10.0.0.1", "0.0.0.0", "255.255.255.255").forEach { assertTrue(it, HostAddress.isIpv4(it)) }
    }

    @Test
    fun rejectsIncompleteOrOutOfRangeAddresses() {
        listOf("", "192.168.1", "192.168.1.", "192.168..1", "192.168.1.256", "192.168.01.1", "1.2.3.4.5", "1234.1.1.1", "cam.local")
            .forEach { assertFalse(it, HostAddress.isIpv4(it)) }
    }

    @Test
    fun hostNamesNeedTheLetterKeyboard() {
        assertTrue(HostAddress.needsLetters("myhome.ddns.net"))
        assertTrue(HostAddress.needsLetters("nvr-1"))
        assertFalse(HostAddress.needsLetters("192.168.1.64"))
        assertFalse(HostAddress.needsLetters(""))
    }
}
