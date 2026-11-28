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
 * Records, each an RFC 8941 dictionary encoded by [CmcdEncoder]:
 *  - required: `sid`, `cid`, `e`, `ts`, `sta`, `st`;
 *  - recommended: `v=2`, `sn` (per-session sequence number, from 1), `pt`, `bl`, `br`, `mtp`.
 *
 * Events:
 *  - `ps` on every (debounced) state change from [CmcdStateTracker], sent urgently;
 *  - `e` on a fatal error, right after its `ps`, sent urgently;
 *  - `bc` on a video bitrate change;
 *  - `t` on every [onInterval] while a playback is active (not ended or failed);
 *  - `ce` with `cen="waiting"` when waiting for a live stream starts and on every [onInterval]
 *    while it lasts, with `sta=w`.
 *
 * Not thread-safe: call every method from one thread.
 *
 * @param context read for every record: playhead and the player snapshot (`bl`, `br`, `mtp`).
 *   See [context].
 * @param sink receives each record and whether it should be sent right away (`ps`, `e`) rather
 *   than with the next batch.
 */
internal class CmcdEventReporter(
    val sessionId: String,
    private val contentId: String,
    private val streamType: CmcdStreamType,
    context: () -> CmcdEventContext,
    private val sink: (record: String, urgent: Boolean) -> Unit,
) {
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

    fun onStateChange(state: CmcdPlayState, atMs: Long) {
        this.state = state
        waiting = false
        emit(CmcdEventType.PLAY_STATE, atMs, urgent = true)
        if (state == CmcdPlayState.FATAL) emit(CmcdEventType.ERROR, atMs, urgent = true)
    }

    fun onBitrateChange(toKbps: Long, atMs: Long) {
        emit(CmcdEventType.BITRATE_CHANGE, atMs, urgent = false, bitrateKbps = toKbps)
    }

    /** Marks the start or the end of waiting for a live stream; the start sends a `ce` at once. */
    fun setWaiting(waiting: Boolean, nowMs: Long) {
        if (waiting && !this.waiting) emitWaiting(nowMs)
        this.waiting = waiting
    }

    /** The 30 s heartbeat: `ce` "waiting" while waiting, `t` while a playback is active. */
    fun onInterval(nowMs: Long) {
        when {
            waiting -> emitWaiting(nowMs)
            isActive() -> emit(CmcdEventType.TIME_INTERVAL, nowMs, urgent = false)
        }
    }

    private fun isActive(): Boolean {
        val s = state ?: return false
        return s != CmcdPlayState.ENDED && s != CmcdPlayState.FATAL
    }

    private fun emitWaiting(nowMs: Long) {
        emit(CmcdEventType.CUSTOM, nowMs, urgent = false, customName = WAITING_EVENT, sta = CmcdPlayState.WAITING)
    }

    private fun emit(
        type: CmcdEventType,
        atMs: Long,
        urgent: Boolean,
        bitrateKbps: Long? = null,
        customName: String? = null,
        sta: CmcdPlayState? = null,
    ) {
        val reportedState = sta ?: state ?: return
        sequence += 1
        sink(CmcdEncoder.encode(record(type, atMs, reportedState, bitrateKbps, customName)), urgent)
    }

    internal fun record(
        type: CmcdEventType,
        atMs: Long,
        sta: CmcdPlayState,
        bitrateKbps: Long?,
        customName: String?,
    ): Map<String, CmcdValue> {
        val ctx = context()
        val playing = sta != CmcdPlayState.WAITING
        return buildMap {
            put("cid", CmcdValue.Str(contentId))
            customName?.let { put("cen", CmcdValue.Str(it)) }
            put("e", CmcdValue.Token(type.code))
            put("sid", CmcdValue.Str(sessionId))
            put("sn", CmcdValue.Integer(sequence))
            put("st", CmcdValue.Token(streamType.code))
            put("sta", CmcdValue.Token(sta.code))
            put("ts", CmcdValue.Integer(atMs))
            put("v", CmcdValue.Integer(EVENT_MODE_VERSION))
            if (playing) {
                ctx.playheadMs?.takeIf { it >= 0 }?.let { put("pt", CmcdValue.Integer(it)) }
                put("bl", CmcdValue.Integer(cmcdBufferLength(ctx.snapshot.bufferLengthMs)))
                (bitrateKbps ?: ctx.snapshot.videoBitrateKbps)?.takeIf { it > 0 }?.let {
                    put("br", CmcdValue.Integer(it))
                }
                cmcdThroughput(ctx.snapshot.measuredThroughputKbps)?.let { put("mtp", CmcdValue.Integer(it)) }
            }
        }
    }

    internal companion object {
        const val EVENT_MODE_VERSION = 2L
        const val WAITING_EVENT = "waiting"

        /** How often [onInterval] is meant to be called. */
        const val INTERVAL_MS = 30_000L
    }
}
