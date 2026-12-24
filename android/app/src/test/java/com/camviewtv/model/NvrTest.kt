package com.camviewtv.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NvrTest {

    private val nvr = Nvr(id = "n", name = "Reolink", brand = Brand.REOLINK, host = "10.0.0.2", username = "admin", password = "pw", lastChannel = 4)

    private fun single(id: String, channel: Int, host: String = "10.0.0.2", password: String = "pw") =
        Camera(id = id, name = id, brand = Brand.REOLINK, host = host, username = "admin", password = password, channel = channel)

    private fun CameraData.channel(channel: Int) = cameras.single { it.channel == channel }

    @Test
    fun newNvrAddsOnlyTheChannelsThatAreOnInAGroupOfItsName() {
        val data = CameraData().withNvr(nvr, setOf(1, 2, 4), ChannelGroup.NamedAfterNvr, combine = false)
        assertEquals("Reolink", data.groups.single().name)
        assertEquals(listOf("Reolink 1", "Reolink 2", "Reolink 4"), data.cameras.map { it.name })
        assertEquals("rtsp://admin:pw@10.0.0.2/Preview_04_main", data.channel(4).streamUrl(StreamKind.MAIN))
        assertEquals(1..4, data.nvrs.single().channels)
    }

    @Test
    fun changingTheAddressChangesEveryChannelAndNothingElse() {
        val before = CameraData().withNvr(nvr, setOf(1, 3), ChannelGroup.None, combine = false)
        val after = before.withNvr(nvr.copy(host = "10.0.0.7", password = "new"), setOf(1, 3), ChannelGroup.None, combine = false)
        assertEquals(before.cameras.map { it.copy(host = "10.0.0.7", password = "new") }, after.cameras)
    }

    @Test
    fun switchingAChannelOffHidesItAndKeepsItsNameAndPlace() {
        val renamed = CameraData().withNvr(nvr, setOf(1, 2, 3), ChannelGroup.None, combine = false)
            .let { data -> data.copy(cameras = data.cameras.map { if (it.channel == 2) it.copy(name = "Gate") else it }) }
        val off = renamed.withNvr(nvr, setOf(1, 3), ChannelGroup.None, combine = false)
        assertEquals(listOf("Reolink 1", "Gate", "Reolink 3"), off.cameras.map { it.name })
        assertTrue(off.channel(2).hiddenFromLive)
        assertEquals(renamed, off.withNvr(nvr, setOf(1, 2, 3), ChannelGroup.None, combine = false))
    }

    @Test
    fun shrinkingTheRangeDeletesTheCamerasOutsideIt() {
        val data = CameraData().withNvr(nvr, setOf(1, 2, 3, 4), ChannelGroup.None, combine = false)
        val smaller = nvr.copy(lastChannel = 2)
        assertEquals(listOf(3, 4), data.camerasOutsideRange(smaller).map { it.channel })
        assertEquals(listOf(1, 2), data.withNvr(smaller, setOf(1, 2, 3, 4), ChannelGroup.None, combine = false).cameras.map { it.channel })
    }

    @Test
    fun addedChannelsContinueTheNumbersOfAGroupThatUsesThem() {
        val group = CameraGroup(id = "g", name = "Yard")
        val data = CameraData(listOf(single("x", 1, host = "other").copy(name = "Yard 2", groupId = "g")), listOf(group))
        val added = data.withNvr(nvr, setOf(1, 2), ChannelGroup.Existing("g"), combine = false)
        assertEquals(listOf("Yard 2", "Yard 3", "Yard 4"), added.cameras.map { it.name })
        assertEquals(listOf(group), added.groups)
    }

    @Test
    fun combiningTakesOverOtherEntriesOfTheSameDevice() {
        val other = Nvr(id = "m", name = "Old", brand = Brand.REOLINK, host = "10.0.0.2", username = "old", firstChannel = 6, lastChannel = 7)
        val data = CameraData(
            cameras = listOf(other.camera(6, "Six").copy(hiddenFromLive = true), single("a", 2), single("far", 2, host = "10.0.0.3")),
            nvrs = listOf(other),
        )
        assertTrue(data.hasOthersOnDeviceOf(nvr))
        val combined = data.withNvr(nvr, setOf(1, 2), ChannelGroup.None, combine = true)
        assertEquals("n", combined.nvrs.single().id)
        assertEquals(1..6, combined.nvrs.single().channels)
        assertEquals(listOf("Six", "a", "far", "Reolink 1"), combined.cameras.map { it.name })
        assertTrue(combined.channel(6).hiddenFromLive)
        assertEquals("admin", combined.channel(6).username)
        assertNull(combined.cameras.first { it.id == "far" }.nvrId)
        assertFalse(combined.hasOthersOnDeviceOf(nvr))
    }

    @Test
    fun conversionKeepsNamesOrderGroupsAndHiddenState() {
        val groups = listOf(CameraGroup(id = "g", name = "Yard"))
        val cameras = listOf(
            single("a", 5).copy(groupId = "g"),
            single("b", 2).copy(hiddenFromLive = true),
            single("c", 1, password = "different"),
            single("d", 1, host = "10.0.0.8"),
            single("e", 3).copy(customMainUrl = "rtsp://10.0.0.2/x"),
        )
        val data = CameraData(cameras, groups).withNvrsFromSharedAddresses()
        val converted = data.nvrs.single()
        assertEquals("Reolink NVR", converted.name)
        assertEquals(2..5, converted.channels)
        assertEquals(cameras, data.cameras.map { it.copy(nvrId = null) })
        assertEquals(listOf("a", "b"), data.camerasOf(converted.id).map { it.id })
    }

    @Test
    fun movingAChannelOutsideTheRangeWidensIt() {
        val data = CameraData().withNvr(nvr, setOf(1), ChannelGroup.None, combine = false)
        val moved = data.copy(cameras = data.cameras.map { it.copy(channel = 9, host = "ignored") }).normalized()
        assertEquals(1..9, moved.nvrs.single().channels)
        assertEquals("10.0.0.2", moved.cameras.single().host)
    }

    @Test
    fun deletingAnNvrDeletesItsCameras() {
        val data = CameraData(listOf(single("far", 1, host = "x"))).withNvr(nvr, setOf(1, 2), ChannelGroup.None, combine = false)
        assertEquals(listOf("far"), data.withoutNvr("n").cameras.map { it.id })
    }
}
