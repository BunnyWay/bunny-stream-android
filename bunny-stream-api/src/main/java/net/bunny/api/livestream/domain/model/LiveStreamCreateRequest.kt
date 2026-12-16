package net.bunny.api.livestream.domain.model

/**
 * The settings of a new live stream, for
 * [net.bunny.api.livestream.domain.LiveStreamRepository.createLiveStream].
 *
 * Every field is optional: a null field is not sent, and the server uses the library's default.
 * To change an existing stream use [LiveStreamPatch], which can also remove a value.
 */
data class LiveStreamCreateRequest(
    val title: String? = null,
    val description: String? = null,
    val collectionId: String? = null,
    val isPublic: Boolean? = null,
    val scheduledStartTime: String? = null,
    /**
     * When the stream stops by itself (UTC ISO 8601). Must be in the future and after
     * [scheduledStartTime]. A [LiveStreamType.EVENT] with both times may span at most 12 hours.
     */
    val scheduledEndTime: String? = null,
    val dvrEnabled: Boolean? = null,
    val dvrWindowSeconds: Int? = null,
    /** Record the stream as a VOD video. Not allowed for a [LiveStreamType.CHANNEL]. */
    val recordVod: Boolean? = null,
    val enableCountdown: Boolean? = null,
    val preStreamTrailerVideoId: String? = null,
    /** Up to 4 RTMP outputs the incoming stream is forwarded to (each an endpoint + stream key). */
    val rtmpOutputs: List<RtmpOutput>? = null,
    /** Event or 24/7 channel. Null uses the library's default stream type. */
    val streamType: LiveStreamType? = null,
    /** Start the stream as soon as the encoder sends media. Null uses the library's default. */
    val autoStartOnIngestDetected: Boolean? = null,
)
