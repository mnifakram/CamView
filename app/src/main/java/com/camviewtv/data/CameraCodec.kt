package com.camviewtv.data

import com.camviewtv.model.Brand
import com.camviewtv.model.Camera
import com.camviewtv.model.CameraGroup
import com.camviewtv.model.RtspUrl
import org.json.JSONArray
import org.json.JSONObject

/** Encrypts secrets before they are written to disk. */
interface SecretBox {
    fun encrypt(plainText: String): String

    /** Returns null when the value cannot be decrypted (for example after the key was lost). */
    fun decrypt(cipherText: String): String?
}

/**
 * Serializes the camera list and the camera groups to JSON. The list order is the channel order
 * shown in the live view. Files written before groups existed simply have none.
 *
 * Passwords are stored encrypted (`passwordEnc`). A plain `password` field is also accepted on
 * load, so a hand-written camera file can be imported; the repository re-saves it encrypted.
 */
object CameraCodec {

    const val VERSION = 1

    class DecodeResult(
        val cameras: List<Camera>,
        val groups: List<CameraGroup>,
        val undecryptablePasswords: Int,
        /** True when some passwords were stored in plain text and should be re-saved encrypted. */
        val hasPlainTextPasswords: Boolean,
    )

    fun encode(cameras: List<Camera>, groups: List<CameraGroup>, secrets: SecretBox): String {
        val array = JSONArray()
        for (camera in cameras) {
            val obj = JSONObject()
                .put("id", camera.id)
                .put("name", camera.name)
                .put("brand", camera.brand.id)
                .put("host", camera.host)
                .put("port", camera.port)
                .put("username", camera.username)
                .put("channel", camera.channel)
                .put("customMainUrl", camera.customMainUrl)
                .put("customSubUrl", camera.customSubUrl)
                .put("groups", JSONArray(camera.groupIds.sorted()))
                .put("hiddenFromLive", camera.hiddenFromLive)
            if (camera.password.isNotEmpty()) obj.put("passwordEnc", secrets.encrypt(camera.password))
            array.put(obj)
        }
        val groupArray = JSONArray()
        for (group in groups) groupArray.put(JSONObject().put("id", group.id).put("name", group.name))
        return JSONObject().put("version", VERSION).put("groups", groupArray).put("cameras", array).toString(2)
    }

    /** @throws org.json.JSONException when the document is not valid camera JSON. */
    fun decode(json: String, secrets: SecretBox): DecodeResult {
        val root = JSONObject(json)
        val groups = decodeGroups(root.optJSONArray("groups"))
        val groupIds = groups.mapTo(HashSet()) { it.id }
        val array = root.getJSONArray("cameras")
        val cameras = ArrayList<Camera>(array.length())
        val seenIds = HashSet<String>()
        var undecryptable = 0
        var plainText = false
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val password = when {
                obj.has("passwordEnc") -> secrets.decrypt(obj.getString("passwordEnc")) ?: run {
                    undecryptable++
                    ""
                }
                else -> obj.optString("password", "").also { if (it.isNotEmpty()) plainText = true }
            }
            var id = obj.optString("id", "")
            if (id.isEmpty() || !seenIds.add(id)) id = java.util.UUID.randomUUID().toString().also { seenIds.add(it) }
            cameras += Camera(
                id = id,
                name = obj.optString("name", "Camera ${i + 1}"),
                brand = Brand.fromId(obj.optString("brand")),
                host = obj.optString("host", ""),
                port = obj.optInt("port", RtspUrl.DEFAULT_PORT).takeIf { it in 1..65535 } ?: RtspUrl.DEFAULT_PORT,
                username = obj.optString("username", ""),
                password = password,
                channel = obj.optInt("channel", 1).coerceIn(Camera.MIN_CHANNEL, Camera.MAX_CHANNEL),
                customMainUrl = obj.optString("customMainUrl", ""),
                customSubUrl = obj.optString("customSubUrl", ""),
                groupIds = stringSet(obj.optJSONArray("groups")).filterTo(LinkedHashSet()) { it in groupIds },
                hiddenFromLive = obj.optBoolean("hiddenFromLive", false),
            )
        }
        return DecodeResult(cameras, groups, undecryptable, plainText)
    }

    private fun decodeGroups(array: JSONArray?): List<CameraGroup> {
        if (array == null) return emptyList()
        val groups = ArrayList<CameraGroup>(array.length())
        val seenIds = HashSet<String>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id", "")
            if (id.isEmpty() || !seenIds.add(id)) continue
            groups += CameraGroup(id = id, name = obj.optString("name", "").ifBlank { "Group ${groups.size + 1}" })
        }
        return groups
    }

    private fun stringSet(array: JSONArray?): Set<String> {
        if (array == null) return emptySet()
        return (0 until array.length()).mapNotNullTo(LinkedHashSet()) { array.optString(it).takeIf(String::isNotEmpty) }
    }
}
