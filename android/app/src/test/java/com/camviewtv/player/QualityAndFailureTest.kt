package com.camviewtv.player

import com.camviewtv.model.StreamKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QualityAndFailureTest {

    @Test
    fun streamChoicePerMode() {
        assertEquals(StreamKind.SUB, QualityMode.FLUENT.preferredStream(1))
        assertEquals(StreamKind.SUB, QualityMode.FLUENT.preferredStream(16))
        assertEquals(StreamKind.MAIN, QualityMode.BALANCED.preferredStream(1))
        assertEquals(StreamKind.SUB, QualityMode.BALANCED.preferredStream(4))
        assertEquals(StreamKind.MAIN, QualityMode.CLEAR.preferredStream(16))
    }

    @Test
    fun unknownQualityIdIsBalanced() {
        assertEquals(QualityMode.BALANCED, QualityMode.fromId(null))
        assertEquals(QualityMode.CLEAR, QualityMode.fromId("clear"))
    }

    @Test
    fun rtspStatusMapping() {
        assertEquals(StreamFailure.Kind.AUTH, StreamFailure.fromRtspMessage("DESCRIBE 401").kind)
        assertEquals(StreamFailure.Kind.NOT_FOUND, StreamFailure.fromRtspMessage("DESCRIBE 404").kind)
        assertEquals(StreamFailure.Kind.BUSY, StreamFailure.fromRtspMessage("SETUP 453").kind)
        val other = StreamFailure.fromRtspMessage("PLAY 500")
        assertEquals(StreamFailure.Kind.OTHER, other.kind)
        assertEquals(500, other.rtspStatus)
        assertNull(StreamFailure.fromRtspMessage("garbled").rtspStatus)
    }

    @Test
    fun noPictureReasons() {
        fun reason(wasPlaying: Boolean = false, everPlayed: Boolean = false, nvr: Boolean = true, media: Boolean = false) =
            StreamFailure.noPicture(wasPlaying, everPlayed, nvr, media)

        assertEquals(StreamFailure.Kind.STALLED, reason(wasPlaying = true, everPlayed = true, media = true))
        // Video trickling in without ever completing a picture is a slow link, not an empty channel.
        assertEquals(StreamFailure.Kind.SLOW, reason(media = true))
        assertEquals(StreamFailure.Kind.EMPTY_CHANNEL, reason())
        assertEquals(StreamFailure.Kind.NO_VIDEO, reason(nvr = false))
        assertEquals(StreamFailure.Kind.NO_VIDEO, reason(everPlayed = true))
    }
}
