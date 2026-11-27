package net.bunny.bunnystreamplayer.cmcd

/**
 * CMCD v2 `sta` (player state). Reported by event mode: a `ps` (play state) event carries the new
 * state, and every other event carries the current one.
 */
internal enum class CmcdPlayState(val code: String) {
    PRELOADING("d"),
    STARTING("s"),
    PLAYING("p"),
    PAUSED("a"),
    SEEKING("k"),
    REBUFFERING("r"),
    ENDED("e"),
    FATAL("f"),

    /**
     * Waiting for a live stream to start (offline, countdown, trailer). Never derived from the
     * player: [CmcdEventReporter] uses it for the `ce` "waiting" records sent before playback.
     */
    WAITING("w"),
}

/**
 * The player facts [CmcdStateTracker] derives `sta` from. Plain values, so the mapping is testable
 * without a player.
 *
 * @param playWhenReady whether playback was requested (not paused by the user or the app).
 * @param playbackState `Player.STATE_*` as [Phase].
 * @param isPlaying whether the playhead is advancing.
 * @param seeking whether a seek is in flight (set on the seek discontinuity, cleared once the player
 *   is ready or ended again).
 * @param hasStarted whether playback has advanced at least once in this session. Before that a stall
 *   is the start, after it a stall is a rebuffer.
 * @param failed whether the player reported a fatal error.
 */
internal data class CmcdPlayerFacts(
    val playWhenReady: Boolean,
    val playbackState: Phase,
    val isPlaying: Boolean = false,
    val seeking: Boolean = false,
    val hasStarted: Boolean = false,
    val failed: Boolean = false,
) {
    /** `Player.STATE_*`, without the media3 dependency. */
    enum class Phase { IDLE, BUFFERING, READY, ENDED }
}

/**
 * Maps player facts to CMCD `sta` and reports changes, debounced, plus video bitrate changes (`bc`).
 *
 * Debounce: a new state is reported only once it has held for [debounceMs], so a rebuffer of a few
 * frames or a pause-play double tap does not become two events. [CmcdPlayState.FATAL] and
 * [CmcdPlayState.ENDED] are terminal and reported at once. The timestamp passed to [onStateChange]
 * is when the state actually began, not when the debounce let it through.
 *
 * Not thread-safe: call every method from one thread (the player's application thread).
 *
 * @param onStateChange called with the previous state (null for the first), the new one and the
 *   time it began.
 * @param onBitrateChange called when the encoded bitrate of the playing video rendition changes,
 *   with the previous and the new bitrate in kbps. The first known bitrate is not a change.
 */
internal class CmcdStateTracker(
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val onStateChange: (from: CmcdPlayState?, to: CmcdPlayState, atMs: Long) -> Unit,
    private val onBitrateChange: (fromKbps: Long, toKbps: Long, atMs: Long) -> Unit = { _, _, _ -> },
) {
    /** The last reported state; null until the first report. */
    var state: CmcdPlayState? = null
        private set

    private var pending: CmcdPlayState? = null
    private var pendingSinceMs: Long = 0L
    private var videoBitrateKbps: Long? = null

    /**
     * Feeds the current player facts. Returns the delay after which [onTick] should be called to
     * flush a pending state, or null when nothing is pending.
     */
    fun onFacts(facts: CmcdPlayerFacts, nowMs: Long): Long? {
        // A player that was built but not prepared yet has no playback to report: without this the
        // session would open with a "preloading" that lasts until prepare() a few ms later.
        if (state == null && facts.playbackState == CmcdPlayerFacts.Phase.IDLE && !facts.failed) return null
        val derived = derive(facts)
        if (derived == state) {
            // Back to the reported state before the debounce ran out: the change was a blip.
            pending = null
            return null
        }
        if (derived != pending) {
            pending = derived
            pendingSinceMs = nowMs
        }
        if (state == null || derived.isTerminal()) {
            commit()
            return null
        }
        return flushOrDelay(nowMs)
    }

    /** Reports the pending state if it has held long enough; returns the remaining delay, if any. */
    fun onTick(nowMs: Long): Long? = if (pending == null) null else flushOrDelay(nowMs)

    /** Feeds the bitrate of the video rendition now being played, in kbps (null when unknown). */
    fun onVideoBitrate(kbps: Long?, nowMs: Long) {
        if (kbps == null || kbps <= 0) return
        val previous = videoBitrateKbps
        videoBitrateKbps = kbps
        if (previous != null && previous != kbps) onBitrateChange(previous, kbps, nowMs)
    }

    private fun flushOrDelay(nowMs: Long): Long? {
        val remaining = pendingSinceMs + debounceMs - nowMs
        if (remaining > 0) return remaining
        commit()
        return null
    }

    private fun commit() {
        val next = pending ?: return
        val previous = state
        state = next
        pending = null
        onStateChange(previous, next, pendingSinceMs)
    }

    private fun CmcdPlayState.isTerminal() = this == CmcdPlayState.FATAL || this == CmcdPlayState.ENDED

    internal companion object {
        const val DEFAULT_DEBOUNCE_MS = 500L

        /** The CMCD `sta` for a set of player facts. Order matters: the first match wins. */
        fun derive(facts: CmcdPlayerFacts): CmcdPlayState = with(facts) {
            when {
                failed -> CmcdPlayState.FATAL
                playbackState == CmcdPlayerFacts.Phase.ENDED -> CmcdPlayState.ENDED
                seeking -> CmcdPlayState.SEEKING
                !hasStarted -> if (playWhenReady) CmcdPlayState.STARTING else CmcdPlayState.PRELOADING
                isPlaying -> CmcdPlayState.PLAYING
                playWhenReady && playbackState == CmcdPlayerFacts.Phase.BUFFERING -> CmcdPlayState.REBUFFERING
                else -> CmcdPlayState.PAUSED
            }
        }
    }
}
