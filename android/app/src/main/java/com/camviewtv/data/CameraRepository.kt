package com.camviewtv.data

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.camviewtv.model.Camera
import com.camviewtv.model.CameraData
import com.camviewtv.model.CameraGroup
import com.camviewtv.model.CameraNaming
import com.camviewtv.model.ChannelGroup
import com.camviewtv.model.Nvr
import org.json.JSONException
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * The saved cameras, their groups and the NVRs. Cameras are kept in display order: group by group, then the
 * cameras in no group. Persisted to app-private storage with [AtomicFile] so a
 * power cut while saving (common when a TV is switched off at the wall) can never corrupt it.
 *
 * All access happens on the main thread; the file is tiny so reads and writes are fast.
 */
class CameraRepository private constructor(
    private val file: AtomicFile,
    private val secrets: SecretBox,
) {

    private var cache: CameraData? = null

    /** Number of passwords that could not be decrypted during the last load (user must re-enter). */
    var lostPasswords: Int = 0
        private set

    fun cameras(): List<Camera> = data().cameras

    fun groups(): List<CameraGroup> = data().groups

    fun nvrs(): List<Nvr> = data().nvrs

    /** Everything saved, to preview the effect of a change. */
    fun data(): CameraData = cache ?: load().also { cache = it }

    fun find(id: String): Camera? = cameras().firstOrNull { it.id == id }

    fun findGroup(id: String?): CameraGroup? = id?.let { groupId -> groups().firstOrNull { it.id == groupId } }

    fun findNvr(id: String?): Nvr? = id?.let { nvrId -> nvrs().firstOrNull { it.id == nvrId } }

    /** The cameras of [groupId] (null: cameras in no group), in order. */
    fun camerasIn(groupId: String?): List<Camera> = cameras().filter { it.groupId == groupId }

    /** The automatic name for a camera added to [groupId] now; "Camera N" outside a group. */
    fun nextCameraName(groupId: String?, ungroupedName: (Int) -> String): String {
        val group = findGroup(groupId) ?: return ungroupedName(camerasIn(null).size + 1)
        return CameraNaming.nextName(group.name, camerasIn(group.id).map { it.name })
    }

    /** Saves [camera]; a new one goes at the end of its group. */
    fun upsert(camera: Camera) {
        val list = cameras().toMutableList()
        val index = list.indexOfFirst { it.id == camera.id }
        if (index >= 0) list[index] = camera else list += camera
        save(list)
    }

    /** Adds [camera] right after the camera with [anchorId], or at the end if that one is gone. */
    fun insertAfter(anchorId: String, camera: Camera) {
        val list = cameras().toMutableList()
        val anchor = list.indexOfFirst { it.id == anchorId }
        list.add(if (anchor >= 0) anchor + 1 else list.size, camera)
        save(list)
    }

    fun delete(id: String) = save(cameras().filterNot { it.id == id })

    fun setHiddenFromLive(id: String, hidden: Boolean) = updateCamera(id) { it.copy(hiddenFromLive = hidden) }

    /**
     * Moves a camera to the end of [groupId] (null: out of every group). A camera with its
     * automatic name takes the next automatic name of the new group.
     */
    fun moveToGroup(id: String, groupId: String?) {
        val camera = find(id) ?: return
        val target = findGroup(groupId)
        if (camera.groupId == target?.id) return
        val oldGroup = findGroup(camera.groupId)
        val keepsAutomaticName = oldGroup != null && CameraNaming.automaticNumber(camera.name, oldGroup.name) != null
        val name = if (keepsAutomaticName && target != null) {
            CameraNaming.nextName(target.name, camerasIn(target.id).map { it.name })
        } else {
            camera.name
        }
        save(cameras().filterNot { it.id == id } + camera.copy(groupId = target?.id, name = name))
    }

    /** Moves a camera one place up ([delta] -1) or down (+1) among the cameras of its group. */
    fun moveInGroup(id: String, delta: Int) {
        val camera = find(id) ?: return
        val inGroup = camerasIn(camera.groupId)
        val from = inGroup.indexOf(camera)
        val to = from + delta
        if (to !in inGroup.indices) return
        swap(camera.id, inGroup[to].id)
    }

    /**
     * Exchanges the positions of two cameras of the same group, as when moving a tile onto another
     * in the live view. Returns false, changing nothing, for cameras of different groups.
     */
    fun swap(idA: String, idB: String): Boolean {
        val list = cameras().toMutableList()
        val a = list.indexOfFirst { it.id == idA }
        val b = list.indexOfFirst { it.id == idB }
        if (a < 0 || b < 0 || list[a].groupId != list[b].groupId) return false
        if (a == b) return true
        val tmp = list[a]
        list[a] = list[b]
        list[b] = tmp
        save(list)
        return true
    }

    fun addGroup(name: String): CameraGroup {
        val group = CameraGroup(name = name)
        save(cameras(), groups() + group)
        return group
    }

    /** Renames the group; its cameras with automatic names are renamed with it. */
    fun renameGroup(id: String, name: String) {
        val group = findGroup(id) ?: return
        save(
            cameras().map { camera ->
                val number = CameraNaming.automaticNumber(camera.name, group.name)
                if (camera.groupId == id && number != null) camera.copy(name = CameraNaming.name(name, number)) else camera
            },
            groups().map { if (it.id == id) it.copy(name = name) else it },
        )
    }

    fun setGroupHidden(id: String, hidden: Boolean) =
        save(cameras(), groups().map { if (it.id == id) it.copy(hiddenFromLive = hidden) else it })

    /** Moves a group one place up ([delta] -1) or down (+1), with its cameras. */
    fun moveGroup(id: String, delta: Int) {
        val list = groups().toMutableList()
        val from = list.indexOfFirst { it.id == id }
        val to = from + delta
        if (from < 0 || to !in list.indices) return
        list.add(to, list.removeAt(from))
        save(cameras(), list)
    }

    /** Deletes the group; its cameras are kept, in no group. */
    fun deleteGroup(id: String) = save(
        cameras().map { if (it.groupId == id) it.copy(groupId = null) else it },
        groups().filterNot { it.id == id },
    )

    /** Saves [nvr] and updates its cameras; see [CameraData.withNvr]. */
    fun saveNvr(nvr: Nvr, shownChannels: Set<Int>, newChannelsGroup: ChannelGroup, combine: Boolean) =
        write(data().withNvr(nvr, shownChannels, newChannelsGroup, combine))

    /** Deletes the NVR and its cameras. */
    fun deleteNvr(id: String) = write(data().withoutNvr(id))

    /**
     * Carries over the live-view choice of older versions, which showed only the [selectedGroupIds]:
     * the other groups, and cameras in no group, are hidden instead.
     */
    fun applyLegacyLiveSelection(selectedGroupIds: Set<String>) {
        if (groups().none { it.id in selectedGroupIds }) return
        save(
            cameras().map { if (it.groupId == null) it.copy(hiddenFromLive = true) else it },
            groups().map { it.copy(hiddenFromLive = it.hiddenFromLive || it.id !in selectedGroupIds) },
        )
    }

    private fun updateCamera(id: String, change: (Camera) -> Camera) =
        save(cameras().map { if (it.id == id) change(it) else it })

    private fun load(): CameraData {
        val empty = CameraData()
        val text = try {
            file.readFully().toString(Charsets.UTF_8)
        } catch (e: FileNotFoundException) {
            return empty
        } catch (e: IOException) {
            Log.e(TAG, "Could not read the camera list", e)
            return empty
        }
        return try {
            val result = CameraCodec.decode(text, secrets)
            lostPasswords = result.undecryptablePasswords
            if (result.needsRewrite) write(result.data)
            result.data
        } catch (e: JSONException) {
            // Keep the unreadable file aside instead of overwriting it on the next save.
            Log.e(TAG, "Camera list is corrupt; keeping a copy and starting empty", e)
            file.baseFile.copyTo(File(file.baseFile.parentFile, "cameras.corrupt.json"), overwrite = true)
            empty
        }
    }

    /** Saves with the cameras kept in group order and connected to their NVR, so the list, the file and the live view agree. */
    private fun save(cameras: List<Camera>, groups: List<CameraGroup> = groups()) =
        write(CameraData(cameras, groups, nvrs()).normalized())

    private fun write(data: CameraData) {
        val bytes = CameraCodec.encode(data, secrets).toByteArray(Charsets.UTF_8)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
            cache = data
        } catch (e: IOException) {
            file.failWrite(stream)
            throw e
        }
    }

    companion object {
        private const val TAG = "CameraRepository"
        private const val FILE_NAME = "cameras.json"

        @Volatile
        private var instance: CameraRepository? = null

        fun get(context: Context): CameraRepository = instance ?: synchronized(this) {
            instance ?: CameraRepository(
                AtomicFile(File(context.applicationContext.filesDir, FILE_NAME)),
                KeystoreSecretBox(),
            ).also { instance = it }
        }
    }
}
