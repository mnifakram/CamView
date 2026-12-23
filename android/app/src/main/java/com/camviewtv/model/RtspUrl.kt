package com.camviewtv.model

/**
 * Builds and parses RTSP URLs.
 *
 * Credentials are always kept out of stored URLs and injected (percent-encoded) only when a URL is
 * handed to the player, so passwords containing `@`, `:`, `/` or `#` work and are never shown on
 * screen.
 */
object RtspUrl {

    const val DEFAULT_PORT = 554

    /** A URL split into its credentials and the credential-free remainder. */
    data class Parsed(val url: String, val username: String, val password: String)

    fun build(host: String, port: Int, pathAndQuery: String, username: String, password: String): String {
        val hostPart = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val portPart = if (port == DEFAULT_PORT) "" else ":$port"
        val path = if (pathAndQuery.startsWith("/")) pathAndQuery else "/$pathAndQuery"
        return "rtsp://${userInfo(username, password)}$hostPart$portPart$path"
    }

    /** Adds credentials to a credential-free `rtsp://` or `rtsps://` URL. */
    fun withCredentials(url: String, username: String, password: String): String {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return url
        val afterScheme = schemeEnd + 3
        return url.substring(0, afterScheme) + userInfo(username, password) + url.substring(afterScheme)
    }

    /**
     * Splits credentials out of a URL the user typed or pasted, such as
     * `rtsp://admin:p@ss@192.168.1.10:554/stream`. The last `@` ends the user info, so an unencoded
     * `@` or `/` in a password is handled (camera stream paths never contain `@`).
     * Percent-encoded credentials are decoded.
     */
    fun parse(input: String): Parsed {
        val url = input.trim()
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return Parsed(url, "", "")
        val authorityStart = schemeEnd + 3
        val rest = url.substring(authorityStart)
        val at = rest.lastIndexOf('@')
        if (at < 0) return Parsed(url, "", "")
        val userInfo = rest.substring(0, at)
        val colon = userInfo.indexOf(':')
        val user = if (colon >= 0) userInfo.substring(0, colon) else userInfo
        val pass = if (colon >= 0) userInfo.substring(colon + 1) else ""
        val clean = url.substring(0, authorityStart) + rest.substring(at + 1)
        return Parsed(clean, percentDecode(user), percentDecode(pass))
    }

    fun isRtsp(url: String): Boolean {
        val lower = url.trim().lowercase()
        val schemeLength = when {
            lower.startsWith("rtsp://") -> "rtsp://".length
            lower.startsWith("rtsps://") -> "rtsps://".length
            else -> return false
        }
        return lower.length > schemeLength
    }

    /** Replaces the password in a URL with asterisks, for display. */
    fun redact(url: String): String {
        val parsed = parse(url)
        if (parsed.username.isEmpty() && parsed.password.isEmpty()) return url
        val schemeEnd = parsed.url.indexOf("://") + 3
        val secret = if (parsed.password.isEmpty()) "" else ":****"
        return parsed.url.substring(0, schemeEnd) + parsed.username + secret + "@" + parsed.url.substring(schemeEnd)
    }

    private fun userInfo(username: String, password: String): String = when {
        username.isEmpty() && password.isEmpty() -> ""
        password.isEmpty() -> "${percentEncode(username)}@"
        else -> "${percentEncode(username)}:${percentEncode(password)}@"
    }

    /** RFC 3986 percent-encoding that keeps only unreserved characters. */
    fun percentEncode(value: String): String {
        val out = StringBuilder()
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val c = byte.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '.' || ch == '_' || ch == '~') {
                out.append(ch)
            } else {
                out.append('%').append(HEX[c shr 4]).append(HEX[c and 0x0F])
            }
        }
        return out.toString()
    }

    fun percentDecode(value: String): String {
        if (!value.contains('%')) return value
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '%' && i + 2 < value.length) {
                val hi = Character.digit(value[i + 1], 16)
                val lo = Character.digit(value[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    bytes.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            bytes.write(ch.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return bytes.toString("UTF-8")
    }

    private val HEX = "0123456789ABCDEF".toCharArray()
}
