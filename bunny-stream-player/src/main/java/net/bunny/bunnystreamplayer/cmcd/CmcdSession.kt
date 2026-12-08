package net.bunny.bunnystreamplayer.cmcd

import android.net.Uri
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CMCD `st` (stream type). Mirrors the iOS `CMCDSession.StreamType`: a DVR-enabled live stream is
 * reported as [EVENT], a plain live stream as [LIVE], and a recording/VOD as [VOD].
 */
internal enum class CmcdStreamType(val code: String) {
    LIVE("l"),
    VOD("v"),
    EVENT("e"),
}

/** CMCD `ot` (object type) derived from the request URL. */
internal enum class CmcdObjectType(val code: String) {
    MANIFEST("m"),
    VIDEO("v"),
    AUDIO("a"),
    INIT("i"),
    OTHER("o"),
}

/**
 * Point-in-time player state feeding the dynamic CMCD keys. Values are raw; [CmcdSession] applies
 * the CTA-5004 rounding.
 *
 * @param bufferLengthMs buffered media ahead of the playhead (`bl`).
 * @param buffering whether the player is buffering, for whatever reason (start, seek or stall). It
 *   keeps `su` on; `bs` is not this but one flag per stall, see [CmcdSession.onRebuffer].
 * @param videoBitrateKbps encoded bitrate of the playing video rendition, null when unknown: event
 *   mode's `br`, and request mode's on video objects whose own rendition is not known.
 * @param audioBitrateKbps encoded bitrate of the playing audio rendition, null when unknown: request
 *   mode's `br` on audio objects whose own rendition is not known.
 * @param measuredThroughputKbps the player's throughput estimate (`mtp`), null when unknown.
 */
internal data class CmcdPlayerSnapshot(
    val bufferLengthMs: Long = 0L,
    val buffering: Boolean = false,
    val videoBitrateKbps: Long? = null,
    val audioBitrateKbps: Long? = null,
    val measuredThroughputKbps: Long? = null,
)

/**
 * One CMCD session per playback: owns the `sid` and the static keys, and builds the request-mode
 * `CMCD=` query payload. The future event-mode reporter takes its `sid` from the same session, so
 * segment requests and beacons can be joined on the server.
 *
 * Request mode sends CMCD **v1**: as agreed with bunny.net, the query stays on v1 and only event
 * mode moves to v2. A v1 payload carries no `v` key (v1 is the default). Keys: `bl`, `br`, `bs`,
 * `cid`, `d`, `mtp`, `ot`, `sf`, `sid`, `st`, `su`, serialized as an RFC 8941 dictionary by
 * [CmcdEncoder] (keys sorted, strings quoted, flags bare).
 *
 * @param contentId the CMCD `cid`, the video/stream guid.
 * @param streamType the CMCD `st`. See [CmcdStreamType].
 * @param streamingFormat the CMCD `sf` code: `h` for HLS (default), `d` for DASH.
 * @param sessionId the CMCD `sid`. Defaults to a random UUID, stable for the session.
 * @param snapshotProvider supplies the player state at request time. Must be thread-safe: it is
 *   invoked from ExoPlayer loader threads.
 * @param segmentDurationMs the duration of the segment at a request URL (`d`), null when unknown.
 *   Must be thread-safe, like [snapshotProvider].
 * @param segmentBitrateKbps the bitrate of the rendition the segment at a request URL belongs to
 *   (`br`), null when unknown, in which case the snapshot's bitrate stands in. Must be
 *   thread-safe, like [snapshotProvider].
 */
