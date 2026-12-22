package com.camviewtv.player

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class RtspMessageNormalizingInputStreamTest {

    private fun bytes(text: String) = text.toByteArray(Charsets.ISO_8859_1)

    private fun describeResponse(sdp: String) =
        "RTSP/1.0 200 OK\r\nCSeq: 3\r\nContent-Type: application/sdp\r\nContent-Length: ${sdp.length}\r\n\r\n$sdp"

    /** Reads everything back in small, uneven chunks, the way a socket delivers it. */
    private fun readAll(input: ByteArray): ByteArray {
        val stream = RtspMessageNormalizingInputStream(ByteArrayInputStream(input))
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(7)
        while (true) {
            val n = stream.read(chunk, 0, chunk.size)
            if (n == -1) break
            out.write(chunk, 0, n)
        }
        return out.toByteArray()
    }

    @Test
    fun mixedLineEndingsInDescriptionAreRepaired() {
        // As sent by a Reolink NVR: one attribute ends with a bare LF.
        val sdp = "v=0\r\nm=video 0 RTP/AVP 96\r\na=framerate:25.000\na=control:trackID=1\r\n"
        val fixedSdp = "v=0\r\nm=video 0 RTP/AVP 96\r\na=framerate:25.000\r\na=control:trackID=1\r\n"
        assertEquals(describeResponse(fixedSdp), String(readAll(bytes(describeResponse(sdp))), Charsets.ISO_8859_1))
    }

    @Test
    fun wellFormedMessagesPassThroughUnchanged() {
        val crlf = describeResponse("v=0\r\na=control:trackID=1\r\n")
        val lfOnly = describeResponse("v=0\na=control:trackID=1\n")
        val noBody = "RTSP/1.0 200 OK\r\nCSeq: 1\r\nPublic: OPTIONS, DESCRIBE\r\n\r\n"
        for (message in listOf(crlf, lfOnly, noBody)) {
            assertArrayEquals(bytes(message), readAll(bytes(message)))
        }
    }

    @Test
    fun interleavedVideoBytesAreNeverAltered() {
        // A payload full of the bytes the repair would touch, between two text messages.
        val payload = byteArrayOf(0x0A, 0x0D, 0x0A, 0x24, 0x0A, 0x00, 0x7F)
        val frame = byteArrayOf(0x24, 0x00, 0x00, payload.size.toByte()) + payload
        val sdp = "v=0\r\na=x:1\na=y:2\r\n"
        val input = bytes(describeResponse(sdp)) + frame + bytes("RTSP/1.0 200 OK\r\nCSeq: 5\r\n\r\n")
        val expected = bytes(describeResponse("v=0\r\na=x:1\r\na=y:2\r\n")) + frame + bytes("RTSP/1.0 200 OK\r\nCSeq: 5\r\n\r\n")
        assertArrayEquals(expected, readAll(input))
    }

    @Test
    fun uniformBodiesAreReturnedAsIs() {
        val body = bytes("a\r\nb\r\n")
        assertSame(body, RtspLineEndings.normalize(body))
    }
}
