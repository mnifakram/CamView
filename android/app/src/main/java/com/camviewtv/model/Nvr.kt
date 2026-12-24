package com.camviewtv.model

import java.util.UUID

/**
 * A recorder whose channels are cameras. Its address and login are entered once: every camera with
 * this NVR's id in [Camera.nvrId] takes them from here (see [CameraData.normalized]).
 */
data class Nvr(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    /** A preset brand: the channels of [Brand.CUSTOM] could not be told apart. */
    val brand: Brand,
    val host: String,
    val port: Int = RtspUrl.DEFAULT_PORT,
    val username: String = "",
    val password: String = "",
    val firstChannel: Int = Camera.MIN_CHANNEL,
    val lastChannel: Int = DEFAULT_LAST_CHANNEL,
) {
    val channels: IntRange get() = firstChannel..lastChannel

    /** A playable camera for one channel of this NVR. */
    fun camera(channel: Int, name: String = this.name, groupId: String? = null) =
        connect(Camera(name = name, brand = brand, channel = channel, groupId = groupId))

    /** [camera] as a channel of this NVR, with the NVR's address and login. */
    fun connect(camera: Camera) = camera.copy(
        nvrId = id,
        brand = brand,
        host = host,
        port = port,
        username = username,
        password = password,
    )

    /** True when both are the same recorder: the same brand, address and port, whatever the login. */
    fun isSameDevice(brand: Brand, host: String, port: Int): Boolean =
        this.brand == brand && this.port == port && this.host.trim().equals(host.trim(), ignoreCase = true)

    companion object {
        const val DEFAULT_LAST_CHANNEL = 8
    }
}

/** Where the cameras of channels added to an NVR go. */
sealed interface ChannelGroup {
    data object None : ChannelGroup
    data class Existing(val id: String) : ChannelGroup

    /** A new group with the NVR's name, created only when a channel is added. */
    data object NamedAfterNvr : ChannelGroup
}

/**
 * Everything the app saves about cameras. Changes return a new value, so a change that touches
 * cameras, groups and NVRs together is saved in one piece.
 */
