package com.camviewtv.model

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveViewSelectionTest {

    private val yard = CameraGroup(id = "yard", name = "Yard")
    private val office = CameraGroup(id = "office", name = "Office")
    private val groups = listOf(yard, office)

    private val desk = camera("Desk", office.id)
    private val loose = camera("Loose", null)
    private val gate = camera("Gate", yard.id)
    private val door = camera("Door", yard.id)
    private val stale = camera("Stale", "deleted")

    @Test
    fun camerasAreOrderedGroupByGroupThenUngrouped() {
        val saved = listOf(desk, loose, gate, stale, door)
        assertEquals(listOf(gate, door, desk, loose, stale), orderByGroup(saved, groups))
        assertEquals(listOf(desk, gate, door, loose, stale), orderByGroup(saved, listOf(office, yard)))
    }

    @Test
    fun everyCameraIsShownByDefault() {
        assertEquals(listOf(gate, door, desk, loose), camerasForLiveView(listOf(desk, loose, gate, door), groups))
    }

    @Test
    fun hiddenGroupHidesAllItsCameras() {
        val hiddenYard = yard.copy(hiddenFromLive = true)
        assertEquals(listOf(desk, loose), camerasForLiveView(listOf(gate, desk, door, loose), listOf(hiddenYard, office)))
    }

    @Test
    fun hiddenCameraIsLeftOutOfItsShownGroup() {
        val hiddenGate = gate.copy(hiddenFromLive = true)
        val hiddenLoose = loose.copy(hiddenFromLive = true)
        assertEquals(listOf(door, desk), camerasForLiveView(listOf(hiddenGate, door, desk, hiddenLoose), groups))
    }

    private fun camera(name: String, groupId: String?) =
        Camera(id = name, name = name, brand = Brand.REOLINK, host = "h", groupId = groupId)
}
