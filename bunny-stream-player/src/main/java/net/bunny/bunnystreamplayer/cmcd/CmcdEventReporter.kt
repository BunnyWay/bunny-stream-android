package net.bunny.bunnystreamplayer.cmcd

/** CMCD v2 event mode `e` (event type). */
internal enum class CmcdEventType(val code: String) {
    /** Play state change; carries the new `sta`. */
    PLAY_STATE("ps"),

    /** Time interval heartbeat while a playback is active. */
    TIME_INTERVAL("t"),

    /** The encoded bitrate of the playing video rendition changed; `br` is the new one. */
    BITRATE_CHANGE("bc"),

    /** Fatal playback error. */
    ERROR("e"),

    /** Custom event, named by `cen`. */
    CUSTOM("ce"),
}

/** What the reporter reads from the player each time it builds a record. */
internal data class CmcdEventContext(
    /** Playhead position in ms, null when there is no playback. */
    val playheadMs: Long? = null,
    val snapshot: CmcdPlayerSnapshot = CmcdPlayerSnapshot(),
)

/**
 * Builds CMCD v2 event-mode records for one playback session and hands them to [sink], one
 * serialized record per call. Sending (batching, retry, flush on background) is the sink's job.
 *
 * Records, each an RFC 8941 dictionary encoded by [CmcdEncoder], as Bunny's analytics spec for
 * mobile SDKs lays them out:
 *  - required: `sid`, `cid`, `e`, `ts`, `sta`, `st`;
 *  - recommended: `v=2`, `sn` (per-session sequence number, from 1), `pt` (ms), and `bl`, `br`,
 *    `mtp` as one-item inner lists, as CMCD v2 defines them (`bl=(21300)`). Request mode keeps
 *    them plain integers, as CMCD v1 does.
 *
 * Events:
 *  - `ps` on every (debounced) state change from [CmcdStateTracker], sent urgently;
 *  - `e` on a fatal error, right after its `ps`, sent urgently, with the player's error code as
 *    `ec` and the HTTP status of a failed request as `rc` when there are some;
 *  - `bc` on a video bitrate change;
 *  - `t` on every [onInterval] while a playback is active (not ended or failed);
 *  - `ce` with `cen="waiting"` when waiting for a live stream starts, sent urgently like the iOS
 *    SDK does, and on every [onInterval] while it lasts. Bunny's spec sends it without `sta`, since no playback exists yet, and
 *    without the playback keys.
 *
 * Not thread-safe: call every method from one thread.
 *
 * @param context read for every record: playhead and the player snapshot (`bl`, `br`, `mtp`).
 *   See [context].
 * @param sink receives each record and whether it should be sent right away (`ps`, `e`) rather
 *   than with the next batch. See [sink].
 */
