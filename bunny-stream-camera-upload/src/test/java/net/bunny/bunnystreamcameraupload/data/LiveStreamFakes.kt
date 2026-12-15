package net.bunny.bunnystreamcameraupload.data

import java.lang.reflect.Proxy
import net.bunny.api.BunnyStreamConfig
import net.bunny.api.StreamApi
import net.bunny.api.collection.domain.CollectionRepository
import net.bunny.api.error.BunnyResult
import net.bunny.api.livestream.domain.LiveStreamRepository
import net.bunny.api.livestream.domain.model.LiveIngestEndpoints
import net.bunny.api.livestream.domain.model.LiveStream
import net.bunny.api.model.LiveStreamStatus
import net.bunny.api.settings.domain.SettingsRepository
import net.bunny.api.settings.domain.model.PlayerSettings
import net.bunny.api.upload.VideoUploader
import net.bunny.api.video.domain.VideoRepository

internal const val LIBRARY_ID = 694192L
internal const val STREAM_ID = "stream"

/** An SDK whose only working call is `liveStreamRepository.getLiveStream`, answering [stream]. */
internal class SdkWith(stream: LiveStream) : StreamApi {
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

private fun untouched(): Nothing = throw AssertionError("must not be reached")

/**
 * A suspend function that returns without suspending hands its value straight back, so a proxy can
 * stand in for the whole interface without stubbing every method.
 */
private fun onlyGetLiveStream(stream: LiveStream): LiveStreamRepository = Proxy.newProxyInstance(
    LiveStreamRepository::class.java.classLoader,
    arrayOf(LiveStreamRepository::class.java),
) { _, method, _ ->
    if (method.name == "getLiveStream") BunnyResult.Ok(stream) else throw AssertionError(method.name)
} as LiveStreamRepository

/** A freshly created live stream, with only what the camera reads set from the arguments. */
internal fun liveStream(
    streamKey: String?,
    primaryIngestUrl: String? = null,
    backupIngestUrl: String? = null,
    ingestEndpoints: LiveIngestEndpoints? = null,
) = LiveStream(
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
    primaryIngestUrl = primaryIngestUrl,
    backupIngestUrl = backupIngestUrl,
    ingestEndpoints = ingestEndpoints,
)
