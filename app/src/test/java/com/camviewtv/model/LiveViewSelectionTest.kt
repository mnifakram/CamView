package com.camviewtv.model

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveViewSelectionTest {

    private val yard = CameraGroup(id = "yard", name = "Yard")
    private val office = CameraGroup(id = "office", name = "Office")
    private val groups = listOf(yard, office)

    private val gate = camera("Gate", yard.id)
    private val desk = camera("Desk", office.id)
    private val door = camera("Door", yard.id, office.id)
    private val loose = camera("Loose")
    private val all = listOf(gate, desk, door, loose)

    @Test
    fun noSelectionShowsEveryCameraInOrder() {
        assertEquals(all, camerasForLiveView(all, groups, emptySet()))
    }

    @Test
    fun selectedGroupsShowTheirCamerasInChannelOrder() {
        assertEquals(listOf(gate, door), camerasForLiveView(all, groups, setOf(yard.id)))
        assertEquals(listOf(gate, desk, door), camerasForLiveView(all, groups, setOf(office.id, yard.id)))
    }

    @Test
    fun hiddenCamerasAreLeftOutEverywhere() {
        val hiddenGate = gate.copy(hiddenFromLive = true)
        val cameras = listOf(hiddenGate, desk, door, loose)
        assertEquals(listOf(desk, door, loose), camerasForLiveView(cameras, groups, emptySet()))
        assertEquals(listOf(door), camerasForLiveView(cameras, groups, setOf(yard.id)))
    }

    @Test
    fun deletedGroupsInTheSelectionAreIgnored() {
        assertEquals(all, camerasForLiveView(all, groups, setOf("deleted")))
        assertEquals(setOf(office.id), activeGroupIds(groups, setOf("deleted", office.id)))
    }

    private fun camera(name: String, vararg groupIds: String) =
        Camera(id = name, name = name, brand = Brand.REOLINK, host = "h", groupIds = groupIds.toSet())
}
