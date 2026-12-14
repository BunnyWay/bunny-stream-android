package net.bunny.api.livestream.domain.model

import net.bunny.api.model.LiveStreamStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamKeyRedactionTest {

    @Test
    fun `an output shows its endpoint but not its key`() {
        val text = RtmpOutput("rtmp://out.example/live", SECRET).toString()

        assertEquals("RtmpOutput(endpoint=rtmp://out.example/live, streamKey=***)", text)
        assertEquals("RtmpOutput(endpoint=null, streamKey=null)", RtmpOutput(null, null).toString())
    }

    @Test
    fun `a stream hides its own key and its outputs' keys`() {
        val text = STREAM.toString()

        assertFalse(text, text.contains(SECRET))
        assertFalse(text, text.contains(OUTPUT_SECRET))
        assertTrue(text, text.contains("streamKey=***"))
        assertTrue(text, text.contains("title=Title"))
        assertTrue(text, text.contains("autoStartOnIngestDetected=false"))
    }

    @Test
    fun `an auto-created stream's empty key stays visibly empty`() {
        assertTrue(STREAM.copy(streamKey = "").toString().contains("streamKey=,"))
    }

    @Test
    fun `requests and patches holding outputs do not leak their keys`() {
        val outputs = listOf(RtmpOutput("rtmp://out.example/live", OUTPUT_SECRET))

        val request = LiveStreamCreateRequest(title = "Title", rtmpOutputs = outputs).toString()
        val patch = LiveStreamPatch { outputs(outputs) }.toString()

        assertFalse(request, request.contains(OUTPUT_SECRET))
        assertFalse(patch, patch.contains(OUTPUT_SECRET))
    }

    @Test
    fun `equality still compares the keys`() {
        assertFalse(RtmpOutput("rtmp://a", "one") == RtmpOutput("rtmp://a", "two"))
        assertFalse(STREAM == STREAM.copy(streamKey = "other"))
    }

    private companion object {
        const val SECRET = "secret-stream-key"
        const val OUTPUT_SECRET = "secret-output-key"

        val STREAM = LiveStream(
            id = "id",
            videoLibraryId = 1,
            title = "Title",
            description = null,
            category = null,
            collectionId = null,
            isPublic = true,
            status = LiveStreamStatus.CREATED,
            dateCreated = "2026-12-01T10:00:00",
            scheduledStartTime = null,
            scheduledEndTime = null,
            startedAt = null,
            endedAt = null,
            durationSeconds = null,
            streamKey = SECRET,
            playbackUrlHls = null,
            dvrEnabled = false,
            dvrWindowSeconds = null,
            recordVod = false,
            availableResolutions = null,
            width = null,
            height = null,
            framerate = null,
            ingestRegion = null,
            peakConcurrentViewers = null,
            totalViewerSeconds = null,
            thumbnailFileName = null,
            thumbnailUpdatedAt = null,
            enableCountdown = null,
            rtmpOutputs = listOf(RtmpOutput("rtmp://out.example/live", OUTPUT_SECRET)),
            preStreamTrailerVideoId = null,
            primaryIngestUrl = null,
            backupIngestUrl = null,
            streamType = LiveStreamType.EVENT,
            autoStartOnIngestDetected = false,
        )
    }
}