data class CameraData(
    val cameras: List<Camera> = emptyList(),
    val groups: List<CameraGroup> = emptyList(),
    val nvrs: List<Nvr> = emptyList(),
) {

    fun camerasOf(nvrId: String): List<Camera> = cameras.filter { it.nvrId == nvrId }

    /**
     * Cameras in display order, with every NVR channel carrying its NVR's address and login, and
     * every NVR's channel range holding all of its cameras.
     */
    fun normalized(): CameraData {
        val byId = nvrs.associateBy { it.id }
        val connected = cameras.map { camera ->
            if (camera.nvrId == null) camera else byId[camera.nvrId]?.connect(camera) ?: camera.copy(nvrId = null)
        }
        val widened = nvrs.map { nvr ->
            val used = connected.filter { it.nvrId == nvr.id }.map { it.channel }
            nvr.copy(
                firstChannel = minOf(nvr.firstChannel, used.minOrNull() ?: nvr.firstChannel),
                lastChannel = maxOf(nvr.lastChannel, used.maxOrNull() ?: nvr.lastChannel),
            )
        }
        return CameraData(orderByGroup(connected, groups), groups, widened)
    }

    /** True when other NVRs or single cameras were set up with the same address as [nvr]. */
    fun hasOthersOnDeviceOf(nvr: Nvr): Boolean =
        nvrs.any { it.isOtherEntryOf(nvr) } || cameras.any { it.isSingleCameraOn(nvr) }

    private fun Nvr.isOtherEntryOf(nvr: Nvr) = id != nvr.id && isSameDevice(nvr.brand, nvr.host, nvr.port)

    private fun Camera.isSingleCameraOn(nvr: Nvr) = nvrId == null && usesChannel && nvr.isSameDevice(brand, host, port)

    /** The cameras deleted when [nvr] is saved with its present channel range. */
    fun camerasOutsideRange(nvr: Nvr): List<Camera> = camerasOf(nvr.id).filter { it.channel !in nvr.channels }

    /**
     * Saves [nvr], new or changed, and makes its cameras match its channel range and [shownChannels]:
     *
     * - a camera outside the range is deleted;
     * - a camera on a channel that is off is hidden from the live view, keeping its name and place;
     * - a channel that is on and has no camera yet gets one, in [newChannelsGroup].
     *
     * With [combine], the other entries of the same device (see [hasOthersOnDeviceOf]) become part
     * of this NVR, keeping their names, groups and shown or hidden state.
     */
    fun withNvr(nvr: Nvr, shownChannels: Set<Int>, newChannelsGroup: ChannelGroup, combine: Boolean): CameraData {
        val combinedNvrs = if (combine) nvrs.filter { it.isOtherEntryOf(nvr) }.mapTo(HashSet()) { it.id } else emptySet()
        val shownNow = camerasOf(nvr.id).filter { !it.hiddenFromLive }.mapTo(HashSet()) { it.channel }
        val kept = cameras.mapNotNull { camera ->
            when {
                camera.nvrId == nvr.id && camera.channel !in nvr.channels -> null
                camera.nvrId == nvr.id && camera.channel !in shownChannels -> camera.copy(hiddenFromLive = true)
                camera.nvrId == nvr.id && camera.channel !in shownNow -> camera.copy(hiddenFromLive = false)
                camera.nvrId in combinedNvrs || (combine && camera.isSingleCameraOn(nvr)) -> camera.copy(nvrId = nvr.id)
                else -> camera
            }
        }
        val present = kept.filter { it.nvrId == nvr.id }.mapTo(HashSet()) { it.channel }
        val missing = nvr.channels.filter { it in shownChannels && it !in present }

        val target = when (newChannelsGroup) {
            ChannelGroup.None -> null
            is ChannelGroup.Existing -> groups.firstOrNull { it.id == newChannelsGroup.id }
            ChannelGroup.NamedAfterNvr -> CameraGroup(name = nvr.name).takeIf { missing.isNotEmpty() }
        }
        val names = channelNames(missing, nvr, target, kept.filter { it.groupId == target?.id }.map { it.name })
        val added = missing.mapIndexed { index, channel -> nvr.camera(channel, names[index], target?.id) }

        return CameraData(
            cameras = kept + added,
            groups = if (target == null || target in groups) groups else groups + target,
            nvrs = (if (nvrs.any { it.id == nvr.id }) nvrs.map { if (it.id == nvr.id) nvr else it } else nvrs + nvr)
                .filterNot { it.id in combinedNvrs },
        ).normalized()
    }

    /**
     * Names for cameras added on [channels]. In a group they are the group's automatic names,
     * numbered like the channels unless one of those numbers is taken.
     */
    private fun channelNames(channels: List<Int>, nvr: Nvr, group: CameraGroup?, existingNames: List<String>): List<String> {
        if (group == null) return channels.map { "${nvr.name} $it" }
        val taken = existingNames.mapNotNull { CameraNaming.automaticNumber(it, group.name) }
        val offset = taken.maxOrNull() ?: 0
        return if (channels.none { it in taken }) {
            channels.map { CameraNaming.name(group.name, it) }
        } else {
            channels.indices.map { CameraNaming.name(group.name, offset + it + 1) }
        }
    }

    /** Deletes the NVR and its cameras. */
    fun withoutNvr(id: String) = copy(cameras = cameras.filterNot { it.nvrId == id }, nvrs = nvrs.filterNot { it.id == id })

    /**
     * Turns single cameras that share a brand, address, port and login into the channels of an NVR,
     * for camera lists saved before NVRs existed. Cameras with a custom URL stay as they are,
     * because their address is part of that URL.
     */
    fun withNvrsFromSharedAddresses(): CameraData {
        data class Connection(val brand: Brand, val host: String, val port: Int, val username: String, val password: String)

        val shared = cameras
            .filter { it.nvrId == null && it.usesChannel && it.host.isNotBlank() }
            .groupBy { Connection(it.brand, it.host.trim().lowercase(), it.port, it.username, it.password) }
            .values
            .filter { channels -> channels.distinctBy { it.channel }.size > 1 }
        if (shared.isEmpty()) return this

        val allNvrs = nvrs.toMutableList()
        val nvrOfCamera = HashMap<String, String>()
        for (channels in shared) {
            val first = channels.first()
            val nvr = Nvr(
                name = nextNvrName(first.brand, allNvrs),
                brand = first.brand,
                host = first.host.trim(),
                port = first.port,
                username = first.username,
                password = first.password,
                firstChannel = channels.minOf { it.channel },
                lastChannel = channels.maxOf { it.channel },
            )
            allNvrs += nvr
            channels.forEach { nvrOfCamera[it.id] = nvr.id }
        }
        return copy(
            cameras = cameras.map { camera -> nvrOfCamera[camera.id]?.let { camera.copy(nvrId = it) } ?: camera },
            nvrs = allNvrs,
        ).normalized()
    }

    companion object {
        /** "Reolink NVR", then "Reolink NVR 2" and so on. */
        fun nextNvrName(brand: Brand, nvrs: List<Nvr>): String {
            val base = "${brand.shortName} NVR"
            val taken = nvrs.mapTo(HashSet()) { it.name }
            return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { it !in taken }
        }
    }
}
