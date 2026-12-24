package com.camviewtv.data

import com.camviewtv.model.Brand
import com.camviewtv.model.Camera
import com.camviewtv.model.CameraData
import com.camviewtv.model.CameraGroup
import com.camviewtv.model.Nvr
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
        val decoded = CameraCodec.decode(CameraCodec.encode(CameraData(cameras), box), box)
        assertEquals(cameras, decoded.data.cameras)
        assertEquals(0, decoded.undecryptablePasswords)
        assertFalse(decoded.hasPlainTextPasswords)
    }

    @Test
    fun passwordsAreNeverWrittenInPlainText() {
        val json = CameraCodec.encode(CameraData(cameras), box)
        assertFalse(json.contains("pa:ss"))
        assertFalse(JSONObject(json).getJSONArray("cameras").getJSONObject(0).has("password"))
    }

    @Test
    fun undecryptablePasswordIsCountedAndCleared() {
        val json = CameraCodec.encode(CameraData(cameras), box).replace("enc:ss:ap", "garbage")
        val decoded = CameraCodec.decode(json, box)
        assertEquals(1, decoded.undecryptablePasswords)
        assertEquals("", decoded.data.cameras[0].password)
    }

    @Test
    fun olderFileIsNotRewrittenWhileAPasswordCannotBeRead() {
        fun file(password: String) =
            """{"version":2,"cameras":[{"id":"a","name":"A","brand":"dahua","host":"h","passwordEnc":"$password"}]}"""
        assertFalse(CameraCodec.decode(file("garbage"), box).needsRewrite)
        assertTrue(CameraCodec.decode(file(box.encrypt("pw")), box).needsRewrite)
    }

    @Test
    fun plainTextImportIsAcceptedAndFlagged() {
        val json = """{"version":1,"cameras":[{"name":"A","brand":"dahua","host":"h","password":"x","channel":99,"port":0}]}"""
        val decoded = CameraCodec.decode(json, box)
        assertTrue(decoded.hasPlainTextPasswords)
        val camera = decoded.data.cameras.single()
        assertEquals("x", camera.password)
        assertEquals(Camera.MAX_CHANNEL, camera.channel)
        assertEquals(554, camera.port)
        assertEquals(Brand.DAHUA, camera.brand)
    }

    @Test
    fun missingOrDuplicateIdsAreReplaced() {
        val json = """{"cameras":[{"id":"same","name":"A"},{"id":"same","name":"B"},{"name":"C"}]}"""
        val ids = CameraCodec.decode(json, box).data.cameras.map { it.id }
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
        val decoded = CameraCodec.decode(CameraCodec.encode(CameraData(grouped, listOf(yard, office)).normalized(), box), box)
        assertEquals(listOf(yard, office), decoded.data.groups)
        assertEquals(setOf(yard.id, office.id, null), decoded.data.cameras.map { it.groupId }.toSet())
        assertEquals(grouped.toSet(), decoded.data.cameras.toSet())
        assertFalse(decoded.isOlderVersion)
    }

    @Test
    fun fileWithoutGroupsLoadsWithNone() {
        val json = """{"version":1,"cameras":[{"id":"a","name":"A","brand":"reolink","host":"h"}]}"""
        val decoded = CameraCodec.decode(json, box)
        assertTrue(decoded.data.groups.isEmpty())
        assertNull(decoded.data.cameras.single().groupId)
        assertFalse(decoded.data.cameras.single().hiddenFromLive)
        assertTrue(decoded.isOlderVersion)
    }

    @Test
    fun versionOneCameraJoinsItsFirstGroupThatStillExists() {
        val json = """{"version":1,"groups":[{"id":"g1","name":"Yard"},{"id":"g2","name":"Office"}],
            "cameras":[{"id":"a","name":"A","groups":["gone","g2","g1"]},{"id":"b","name":"B","groups":["gone"]}]}"""
        val decoded = CameraCodec.decode(json, box).data.cameras
        assertEquals("g2", decoded[0].groupId)
        assertNull(decoded[1].groupId)
        assertFalse(CameraCodec.decode(json, box).data.groups.any { it.hiddenFromLive })
    }

    @Test
    fun cameraOfAnUnknownGroupIsInNoGroup() {
        val json = """{"version":2,"groups":[{"id":"g1","name":"Yard"}],"cameras":[{"id":"a","name":"A","group":"gone"}]}"""
        assertNull(CameraCodec.decode(json, box).data.cameras.single().groupId)
    }

    @Test
    fun nvrChannelsAreStoredWithoutAnAddressOfTheirOwn() {
        val nvr = Nvr(name = "Shop", brand = Brand.DAHUA, host = "10.0.0.9", username = "admin", password = "pw", firstChannel = 2, lastChannel = 6)
        val data = CameraData(listOf(nvr.camera(3, "Till")), nvrs = listOf(nvr))
        val json = CameraCodec.encode(data, box)
        val camera = JSONObject(json).getJSONArray("cameras").getJSONObject(0)
        assertFalse(camera.has("host") || camera.has("username") || camera.has("passwordEnc"))
        val decoded = CameraCodec.decode(json, box)
        assertEquals(data, decoded.data)
        assertFalse(decoded.isOlderVersion)
    }

    @Test
    fun olderFileGetsNvrsForSharedAddresses() {
        fun camera(id: String, channel: Int) =
            """{"id":"$id","name":"$id","brand":"reolink","host":"10.0.0.2","username":"admin","passwordEnc":"enc:wp","channel":$channel}"""
        val json = """{"version":2,"cameras":[${camera("a", 1)},${camera("b", 4)}]}"""
        val decoded = CameraCodec.decode(json, box)
        val nvr = decoded.data.nvrs.single()
        assertEquals("pw", nvr.password)
        assertEquals(1..4, nvr.channels)
        assertEquals(listOf(nvr.id, nvr.id), decoded.data.cameras.map { it.nvrId })
        assertTrue(decoded.isOlderVersion)
    }

    @Test
    fun currentFileKeepsCamerasThatWereLeftSeparate() {
        val separate = listOf(1, 2).map { Camera(name = "C$it", brand = Brand.REOLINK, host = "h", channel = it) }
        assertTrue(CameraCodec.decode(CameraCodec.encode(CameraData(separate), box), box).data.nvrs.isEmpty())
    }
}