internal class CmcdSession(
    val contentId: String,
    val streamType: CmcdStreamType,
    val streamingFormat: String = "h",
    val sessionId: String = UUID.randomUUID().toString(),
    private val snapshotProvider: () -> CmcdPlayerSnapshot = { CmcdPlayerSnapshot() },
    private val segmentDurationMs: (url: String) -> Long? = { null },
    private val segmentBitrateKbps: (url: String) -> Long? = { null },
) {
    /**
     * Startup: true until the first audio or video segment is requested. Manifests and init
     * segments come before it and keep it. `su` is sent while it lasts and while the buffer is
     * empty (rebuffering or seeking), which is when Bunny's spec asks for it.
     */
    private val startup = AtomicBoolean(true)

    /** Set by [onRebuffer], taken by the next audio or video segment request, which sends `bs`. */
    private val stalled = AtomicBoolean(false)

    /**
     * The content stalled after it had started (not its start, a seek or an ad): the next audio or
     * video segment request carries `bs`, once, as CTA-5004 defines it ("the buffer was starved at
     * some point between the prior request and this one") and as the iOS SDK sends it.
     */
    fun onRebuffer() {
        stalled.set(true)
    }

    /**
     * Returns [uri] with a `CMCD=` query parameter. Source URIs never carry CMCD, and
     * [ResolvingDataSource][androidx.media3.datasource.ResolvingDataSource] resolves each DataSpec
     * once (redirects are followed inside the HTTP data source, not re-resolved), so a plain append
     * is idempotent.
     */
    fun appendCmcdQuery(uri: Uri): Uri {
        val url = uri.toString()
        val value = queryValueForSegment(uri.lastPathSegment, segmentDurationMs(url), segmentBitrateKbps(url))
        return uri.buildUpon().appendQueryParameter(QUERY_KEY, value).build()
    }

    /**
     * The `CMCD=` value for a request whose last path segment is [lastSegment]. Advances the startup
     * state when the segment is an audio or video segment, so `su` appears on the initial
     * manifests, the init segments and the first segment, then drops. [durationMs] is the segment's duration (`d`), used
     * only when the request is an audio or video segment. [bitrateKbps] is the bitrate of the
     * segment's rendition (`br`), used for media objects in place of the snapshot's.
     */
    internal fun queryValueForSegment(
        lastSegment: String?,
        durationMs: Long? = null,
        bitrateKbps: Long? = null,
    ): String {
        val ot = objectTypeForSegment(lastSegment)
        val media = ot == CmcdObjectType.VIDEO || ot == CmcdObjectType.AUDIO
        val starved = media && stalled.getAndSet(false)
        val value = queryValue(ot, snapshotProvider(), durationMs, bitrateKbps, starved)
        if (media) startup.set(false)
        return value
    }

    /** The value of the `CMCD=` query argument. Percent-encoding is applied by the URI builder. */
    internal fun queryValue(
        ot: CmcdObjectType,
        snapshot: CmcdPlayerSnapshot,
        durationMs: Long? = null,
        bitrateKbps: Long? = null,
        bufferStarved: Boolean = false,
    ): String = CmcdEncoder.encode(requestKeys(ot, snapshot, durationMs, bitrateKbps, bufferStarved))

    /** The request-mode keys for one request, before serialization. */
    internal fun requestKeys(
        ot: CmcdObjectType,
        snapshot: CmcdPlayerSnapshot,
        durationMs: Long? = null,
        bitrateKbps: Long? = null,
        bufferStarved: Boolean = false,
    ): Map<String, CmcdValue> =
        buildMap {
            put("bl", CmcdValue.Integer(cmcdBufferLength(snapshot.bufferLengthMs)))
            bitrateFor(ot, snapshot, bitrateKbps)?.let { put("br", CmcdValue.Integer(it)) }
            put("bs", CmcdValue.Flag(bufferStarved))
            put("cid", CmcdValue.Str(contentId))
            // `d` is the duration of the object requested: media segments only.
            if (ot == CmcdObjectType.VIDEO || ot == CmcdObjectType.AUDIO) {
                durationMs?.takeIf { it > 0 }?.let { put("d", CmcdValue.Integer(it)) }
            }
            cmcdThroughput(snapshot.measuredThroughputKbps)?.let { put("mtp", CmcdValue.Integer(it)) }
            put("ot", CmcdValue.Token(ot.code))
            put("sf", CmcdValue.Token(streamingFormat))
            put("sid", CmcdValue.Str(sessionId))
            put("st", CmcdValue.Token(streamType.code))
            put("su", CmcdValue.Flag(startup.get() || snapshot.buffering))
            REQUEST_MODE_VERSION?.let { put("v", CmcdValue.Integer(it)) }
        }

    /**
     * `br` is the bitrate of the object requested, so only media objects carry it. The segment's
     * own rendition, when its playlist told us, wins over the snapshot: during a quality switch the
     * player downloads the new rendition while it still plays the old one.
     */
    private fun bitrateFor(ot: CmcdObjectType, snapshot: CmcdPlayerSnapshot, requestedKbps: Long?): Long? {
        val kbps = when (ot) {
            CmcdObjectType.VIDEO, CmcdObjectType.INIT -> requestedKbps ?: snapshot.videoBitrateKbps
            CmcdObjectType.AUDIO -> requestedKbps ?: snapshot.audioBitrateKbps
            CmcdObjectType.MANIFEST, CmcdObjectType.OTHER -> null
        }
        return kbps?.takeIf { it > 0 }
    }

    internal fun objectTypeForSegment(lastSegment: String?): CmcdObjectType {
        val last = lastSegment?.lowercase() ?: return CmcdObjectType.OTHER
        return when (last.substringAfterLast('.', "")) {
            "m3u8", "mpd" -> CmcdObjectType.MANIFEST
            "ts", "m4s", "m4v" -> CmcdObjectType.VIDEO
            "aac", "m4a" -> CmcdObjectType.AUDIO
            "mp4" -> if (last.contains("init")) CmcdObjectType.INIT else CmcdObjectType.VIDEO
            else -> CmcdObjectType.OTHER
        }
    }

    private companion object {
        const val QUERY_KEY = "CMCD"

        /**
         * The `v` key sent in request mode. Null means CMCD v1, which carries no `v`. Agreed with
         * bunny.net: request mode stays on v1, v2 is event mode only.
         */
        val REQUEST_MODE_VERSION: Long? = null
    }
}

/** CTA-5004: `bl` is rounded to the nearest 100 ms. */
internal fun cmcdBufferLength(bufferLengthMs: Long): Long = roundToNearest(bufferLengthMs.coerceAtLeast(0L), 100L)

/** CTA-5004: `mtp` is rounded to the nearest 100 kbps; null while there is no estimate. */
internal fun cmcdThroughput(kbps: Long?): Long? = kbps?.takeIf { it > 0 }?.let { roundToNearest(it, 100L) }

private fun roundToNearest(value: Long, step: Long): Long = (value + step / 2) / step * step
