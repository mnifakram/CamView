package com.camviewtv.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraUrlTest {

    private fun camera(brand: Brand, channel: Int = 1, port: Int = 554, password: String = "secret") =
        Camera(name = "Cam", brand = brand, host = "192.168.1.20", port = port, username = "admin", password = password, channel = channel)

    @Test
    fun reolinkPresetUsesPreviewPaths() {
        assertEquals("rtsp://admin:secret@192.168.1.20/Preview_01_main", camera(Brand.REOLINK).streamUrl(StreamKind.MAIN))
        assertEquals("rtsp://admin:secret@192.168.1.20/Preview_12_sub", camera(Brand.REOLINK, channel = 12).streamUrl(StreamKind.SUB))
    }

    @Test
    fun dahuaPresetUsesRealmonitorSubtypes() {
        assertEquals(
            "rtsp://admin:secret@192.168.1.20:8554/cam/realmonitor?channel=3&subtype=0&unicast=true&proto=Onvif",
            camera(Brand.DAHUA, channel = 3, port = 8554).streamUrl(StreamKind.MAIN),
        )
        assertEquals(
            "rtsp://admin:secret@192.168.1.20/cam/realmonitor?channel=1&subtype=1&unicast=true&proto=Onvif",
            camera(Brand.DAHUA).streamUrl(StreamKind.SUB),
        )
    }

    @Test
    fun hikvisionPresetUsesChannelNumbers() {
        assertEquals("rtsp://admin:secret@192.168.1.20/Streaming/Channels/101", camera(Brand.HIKVISION).streamUrl(StreamKind.MAIN))
        assertEquals("rtsp://admin:secret@192.168.1.20/Streaming/Channels/1602", camera(Brand.HIKVISION, channel = 16).streamUrl(StreamKind.SUB))
    }

    @Test
    fun specialCharactersInPasswordArePercentEncoded() {
        val url = camera(Brand.REOLINK, password = "p@ss:w/rd#1 é").streamUrl(StreamKind.MAIN)!!
        assertEquals("rtsp://admin:p%40ss%3Aw%2Frd%231%20%C3%A9@192.168.1.20/Preview_01_main", url)
        val parsed = RtspUrl.parse(url)
        assertEquals("p@ss:w/rd#1 é", parsed.password)
        assertEquals("rtsp://192.168.1.20/Preview_01_main", parsed.url)
    }

    @Test
    fun customUrlOverridesPresetAndGetsCredentials() {
        val cam = camera(Brand.REOLINK).copy(customMainUrl = "rtsp://10.0.0.5:554/live/ch0")
        assertEquals("rtsp://admin:secret@10.0.0.5:554/live/ch0", cam.streamUrl(StreamKind.MAIN))
        assertEquals("rtsp://admin:secret@192.168.1.20/Preview_01_sub", cam.streamUrl(StreamKind.SUB))
    }

    @Test
    fun customCameraWithOnlyMainFallsBackForSub() {
        val cam = Camera(name = "Gen", brand = Brand.CUSTOM, customMainUrl = "rtsp://h/stream")
        assertNull(cam.streamUrl(StreamKind.SUB))
        assertEquals(StreamKind.MAIN, cam.resolveStream(StreamKind.SUB))
        assertNull(Camera(name = "Empty", brand = Brand.CUSTOM).resolveStream(StreamKind.MAIN))
    }

    @Test
    fun presetWithoutHostHasNoStream() {
        assertNull(Camera(name = "x", brand = Brand.REOLINK).streamUrl(StreamKind.MAIN))
    }

    @Test
    fun parseHandlesUnencodedAtSignInPassword() {
        val parsed = RtspUrl.parse("rtsp://admin:p@ss@192.168.1.10:554/cam/realmonitor?channel=1&subtype=0")
        assertEquals("admin", parsed.username)
        assertEquals("p@ss", parsed.password)
        assertEquals("rtsp://192.168.1.10:554/cam/realmonitor?channel=1&subtype=0", parsed.url)
    }

    @Test
    fun parseWithoutCredentialsKeepsUrl() {
        val parsed = RtspUrl.parse("  rtsp://192.168.1.10/stream  ")
        assertEquals("rtsp://192.168.1.10/stream", parsed.url)
        assertEquals("", parsed.username)
    }

    @Test
    fun redactHidesPassword() {
        assertEquals("rtsp://admin:****@h/p", RtspUrl.redact("rtsp://admin:hunter2@h/p"))
        assertEquals("rtsp://h/p", RtspUrl.redact("rtsp://h/p"))
    }

    @Test
    fun ipv6HostIsBracketed() {
        assertEquals("rtsp://u:p@[fe80::1]:8554/x", RtspUrl.build("fe80::1", 8554, "x", "u", "p"))
    }

    @Test
    fun isRtspValidatesScheme() {
        assertTrue(RtspUrl.isRtsp("rtsp://h/x"))
        assertTrue(RtspUrl.isRtsp("RTSPS://h/x"))
        assertFalse(RtspUrl.isRtsp("http://h/x"))
        assertFalse(RtspUrl.isRtsp("rtsp://"))
    }

    @Test
    fun nextChannelCopyKeepsDeviceAndLogin() {
        val source = camera(Brand.DAHUA, channel = 3)
        val next = source.forNextChannel("Channel 4")!!
        assertEquals(4, next.channel)
        assertEquals("Channel 4", next.name)
        assertEquals(source.copy(id = next.id, name = "Channel 4", channel = 4), next)
        assertTrue(next.id != source.id)
    }

    @Test
    fun nextChannelCopyIsUnavailableWhenChannelDoesNotApply() {
        assertNull(camera(Brand.REOLINK, channel = Camera.MAX_CHANNEL).forNextChannel("x"))
        assertNull(camera(Brand.CUSTOM).forNextChannel("x"))
        assertNull(camera(Brand.REOLINK).copy(customMainUrl = "rtsp://h/live").forNextChannel("x"))
    }
}
