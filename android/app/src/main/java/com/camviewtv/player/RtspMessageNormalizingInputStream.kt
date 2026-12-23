package com.camviewtv.player

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/**
 * Passes an RTSP control connection through unchanged, except that the body of a text message
 * (such as the stream description returned by DESCRIBE) gets its line endings repaired by
 * [RtspLineEndings.normalize], with Content-Length adjusted to match.
 *
 * Media3 splits a body on CRLF whenever it contains one, so a body that mixes CRLF and bare LF
 * (as Reolink cameras send) yields merged lines and the stream is rejected as malformed.
 *
 * Interleaved RTP/RTCP frames ('$', channel, 16-bit length, payload) are passed through
 * byte for byte.
 */
internal class RtspMessageNormalizingInputStream(private val source: InputStream) : InputStream() {

    private var pending = ByteArray(0)
    private var pendingPos = 0
    private var rawRemaining = 0

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 0xFF
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (pendingPos < pending.size) return copyPending(buffer, offset, length)
        if (rawRemaining > 0) {
            val count = source.read(buffer, offset, minOf(length, rawRemaining))
            if (count > 0) rawRemaining -= count
            return count
        }
        val first = source.read()
        if (first == -1) return -1
        pending = if (first == INTERLEAVED_MAGIC) readInterleavedHeader(first) else readTextMessage(first)
        pendingPos = 0
        return copyPending(buffer, offset, length)
    }

    override fun available(): Int {
        val raw = if (rawRemaining > 0) minOf(source.available(), rawRemaining) else 0
        return pending.size - pendingPos + raw
    }

    override fun close() = source.close()

    private fun copyPending(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = minOf(length, pending.size - pendingPos)
        System.arraycopy(pending, pendingPos, buffer, offset, count)
        pendingPos += count
        return count
    }

    /** Returns the 4-byte frame header; the payload is then streamed through untouched. */
    private fun readInterleavedHeader(magic: Int): ByteArray {
        val rest = readFully(3)
        rawRemaining = ((rest[1].toInt() and 0xFF) shl 8) or (rest[2].toInt() and 0xFF)
        return byteArrayOf(magic.toByte()) + rest
    }

    private fun readTextMessage(first: Int): ByteArray {
        val head = java.io.ByteArrayOutputStream()
        head.write(first)
        var previous = first
        var lineLength = if (first == LF) 0 else 1
        while (true) {
            val next = source.read()
            if (next == -1) throw EOFException("Connection closed inside an RTSP message")
            head.write(next)
            if (head.size() > MAX_HEADER_BYTES) throw IOException("RTSP message header too large")
            if (next == LF) {
                if (lineLength == 0 || (lineLength == 1 && previous == CR)) break
                lineLength = 0
            } else {
                lineLength++
            }
            previous = next
        }
        val headText = String(head.toByteArray(), Charsets.ISO_8859_1)
        val contentLength = CONTENT_LENGTH.find(headText)?.groupValues?.get(2)?.toIntOrNull() ?: 0
        if (contentLength !in 0..MAX_BODY_BYTES) throw IOException("RTSP message body too large: $contentLength")
        if (contentLength == 0) return head.toByteArray()

        val body = readFully(contentLength)
        val normalized = RtspLineEndings.normalize(body)
        if (normalized === body) return head.toByteArray() + body
        val fixedHead = CONTENT_LENGTH.replace(headText) { "${it.groupValues[1]}${normalized.size}" }
        return fixedHead.toByteArray(Charsets.ISO_8859_1) + normalized
    }

    private fun readFully(count: Int): ByteArray {
        val bytes = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = source.read(bytes, read, count - read)
            if (n == -1) throw EOFException("Connection closed inside an RTSP message")
            read += n
        }
        return bytes
    }

    private companion object {
        const val INTERLEAVED_MAGIC = '$'.code
        const val CR = '\r'.code
        const val LF = '\n'.code
        const val MAX_HEADER_BYTES = 64 * 1024
        const val MAX_BODY_BYTES = 1024 * 1024
        val CONTENT_LENGTH = Regex("(?im)^(content-length[ \\t]*:[ \\t]*)(\\d+)")
    }
}

internal object RtspLineEndings {
    /**
     * When [body] mixes CRLF and bare LF line endings, returns a copy with every bare LF turned
     * into CRLF. Otherwise returns [body] itself (uniform endings are parsed correctly).
     */
    fun normalize(body: ByteArray): ByteArray {
        var hasCrLf = false
        var hasBareLf = false
        for (i in body.indices) {
            if (body[i] != LF) continue
            if (i > 0 && body[i - 1] == CR) hasCrLf = true else hasBareLf = true
        }
        if (!hasCrLf || !hasBareLf) return body
        val out = java.io.ByteArrayOutputStream(body.size + 16)
        for (i in body.indices) {
            if (body[i] == LF && (i == 0 || body[i - 1] != CR)) out.write(CR.toInt())
            out.write(body[i].toInt())
        }
        return out.toByteArray()
    }

    private const val CR = '\r'.code.toByte()
    private const val LF = '\n'.code.toByte()
}
