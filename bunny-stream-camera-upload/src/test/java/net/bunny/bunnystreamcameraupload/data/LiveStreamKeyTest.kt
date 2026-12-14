package net.bunny.bunnystreamcameraupload.data

import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.bunny.api.BunnyStreamConfig
import net.bunny.api.StreamApi
import net.bunny.api.collection.domain.CollectionRepository
import net.bunny.api.error.BunnyError
import net.bunny.api.error.BunnyResult
import net.bunny.api.livestream.domain.LiveStreamRepository
import net.bunny.api.livestream.domain.model.LiveStream
import net.bunny.api.model.LiveStreamStatus
import net.bunny.api.settings.domain.SettingsRepository
import net.bunny.api.settings.domain.model.PlayerSettings
import net.bunny.api.upload.VideoUploader
import net.bunny.api.video.domain.VideoRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A stream with no key yet gets one moments after creation, so the camera may retry it. A stream
 * auto-created by publishing with the library's stream key has an empty key and never gets one of
 * its own, so retrying would only burn the failover's attempts.
 */
class LiveStreamKeyTest {

    @Test
    fun `a stream whose key is not issued yet is worth retrying`() {
        val error = prepare(streamKey = null)

        assertTrue("expected InvalidState, was $error", error is BunnyError.InvalidState)
        assertEquals(false, error.isTerminal)
    }

    @Test
    fun `an auto-created stream with an empty key fails for good and says why`() {
        val error = prepare(streamKey = "")

        assertTrue("expected InvalidState, was $error", error is BunnyError.InvalidState)
        assertEquals(true, error.isTerminal)
        assertTrue(error.message, error.message.contains("library's stream key"))
    }

    private fun prepare(streamKey: String?): BunnyError {
        val repository = DefaultRecordingRepository(
            coroutineDispatcher = Dispatchers.Unconfined,
            sdk = { SdkWith(createdStream(streamKey)) },
        )
        val result = runBlocking { repository.prepareLiveBroadcast(LIBRARY_ID, STREAM_ID, ingestEndpoint = null) }
        return (result as? BunnyResult.Err)?.error ?: throw AssertionError("expected an error, was $result")
    }

    /** Only [liveStreamRepository] answers, and only `getLiveStream`: nothing else may be called. */
    private class SdkWith(stream: LiveStream) : StreamApi {
        override val config = BunnyStreamConfig(libraryId = LIBRARY_ID)
        override val liveStreamRepository: LiveStreamRepository = onlyGetLiveStream(stream)
        override val videoRepository: VideoRepository get() = untouched()
        override val collectionRepository: CollectionRepository get() = untouched()
        override val videoUploader: VideoUploader get() = untouched()
        override val tusVideoUploader: VideoUploader get() = untouched()
        override val settingsRepository: SettingsRepository get() = untouched()
        override suspend fun fetchPlayerSettings(
            libraryId: Long,
            videoId: String,
            token: String?,
            expires: Long?,
        ): BunnyResult<PlayerSettings> = untouched()
        override fun release() = Unit
    }

    private companion object {
        const val LIBRARY_ID = 694192L
        const val STREAM_ID = "stream"

        fun untouched(): Nothing = throw AssertionError("must not be reached")

        /**
         * A suspend function that returns without suspending hands its value straight back, so a
         * proxy can stand in for the whole interface without stubbing every method.
         */
        fun onlyGetLiveStream(stream: LiveStream): LiveStreamRepository = Proxy.newProxyInstance(
            LiveStreamRepository::class.java.classLoader,
            arrayOf(LiveStreamRepository::class.java),
        ) { _, method, _ ->
            if (method.name == "getLiveStream") BunnyResult.Ok(stream) else throw AssertionError(method.name)
        } as LiveStreamRepository

        fun createdStream(streamKey: String?) = LiveStream(
            id = STREAM_ID,
            videoLibraryId = LIBRARY_ID,
            title = "Test",
            description = null,
            category = null,
            collectionId = null,
            isPublic = false,
            status = LiveStreamStatus.CREATED,
            dateCreated = "2026-12-14T00:00:00Z",
            scheduledStartTime = null,
            scheduledEndTime = null,
            startedAt = null,
            endedAt = null,
            durationSeconds = null,
            streamKey = streamKey,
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
            rtmpOutputs = emptyList(),
            preStreamTrailerVideoId = null,
            primaryIngestUrl = null,
            backupIngestUrl = null,
        )
    }
}
