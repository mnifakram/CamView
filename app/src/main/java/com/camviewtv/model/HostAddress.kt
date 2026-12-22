package com.camviewtv.model

/** Checks on the address typed for a camera: an IPv4 address on the remote's number pad, or a host name. */
object HostAddress {

    /** True for a dotted IPv4 address such as 192.168.1.64: four numbers from 0 to 255, without leading zeros. */
    fun isIpv4(text: String): Boolean {
        val parts = text.split('.')
        return parts.size == 4 && parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it in '0'..'9' } &&
                !(part.length > 1 && part.startsWith('0')) && part.toInt() <= 255
        }
    }

    /** True when [text] cannot be typed on the number pad, so it is edited as a host name. */
    fun needsLetters(text: String): Boolean = text.any { it !in '0'..'9' && it != '.' }
}
