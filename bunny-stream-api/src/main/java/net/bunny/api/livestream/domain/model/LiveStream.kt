package net.bunny.api.livestream.domain.model

import net.bunny.api.model.LiveStreamStatus

/**
 * Domain representation of a Bunny Stream live stream.
 *
 * Mirrors the fields exposed by the Manage Live Streams API but is decoupled
 * from the generated DTOs so SDK consumers depend only on this type.
 */
data class LiveStream(
    val id: String,
    val videoLibraryId: Long,
    val title: String,
    val description: String?,
    val category: String?,
    val collectionId: String?,
    val isPublic: Boolean,
    val status: LiveStreamStatus,
    val dateCreated: String,
    val scheduledStartTime: String?,
    val scheduledEndTime: String?,
    val startedAt: String?,
    val endedAt: String?,
    val durationSeconds: Int?,
    /**
     * The secret the encoder publishes with. Empty for a stream auto-created by publishing with
     * the library's stream key: such a stream is published with that key and has none of its own.
     */
    val streamKey: String?,
    val playbackUrlHls: String?,
    val dvrEnabled: Boolean,
    val dvrWindowSeconds: Int?,
    val recordVod: Boolean,
    val availableResolutions: String?,
    val width: Int?,
    val height: Int?,
    val framerate: Double?,
    val ingestRegion: String?,
    val peakConcurrentViewers: Int?,
    val totalViewerSeconds: Long?,
    val thumbnailFileName: String?,
    val thumbnailUpdatedAt: String?,
    val enableCountdown: Boolean?,
    val rtmpOutputs: List<RtmpOutput>,
    val preStreamTrailerVideoId: String?,
    /** Primary RTMP ingest URL the broadcaster publishes to (from `ingestEndpoints.rtmp.primaryIngestUrl`). */
    val primaryIngestUrl: String?,
    /** Backup RTMP ingest URL, used for failover when the primary is unavailable. */
    val backupIngestUrl: String?,
    /** Whether this is a one-off [LiveStreamType.EVENT] or a 24/7 [LiveStreamType.CHANNEL]. */
    val streamType: LiveStreamType = LiveStreamType.EVENT,
    /**
     * Whether the stream goes `RUNNING` as soon as the encoder sends media (unless a scheduled
     * start is still ahead), instead of waiting for
     * [net.bunny.api.livestream.domain.LiveStreamRepository.startLiveStream].
     * Null when the response did not carry it.
     */
    val autoStartOnIngestDetected: Boolean? = null,
    /**
     * Where to publish, per protocol (RTMP, RTMPS and SRT). [primaryIngestUrl] and
     * [backupIngestUrl] are its RTMP pair. Null when the response did not carry it.
     */
    val ingestEndpoints: LiveIngestEndpoints? = null,
) {
    /** Like the generated one, but with [streamKey] hidden, so logging a stream never leaks its key. */
    override fun toString(): String =
        "LiveStream(id=$id, videoLibraryId=$videoLibraryId, title=$title, description=$description, " +
            "category=$category, collectionId=$collectionId, isPublic=$isPublic, status=$status, " +
            "dateCreated=$dateCreated, scheduledStartTime=$scheduledStartTime, " +
            "scheduledEndTime=$scheduledEndTime, startedAt=$startedAt, endedAt=$endedAt, " +
            "durationSeconds=$durationSeconds, streamKey=${streamKey.redacted()}, " +
            "playbackUrlHls=$playbackUrlHls, dvrEnabled=$dvrEnabled, dvrWindowSeconds=$dvrWindowSeconds, " +
            "recordVod=$recordVod, availableResolutions=$availableResolutions, width=$width, " +
            "height=$height, framerate=$framerate, ingestRegion=$ingestRegion, " +
            "peakConcurrentViewers=$peakConcurrentViewers, totalViewerSeconds=$totalViewerSeconds, " +
            "thumbnailFileName=$thumbnailFileName, thumbnailUpdatedAt=$thumbnailUpdatedAt, " +
            "enableCountdown=$enableCountdown, rtmpOutputs=$rtmpOutputs, " +
            "preStreamTrailerVideoId=$preStreamTrailerVideoId, primaryIngestUrl=$primaryIngestUrl, " +
            "backupIngestUrl=$backupIngestUrl, streamType=$streamType, " +
            "autoStartOnIngestDetected=$autoStartOnIngestDetected, ingestEndpoints=$ingestEndpoints)"
}

/**
 * Optional RTMP forwarding endpoint that the incoming live stream is relayed to.
 */
data class RtmpOutput(
    val endpoint: String?,
    val streamKey: String?,
) {
    /** Hides [streamKey], so logging an output (or a request or patch holding one) never leaks it. */
    override fun toString(): String = "RtmpOutput(endpoint=$endpoint, streamKey=${streamKey.redacted()})"
}

/** What `toString()` shows instead of a stream key: `null`, `""` or `***`. */
private fun String?.redacted(): String? = this?.let { if (it.isEmpty()) "" else "***" }

/**
 * A generated thumbnail for a live stream, returned by the Get Thumbnails endpoint
 * (most recent first). [url] is resolved to an absolute, loadable CDN URL once the SDK knows the
 * library CDN host (learned from a stream's playback URL); until then it is the raw relative path.
 * [timestamp] is when it was captured.
 */
data class LiveStreamThumbnail(
    val url: String?,
    val timestamp: String?,
)
