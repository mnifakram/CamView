package com.camviewtv.model

import java.util.UUID

/**
 * A named set of cameras, such as "Administration". Every camera belongs to at most one group;
 * groups give the order of the camera list and of the live view.
 */
data class CameraGroup(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    /** Hides all of the group's cameras from the live view, whatever their own setting. */
    val hiddenFromLive: Boolean = false,
)

/**
 * The cameras in display order: group by group, in group order, keeping the saved order inside a
 * group, then the cameras that are in no group (or in a group that no longer exists).
 */
fun orderByGroup(cameras: List<Camera>, groups: List<CameraGroup>): List<Camera> {
    val known = groups.mapTo(HashSet()) { it.id }
    val byGroup = cameras.groupBy { it.groupId?.takeIf(known::contains) }
    return groups.flatMap { byGroup[it.id].orEmpty() } + byGroup[null].orEmpty()
}

/** The cameras the live view shows, in display order: shown cameras whose group is shown too. */
fun camerasForLiveView(cameras: List<Camera>, groups: List<CameraGroup>): List<Camera> {
    val hiddenGroups = groups.filter { it.hiddenFromLive }.mapTo(HashSet()) { it.id }
    return orderByGroup(cameras, groups).filter { !it.hiddenFromLive && it.groupId !in hiddenGroups }
}

/**
 * Automatic camera names: the group name and a number, "Administration 1", "Administration 2".
 * A camera keeps following its group (renamed with it, renumbered when moved) for as long as it
 * has its automatic name; a name the user typed is never changed.
 */
object CameraNaming {

    /** The number in [name] when it is an automatic name for [groupName], or null. */
    fun automaticNumber(name: String, groupName: String): Int? {
        val prefix = "$groupName "
        if (!name.startsWith(prefix)) return null
        val digits = name.substring(prefix.length)
        if (digits.isEmpty() || digits.length > MAX_DIGITS || !digits.all { it in '0'..'9' } || digits.startsWith('0')) return null
        return digits.toInt()
    }

    /** The next automatic name in a group whose cameras are named [existingNames]: one above the highest. */
    fun nextName(groupName: String, existingNames: Collection<String>): String {
        val highest = existingNames.mapNotNull { automaticNumber(it, groupName) }.maxOrNull() ?: 0
        return name(groupName, highest + 1)
    }

    fun name(groupName: String, number: Int): String = "$groupName $number"

    private const val MAX_DIGITS = 6
}