internal class CmcdEventReporter(
    val sessionId: String,
    private val contentId: String,
    streamType: CmcdStreamType,
    context: () -> CmcdEventContext,
    sink: (record: String, urgent: Boolean) -> Unit,
) {
    /**
     * Sent as `st`. Settable because the live screen keeps one session from waiting (`l`) to the
     * recording of the ended stream; the player taking it over sets the type it plays it as
     * (`v` for the recording), so beacons and media requests agree.
     */
    var streamType: CmcdStreamType = streamType

    /**
     * Receives each record. Settable so whoever continues the session (the player taking over from
     * the live screen) sends through its own sender, with its own endpoint.
     */
    var sink: (record: String, urgent: Boolean) -> Unit = sink

    /**
     * Read for every record. Settable so the player can point a reporter it takes over from the
     * live screen at its own playhead and snapshot.
     */
    var context: () -> CmcdEventContext = context

    /** The state the last `ps` reported; null before the first one. */
    var state: CmcdPlayState? = null
        private set

    /** Whether the session is waiting for a live stream to start. */
    var waiting: Boolean = false
        private set

    private var sequence = 0L

    /**
     * @param errorCode for [CmcdPlayState.FATAL], the player's error code, sent as `ec`.
     * @param responseCode for [CmcdPlayState.FATAL], the HTTP status of the request that failed,
     *   sent as `rc`.
     */
    fun onStateChange(state: CmcdPlayState, atMs: Long, errorCode: String? = null, responseCode: Int? = null) {
        this.state = state
        waiting = false
        emit(CmcdEventType.PLAY_STATE, atMs, urgent = true)
        if (state == CmcdPlayState.FATAL) {
            emit(CmcdEventType.ERROR, atMs, urgent = true, errorCode = errorCode, responseCode = responseCode)
        }
    }

    fun onBitrateChange(toKbps: Long, atMs: Long) {
        emit(CmcdEventType.BITRATE_CHANGE, atMs, urgent = false, bitrateKbps = toKbps)
    }

    /** Marks the start or the end of waiting for a live stream; the start sends a `ce` at once. */
    fun setWaiting(waiting: Boolean, nowMs: Long) {
        if (waiting && !this.waiting) emitWaiting(nowMs, urgent = true)
        this.waiting = waiting
    }

    /** The 30 s heartbeat: `ce` "waiting" while waiting, `t` while a playback is active. */
    fun onInterval(nowMs: Long) {
        when {
            waiting -> emitWaiting(nowMs, urgent = false)
            isActive() -> emit(CmcdEventType.TIME_INTERVAL, nowMs, urgent = false)
        }
    }

    private fun isActive(): Boolean {
        val s = state ?: return false
        return s != CmcdPlayState.ENDED && s != CmcdPlayState.FATAL
    }

    private fun emitWaiting(nowMs: Long, urgent: Boolean) {
        emit(CmcdEventType.CUSTOM, nowMs, urgent = urgent, customName = WAITING_EVENT, waitingRecord = true)
    }

    private fun emit(
        type: CmcdEventType,
        atMs: Long,
        urgent: Boolean,
        bitrateKbps: Long? = null,
        customName: String? = null,
        waitingRecord: Boolean = false,
        errorCode: String? = null,
        responseCode: Int? = null,
    ) {
        val reportedState = if (waitingRecord) null else state ?: return
        sequence += 1
        val record = record(type, atMs, reportedState, bitrateKbps, customName, errorCode, responseCode)
        sink(CmcdEncoder.encode(record), urgent)
    }

    internal fun record(
        type: CmcdEventType,
        atMs: Long,
        sta: CmcdPlayState?,
        bitrateKbps: Long?,
        customName: String?,
        errorCode: String? = null,
        responseCode: Int? = null,
    ): Map<String, CmcdValue> {
        val ctx = context()
        return buildMap {
            put("cid", CmcdValue.Str(contentId))
            customName?.let { put("cen", CmcdValue.Str(it)) }
            put("e", CmcdValue.Token(type.code))
            // CMCD v2 `ec` is an inner list of error code strings.
            errorCode?.takeIf { it.isNotBlank() }?.let {
                put("ec", CmcdValue.InnerList(listOf(CmcdValue.Str(it))))
            }
            responseCode?.takeIf { it > 0 }?.let { put("rc", CmcdValue.Integer(it.toLong())) }
            put("sid", CmcdValue.Str(sessionId))
            put("sn", CmcdValue.Integer(sequence))
            put("st", CmcdValue.Token(streamType.code))
            sta?.let { put("sta", CmcdValue.Token(it.code)) }
            put("ts", CmcdValue.Integer(atMs))
            put("v", CmcdValue.Integer(EVENT_MODE_VERSION))
            // A waiting record (no state) has no playback to describe.
            if (sta != null) {
                ctx.playheadMs?.takeIf { it >= 0 }?.let { put("pt", CmcdValue.Integer(it)) }
                put("bl", innerList(cmcdBufferLength(ctx.snapshot.bufferLengthMs)))
                (bitrateKbps ?: ctx.snapshot.videoBitrateKbps)?.takeIf { it > 0 }?.let {
                    put("br", innerList(it))
                }
                cmcdThroughput(ctx.snapshot.measuredThroughputKbps)?.let { put("mtp", innerList(it)) }
            }
        }
    }

    private fun innerList(value: Long) = CmcdValue.InnerList(listOf(CmcdValue.Integer(value)))

    internal companion object {
        const val EVENT_MODE_VERSION = 2L
        const val WAITING_EVENT = "waiting"

        /** How often [onInterval] is meant to be called. */
        const val INTERVAL_MS = 30_000L
    }
}
