package net.bunny.android.demo.livestream

import net.bunny.api.livestream.domain.model.LiveStream
import net.bunny.api.livestream.domain.model.LiveStreamCreateRequest
import net.bunny.api.livestream.domain.model.LiveStreamPatch
import net.bunny.api.livestream.domain.model.LiveStreamType
import net.bunny.api.livestream.domain.model.RtmpOutput
import net.bunny.api.model.LiveStreamStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveStreamEditPatchTest {

    @Test
    fun `an unchanged form sends nothing, whatever the time format`() {
        assertEquals(LiveStreamPatch {}, editPatch(STORED, formOf(STORED)))
    }

    @Test
    fun `the empty output slots older streams come back with are not a change`() {
        val stored = STORED.copy(rtmpOutputs = List(4) { RtmpOutput(null, null) })

        assertEquals(LiveStreamPatch {}, editPatch(stored, formOf(stored).copy(rtmpOutputs = null)))
        assertEquals(
            LiveStreamPatch { outputs(listOf(RtmpOutput("rtmp://out.example/live", null))) },
            editPatch(stored, formOf(stored).copy(rtmpOutputs = listOf(RtmpOutput("rtmp://out.example/live", null)))),
        )
    }

    @Test
    fun `a running stream's end time can be moved or cleared alone`() {
        val running = STORED.copy(status = LiveStreamStatus.RUNNING, scheduledEndTime = "2026-12-05T20:00:00")

        assertEquals(
            LiveStreamPatch { scheduledEndTime("2026-12-05T21:30:00Z") },
            editPatch(running, formOf(running).copy(scheduledEndTime = "2026-12-05T21:30:00Z")),
        )
        assertEquals(
            LiveStreamPatch { scheduledEndTime(null) },
            editPatch(running, formOf(running).copy(scheduledEndTime = null)),
        )
    }

    @Test
    fun `a running stream only sends the title, description and end time`() {
        val running = STORED.copy(status = LiveStreamStatus.RUNNING, description = "about")

        val patch = editPatch(
            running,
            formOf(running).copy(
                title = "New title",
                description = null,
                scheduledEndTime = "2026-12-05T21:30:00Z",
                // Changed before the stream went live; the API would refuse them now.
                isPublic = false,
                dvrEnabled = true,
                recordVod = true,
                preStreamTrailerVideoId = "trailer",
                rtmpOutputs = listOf(RtmpOutput("rtmp://out.example/live", "key")),
            ),
            lock = EditLock.RUNNING,
        )

        assertEquals(
            LiveStreamPatch {
                title("New title")
                description(null)
                scheduledEndTime("2026-12-05T21:30:00Z")
            },
            patch,
        )
    }

    @Test
    fun `with an encoder connected the type, DVR, recording and outputs are left out`() {
        val preview = STORED.copy(status = LiveStreamStatus.PREVIEW)

        val patch = editPatch(
            preview,
            formOf(preview).copy(
                title = "New title",
                isPublic = false,
                autoStartOnIngestDetected = true,
                preStreamTrailerVideoId = "trailer",
                // Changed before the encoder connected; the API would refuse them now.
                streamType = LiveStreamType.CHANNEL,
                recordVod = true,
                dvrEnabled = true,
                dvrWindowSeconds = 600,
                rtmpOutputs = listOf(RtmpOutput("rtmp://out.example/live", "key")),
            ),
            lock = EditLock.ENCODER_CONNECTED,
        )

        assertEquals(
            LiveStreamPatch {
                title("New title")
                isPublic(false)
                autoStartOnIngestDetected(true)
                preStreamTrailerVideoId("trailer")
            },
            patch,
        )
    }

    @Test
    fun `a preview stream always counts as connected, and the ingest adds an early encoder`() {
        val preview = STORED.copy(status = LiveStreamStatus.PREVIEW)

        assertEquals(EditLock.RUNNING, editLock(STORED.copy(status = LiveStreamStatus.RUNNING), encoderConnected = true))
        assertEquals(EditLock.ENCODER_CONNECTED, editLock(preview, encoderConnected = null))
        // The ingest status can lag behind, so it never unlocks a preview stream.
        assertEquals(EditLock.ENCODER_CONNECTED, editLock(preview, encoderConnected = false))
        // A scheduled stream keeps its status while an encoder publishes early.
        assertEquals(EditLock.ENCODER_CONNECTED, editLock(STORED, encoderConnected = true))
        assertEquals(EditLock.NONE, editLock(STORED, encoderConnected = null))
        assertEquals(EditLock.NONE, editLock(null, encoderConnected = null))
    }

    @Test
    fun `emptied fields are removed, and removing the start leaves the countdown to the server`() {
        val stored = STORED.copy(
            description = "about",
            preStreamTrailerVideoId = "trailer",
            rtmpOutputs = listOf(RtmpOutput("rtmp://out.example/live", "key")),
        )

        val patch = editPatch(
            stored,
            formOf(stored).copy(
                description = null,
                scheduledStartTime = null,
                enableCountdown = null,
                preStreamTrailerVideoId = null,
                rtmpOutputs = null,
            ),
        )

        assertEquals(
            LiveStreamPatch {
                description(null)
                scheduledStartTime(null)
                preStreamTrailerVideoId(null)
                outputs(null)
            },
            patch,
        )
    }

    @Test
    fun `switching to a channel sends the type with the VOD switch`() {
        val event = STORED.copy(recordVod = true)

        assertEquals(
            LiveStreamPatch {
                streamType(LiveStreamType.CHANNEL)
                recordVod(false)
            },
            editPatch(event, formOf(event).copy(streamType = LiveStreamType.CHANNEL, recordVod = false)),
        )
    }

    @Test
    fun `a stream without the auto-start flag is not changed by the editor's off switch`() {
        val running = STORED.copy(status = LiveStreamStatus.RUNNING, autoStartOnIngestDetected = null)

        assertEquals(
            LiveStreamPatch {},
            editPatch(running, formOf(running).copy(autoStartOnIngestDetected = false)),
        )
        assertEquals(
            LiveStreamPatch { autoStartOnIngestDetected(true) },
            editPatch(STORED.copy(autoStartOnIngestDetected = null), formOf(STORED).copy(autoStartOnIngestDetected = true)),
        )
    }

    @Test
    fun `times compare as moments`() {
        assertTrue(sameInstant("2026-12-02T16:03:00", "2026-12-02T16:03:00Z"))
        assertTrue(sameInstant("2026-12-02T16:03:00.000Z", "2026-12-02T16:03:00Z"))
        assertTrue(sameInstant(null, " "))
        assertFalse(sameInstant("2026-12-02T16:03:00", "2026-12-02T16:04:00Z"))
        assertFalse(sameInstant(null, "2026-12-02T16:03:00Z"))
    }

    private fun formOf(stream: LiveStream) = LiveStreamCreateRequest(
        title = stream.title,
        description = stream.description,
        collectionId = stream.collectionId?.takeIf { it.isNotBlank() },
        isPublic = stream.isPublic,
        // The editor writes UTC with a Z; the API answered without one.
        scheduledStartTime = stream.scheduledStartTime?.let { "${it}Z" },
        scheduledEndTime = stream.scheduledEndTime?.let { "${it}Z" },
        dvrEnabled = stream.dvrEnabled,
        dvrWindowSeconds = stream.dvrWindowSeconds,
        recordVod = stream.recordVod,
        enableCountdown = stream.enableCountdown,
        preStreamTrailerVideoId = stream.preStreamTrailerVideoId,
        rtmpOutputs = stream.rtmpOutputs.ifEmpty { null },
        streamType = stream.streamType,
        autoStartOnIngestDetected = stream.autoStartOnIngestDetected,
    )

    private companion object {
        val STORED = LiveStream(
            id = "id",
            videoLibraryId = 1,
            title = "Title",
            description = null,
            category = null,
            collectionId = "",
            isPublic = true,
            status = LiveStreamStatus.SCHEDULED,
            dateCreated = "2026-12-01T10:00:00",
            scheduledStartTime = "2026-12-05T18:00:00",
            scheduledEndTime = null,
            startedAt = null,
            endedAt = null,
            durationSeconds = null,
            streamKey = null,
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
            enableCountdown = true,
            rtmpOutputs = emptyList(),
            preStreamTrailerVideoId = null,
            primaryIngestUrl = null,
            backupIngestUrl = null,
            streamType = LiveStreamType.EVENT,
            autoStartOnIngestDetected = false,
        )
    }
}
