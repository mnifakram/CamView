package com.camviewtv.data

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.camviewtv.model.Camera
import com.camviewtv.model.CameraGroup
import org.json.JSONException
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * The saved camera list, in channel order, and the camera groups. Persisted to app-private storage with [AtomicFile] so a
 * power cut while saving (common when a TV is switched off at the wall) can never corrupt it.
 *
 * All access happens on the main thread; the file is tiny so reads and writes are fast.
 */
class CameraRepository private constructor(
    private val file: AtomicFile,
    private val secrets: SecretBox,
) {

    private class Contents(val cameras: List<Camera>, val groups: List<CameraGroup>)

    private var cache: Contents? = null

    /** Number of passwords that could not be decrypted during the last load (user must re-enter). */
    var lostPasswords: Int = 0
        private set

    fun cameras(): List<Camera> = contents().cameras

    fun groups(): List<CameraGroup> = contents().groups

    private fun contents(): Contents = cache ?: load().also { cache = it }

    fun find(id: String): Camera? = cameras().firstOrNull { it.id == id }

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

    fun setCameraGroups(id: String, groupIds: Set<String>) {
        val known = groups().mapTo(HashSet()) { it.id }
        updateCamera(id) { camera -> camera.copy(groupIds = groupIds.filterTo(LinkedHashSet()) { it in known }) }
    }

    /** Makes [cameraIds] exactly the members of the group [groupId]. */
    fun setGroupMembers(groupId: String, cameraIds: Set<String>) {
        if (groups().none { it.id == groupId }) return
        save(cameras().map { camera ->
            val groupIds = if (camera.id in cameraIds) camera.groupIds + groupId else camera.groupIds - groupId
            if (groupIds == camera.groupIds) camera else camera.copy(groupIds = groupIds)
        })
    }

    fun addGroup(name: String): CameraGroup {
        val group = CameraGroup(name = name)
        save(cameras(), groups() + group)
        return group
    }

    fun renameGroup(id: String, name: String) =
        save(cameras(), groups().map { if (it.id == id) it.copy(name = name) else it })

    /** Deletes the group; its cameras are kept. */
    fun deleteGroup(id: String) = save(
        cameras().map { if (id in it.groupIds) it.copy(groupIds = it.groupIds - id) else it },
        groups().filterNot { it.id == id },
    )

    private fun updateCamera(id: String, change: (Camera) -> Camera) =
        save(cameras().map { if (it.id == id) change(it) else it })

    /** Moves the camera at [from] so it ends up at [to], shifting the others. */
    fun move(from: Int, to: Int) {
        val list = cameras().toMutableList()
        if (from !in list.indices || to !in list.indices || from == to) return
        list.add(to, list.removeAt(from))
        save(list)
    }

    /**
     * Exchanges the positions of two cameras, as when dragging a tile onto another. By id, because
     * the live view may show only some of the cameras.
     */
    fun swap(idA: String, idB: String) {
        val list = cameras().toMutableList()
        val a = list.indexOfFirst { it.id == idA }
        val b = list.indexOfFirst { it.id == idB }
        if (a < 0 || b < 0 || a == b) return
        val tmp = list[a]
        list[a] = list[b]
        list[b] = tmp
        save(list)
    }

    private fun load(): Contents {
        val empty = Contents(emptyList(), emptyList())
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
            val contents = Contents(result.cameras, result.groups)
            if (result.hasPlainTextPasswords) write(contents)
            contents
        } catch (e: JSONException) {
            // Keep the unreadable file aside instead of overwriting it on the next save.
            Log.e(TAG, "Camera list is corrupt; keeping a copy and starting empty", e)
            file.baseFile.copyTo(File(file.baseFile.parentFile, "cameras.corrupt.json"), overwrite = true)
            empty
        }
    }

    private fun save(cameras: List<Camera>, groups: List<CameraGroup> = groups()) = write(Contents(cameras, groups))

    private fun write(contents: Contents) {
        val bytes = CameraCodec.encode(contents.cameras, contents.groups, secrets).toByteArray(Charsets.UTF_8)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
            cache = contents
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
