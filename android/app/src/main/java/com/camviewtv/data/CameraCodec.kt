package com.camviewtv.data

import com.camviewtv.model.Brand
import com.camviewtv.model.Camera
import com.camviewtv.model.CameraData
import com.camviewtv.model.CameraGroup
import com.camviewtv.model.Nvr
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
 * Serializes the cameras, their groups and the NVRs to JSON. The list order is the order inside each
 * group. Files written before groups existed simply have none.
 *
 * Version 1 let a camera be in several groups (`groups`); it is read as being in the first of them
 * that still exists. Version 2 stores one `group`. Version 3 adds `nvrs`: a camera with an `nvr` is
 * a channel of it and has no address or login of its own. In older files, cameras that share an
 * address and login become an NVR.
 *
 * Passwords are stored encrypted (`passwordEnc`). A plain `password` field is also accepted on
 * load, so a hand-written camera file can be imported; the repository re-saves it encrypted.
 */
object CameraCodec {

    const val VERSION = 3

    /** The first version that stores NVRs. */
    private const val NVR_VERSION = 3

    class DecodeResult(
        val data: CameraData,
        val undecryptablePasswords: Int,
        /** True when some passwords were stored in plain text and should be re-saved encrypted. */
        val hasPlainTextPasswords: Boolean,
        /** True when the file was written by an older version and should be re-saved in this one. */
        val isOlderVersion: Boolean,
    ) {
        /**
         * True when the file should be saved again in its current form. Not while a password cannot
         * be read: that save would erase it, and it may be readable on the next start.
         */
        val needsRewrite: Boolean
            get() = undecryptablePasswords == 0 && (hasPlainTextPasswords || isOlderVersion)
    }

    fun encode(data: CameraData, secrets: SecretBox): String {
        val array = JSONArray()
        for (camera in data.cameras) {
            val obj = JSONObject()
                .put("id", camera.id)
                .put("name", camera.name)
                .put("channel", camera.channel)
                .put("customMainUrl", camera.customMainUrl)
                .put("customSubUrl", camera.customSubUrl)
                .put("hiddenFromLive", camera.hiddenFromLive)
            camera.groupId?.let { obj.put("group", it) }
            if (camera.nvrId != null) {
                obj.put("nvr", camera.nvrId)
            } else {
                obj.putConnection(camera.brand, camera.host, camera.port, camera.username, camera.password, secrets)
            }
            array.put(obj)
        }
        val groupArray = JSONArray()
        for (group in data.groups) {
            groupArray.put(JSONObject().put("id", group.id).put("name", group.name).put("hiddenFromLive", group.hiddenFromLive))
        }
        val nvrArray = JSONArray()
        for (nvr in data.nvrs) {
            nvrArray.put(
                JSONObject()
                    .put("id", nvr.id)
                    .put("name", nvr.name)
                    .put("firstChannel", nvr.firstChannel)
                    .put("lastChannel", nvr.lastChannel)
                    .putConnection(nvr.brand, nvr.host, nvr.port, nvr.username, nvr.password, secrets),
            )
        }
        return JSONObject()
            .put("version", VERSION)
            .put("groups", groupArray)
            .put("nvrs", nvrArray)
            .put("cameras", array)
            .toString(2)
    }

    private fun JSONObject.putConnection(
        brand: Brand,
        host: String,
        port: Int,
        username: String,
        password: String,
        secrets: SecretBox,
    ): JSONObject {
        put("brand", brand.id).put("host", host).put("port", port).put("username", username)
        if (password.isNotEmpty()) put("passwordEnc", secrets.encrypt(password))
        return this
    }

    /** Reads stored passwords, counting the ones that are lost or were stored in plain text. */
    private class PasswordReader(private val secrets: SecretBox) {
        var undecryptable = 0
            private set
        var hasPlainText = false
            private set

        fun read(obj: JSONObject): String = when {
            obj.has("passwordEnc") -> secrets.decrypt(obj.getString("passwordEnc")) ?: run {
                undecryptable++
                ""
            }
            else -> obj.optString("password", "").also { if (it.isNotEmpty()) hasPlainText = true }
        }
    }

