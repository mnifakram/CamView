package com.camviewtv.model

import java.util.UUID

/** A named set of cameras (for example "Warehouse"), used to choose what the live view shows. */
data class CameraGroup(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
)

/**
 * The cameras the live view shows, in channel order: those in any of [selectedGroupIds] (every
 * camera when none is selected), except cameras hidden from the live view one by one.
 * Selected ids of groups that no longer exist are ignored.
 */
fun camerasForLiveView(cameras: List<Camera>, groups: List<CameraGroup>, selectedGroupIds: Set<String>): List<Camera> {
    val active = activeGroupIds(groups, selectedGroupIds)
    return cameras.filter { !it.hiddenFromLive && (active.isEmpty() || it.groupIds.any(active::contains)) }
}

/** The [selectedGroupIds] that still name an existing group. */
fun activeGroupIds(groups: List<CameraGroup>, selectedGroupIds: Set<String>): Set<String> =
    groups.mapNotNullTo(LinkedHashSet()) { group -> group.id.takeIf { it in selectedGroupIds } }
