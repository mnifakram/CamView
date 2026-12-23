package com.camviewtv.data

import com.camviewtv.model.Brand
import com.camviewtv.model.Camera
import com.camviewtv.model.CameraGroup
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraCodecTest {

    /** Reversible stand-in for the Keystore cipher. */
    private val box = object : SecretBox {
        override fun encrypt(plainText: String) = "enc:" + plainText.reversed()
        override fun decrypt(cipherText: String) = if (cipherText.startsWith("enc:")) cipherText.removePrefix("enc:").reversed() else null
    }

    private val cameras = listOf(
        Camera(name = "Gate", brand = Brand.REOLINK, host = "10.0.0.2", username = "admin", password = "pa:ss", channel = 2),
        Camera(name = "Yard", brand = Brand.DAHUA, host = "10.0.0.3", port = 8554, username = "u", password = ""),
        Camera(name = "Other", brand = Brand.CUSTOM, customMainUrl = "rtsp://h/main", customSubUrl = "rtsp://h/sub"),
    )

    @Test
    fun roundTripPreservesOrderAndFields() {
        val decoded = CameraCodec.decode(CameraCodec.encode(cameras, emptyList(), box), box)
        assertEquals(cameras, decoded.cameras)
        assertEquals(0, decoded.undecryptablePasswords)
        assertFalse(decoded.hasPlainTextPasswords)
    }

    @Test
    fun passwordsAreNeverWrittenInPlainText() {
        val json = CameraCodec.encode(cameras, emptyList(), box)
        assertFalse(json.contains("pa:ss"))
        assertFalse(JSONObject(json).getJSONArray("cameras").getJSONObject(0).has("password"))
    }

    @Test
    fun undecryptablePasswordIsCountedAndCleared() {
        val json = CameraCodec.encode(cameras, emptyList(), box).replace("enc:ss:ap", "garbage")
        val decoded = CameraCodec.decode(json, box)
        assertEquals(1, decoded.undecryptablePasswords)
        assertEquals("", decoded.cameras[0].password)
    }

    @Test
    fun plainTextImportIsAcceptedAndFlagged() {
        val json = """{"version":1,"cameras":[{"name":"A","brand":"dahua","host":"h","password":"x","channel":99,"port":0}]}"""
        val decoded = CameraCodec.decode(json, box)
        assertTrue(decoded.hasPlainTextPasswords)
        val camera = decoded.cameras.single()
        assertEquals("x", camera.password)
        assertEquals(Camera.MAX_CHANNEL, camera.channel)
        assertEquals(554, camera.port)
        assertEquals(Brand.DAHUA, camera.brand)
    }

    @Test
    fun missingOrDuplicateIdsAreReplaced() {
        val json = """{"cameras":[{"id":"same","name":"A"},{"id":"same","name":"B"},{"name":"C"}]}"""
        val ids = CameraCodec.decode(json, box).cameras.map { it.id }
        assertEquals(3, ids.toSet().size)
        assertEquals("same", ids[0])
        assertNotEquals("", ids[2])
    }

    @Test
    fun groupsAndMembershipRoundTrip() {
        val yard = CameraGroup(name = "Yard")
        val office = CameraGroup(name = "Office", hiddenFromLive = true)
        val grouped = listOf(
            cameras[0].copy(groupId = office.id),
            cameras[1].copy(groupId = yard.id, hiddenFromLive = true),
            cameras[2],
        )
        val decoded = CameraCodec.decode(CameraCodec.encode(grouped, listOf(yard, office), box), box)
        assertEquals(listOf(yard, office), decoded.groups)
        assertEquals(grouped, decoded.cameras)
        assertFalse(decoded.isOlderVersion)
    }

    @Test
    fun fileWithoutGroupsLoadsWithNone() {
        val json = """{"version":1,"cameras":[{"id":"a","name":"A","brand":"reolink","host":"h"}]}"""
        val decoded = CameraCodec.decode(json, box)
        assertTrue(decoded.groups.isEmpty())
        assertNull(decoded.cameras.single().groupId)
        assertFalse(decoded.cameras.single().hiddenFromLive)
        assertTrue(decoded.isOlderVersion)
    }

    @Test
    fun versionOneCameraJoinsItsFirstGroupThatStillExists() {
        val json = """{"version":1,"groups":[{"id":"g1","name":"Yard"},{"id":"g2","name":"Office"}],
            "cameras":[{"id":"a","name":"A","groups":["gone","g2","g1"]},{"id":"b","name":"B","groups":["gone"]}]}"""
        val decoded = CameraCodec.decode(json, box).cameras
        assertEquals("g2", decoded[0].groupId)
        assertNull(decoded[1].groupId)
        assertFalse(CameraCodec.decode(json, box).groups.any { it.hiddenFromLive })
    }

    @Test
    fun cameraOfAnUnknownGroupIsInNoGroup() {
        val json = """{"version":2,"groups":[{"id":"g1","name":"Yard"}],"cameras":[{"id":"a","name":"A","group":"gone"}]}"""
        assertNull(CameraCodec.decode(json, box).cameras.single().groupId)
    }
}