    /** @throws org.json.JSONException when the document is not valid camera JSON. */
    fun decode(json: String, secrets: SecretBox): DecodeResult {
        val root = JSONObject(json)
        val groups = decodeGroups(root.optJSONArray("groups"))
        val groupIds = groups.mapTo(HashSet()) { it.id }
        val array = root.getJSONArray("cameras")
        val cameras = ArrayList<Camera>(array.length())
        val seenIds = HashSet<String>()
        val passwords = PasswordReader(secrets)
        val nvrs = decodeNvrs(root.optJSONArray("nvrs"), passwords)
        val nvrIds = nvrs.mapTo(HashSet()) { it.id }
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            var id = obj.optString("id", "")
            if (id.isEmpty() || !seenIds.add(id)) id = java.util.UUID.randomUUID().toString().also { seenIds.add(it) }
            cameras += Camera(
                id = id,
                name = obj.optString("name", "Camera ${i + 1}"),
                brand = Brand.fromId(obj.optString("brand")),
                host = obj.optString("host", ""),
                port = decodePort(obj),
                username = obj.optString("username", ""),
                password = passwords.read(obj),
                channel = decodeChannel(obj, "channel", Camera.MIN_CHANNEL),
                customMainUrl = obj.optString("customMainUrl", ""),
                customSubUrl = obj.optString("customSubUrl", ""),
                groupId = decodeGroupId(obj, groupIds),
                hiddenFromLive = obj.optBoolean("hiddenFromLive", false),
                nvrId = obj.optString("nvr", "").takeIf { it in nvrIds },
            )
        }
        val version = root.optInt("version", 1)
        val saved = CameraData(cameras, groups, nvrs).normalized()
        return DecodeResult(
            data = if (version < NVR_VERSION) saved.withNvrsFromSharedAddresses() else saved,
            undecryptablePasswords = passwords.undecryptable,
            hasPlainTextPasswords = passwords.hasPlainText,
            isOlderVersion = version < VERSION,
        )
    }

    private fun decodePort(obj: JSONObject): Int =
        obj.optInt("port", RtspUrl.DEFAULT_PORT).takeIf { it in 1..65535 } ?: RtspUrl.DEFAULT_PORT

    private fun decodeChannel(obj: JSONObject, key: String, default: Int): Int =
        obj.optInt(key, default).coerceIn(Camera.MIN_CHANNEL, Camera.MAX_CHANNEL)

    private fun decodeNvrs(array: JSONArray?, passwords: PasswordReader): List<Nvr> {
        if (array == null) return emptyList()
        val nvrs = ArrayList<Nvr>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id", "")
            if (id.isEmpty() || nvrs.any { it.id == id }) continue
            val brand = Brand.fromId(obj.optString("brand"))
            val firstChannel = decodeChannel(obj, "firstChannel", Camera.MIN_CHANNEL)
            nvrs += Nvr(
                id = id,
                name = obj.optString("name", "").trim().ifBlank { CameraData.nextNvrName(brand, nvrs) },
                brand = brand,
                host = obj.optString("host", ""),
                port = decodePort(obj),
                username = obj.optString("username", ""),
                password = passwords.read(obj),
                firstChannel = firstChannel,
                lastChannel = decodeChannel(obj, "lastChannel", Nvr.DEFAULT_LAST_CHANNEL).coerceAtLeast(firstChannel),
            )
        }
        return nvrs
    }

    private fun decodeGroups(array: JSONArray?): List<CameraGroup> {
        if (array == null) return emptyList()
        val groups = ArrayList<CameraGroup>(array.length())
        val seenIds = HashSet<String>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id", "")
            if (id.isEmpty() || !seenIds.add(id)) continue
            groups += CameraGroup(
                id = id,
                name = obj.optString("name", "").trim().ifBlank { "Group ${groups.size + 1}" },
                hiddenFromLive = obj.optBoolean("hiddenFromLive", false),
            )
        }
        return groups
    }

    /** The camera's group if it still exists; for version 1 files, the first existing one of its groups. */
    private fun decodeGroupId(obj: JSONObject, knownGroupIds: Set<String>): String? {
        val single = obj.optString("group", "")
        if (single.isNotEmpty()) return single.takeIf { it in knownGroupIds }
        val legacy = obj.optJSONArray("groups") ?: return null
        return (0 until legacy.length()).map { legacy.optString(it) }.firstOrNull { it in knownGroupIds }
    }
}
