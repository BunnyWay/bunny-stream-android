package net.bunny.bunnystreamplayer.cmcd

import net.bunny.api.CmcdConfig
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * The beacon endpoint of [this] config for content in [pullZoneId] and [videoLibraryId], or null
 * while event mode is off or the pull zone is not known yet.
 *
 * The collector rejects records without `pullZoneId` (confirmed by bunny), so records sent before
 * the play data arrived, or for a playback that has none, were lost anyway. Returning null instead
 * keeps them from being produced: the live screen starts reporting once the play data brings the
 * pull zone, and a playback without it sends nothing. A configured endpoint that already carries
 * `pullZoneId` needs no play data.
 */
internal fun CmcdConfig.eventEndpointOrNull(
    pullZoneId: Long? = null,
    videoLibraryId: Long? = null,
): CmcdEventEndpoint? =
    if (!eventMode) {
        null
    } else {
        CmcdEventEndpoint(
            endpoint = eventEndpoint,
            basicAuthUser = eventBasicAuth?.user,
            basicAuthPassword = eventBasicAuth?.password,
            pullZoneId = pullZoneId,
            videoLibraryId = videoLibraryId,
        ).takeIf { it.hasPullZone }
    }

/**
 * Process-wide beacon senders, one per endpoint and User-Agent. Shared because the records of one
 * session can come from two places (the live screen while waiting, then the player), and because
 * records that failed to go out should outlive the player that produced them.
 */
internal object CmcdBeacons {
    private val senders = HashMap<Pair<CmcdEventEndpoint, String?>, CmcdBeaconSender>()

    private val executor: Executor by lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "bunny-cmcd-beacons").apply { isDaemon = true }
        }
    }

    @Synchronized
    fun sender(endpoint: CmcdEventEndpoint, userAgent: String?): CmcdBeaconSender =
        senders.getOrPut(endpoint to userAgent) {
            CmcdBeaconSender(HttpCmcdBeaconTransport(endpoint, userAgent), executor)
        }
}

/**
 * CMCD sessions waiting for a player to continue them, by content id (video or stream id):
 *  - a live screen's session: the live screen owns one session for as long as it shows a stream,
 *    as the iOS SDK does. It opens it while the stream has not started (offline, counting down,
 *    showing its trailer) and every player it builds continues it: the live edge, a rebuild after
 *    a failure, the recording once the stream ended. It is held until the screen goes away;
 *  - a playback that failed: the player parks its session for [RECOVERY_WINDOW_MS], and a retry of
 *    the same content in that time (a user tapping retry) continues it instead of opening a new one.
 * Either way the viewer's attempt stays one CMCD session: same `sid`, `sn` going on.
 *
 * Every call first drops the parked sessions whose window has passed, whatever their content, so
 * failures across many videos do not pile up.
 */
internal object CmcdPendingSessions {
    private class Entry(val reporter: CmcdEventReporter, val parkedAtMs: Long?)

    private val entries = HashMap<String, Entry>()

    /** For tests: the clock deciding when a parked session expires. */
    @Volatile
    internal var clock: () -> Long = System::currentTimeMillis

    /**
     * The reporter of [sessionId], a live screen's session, created on first call and held until
     * [release]. Replaces a pending session of [contentId] that belongs to another session.
     */
    @Synchronized
    fun hold(contentId: String, sessionId: String, create: () -> CmcdEventReporter): CmcdEventReporter {
        val reporter = live(contentId)?.takeIf { it.sessionId == sessionId } ?: create()
        entries[contentId] = Entry(reporter, parkedAtMs = null)
        return reporter
    }

    /** Ends the live screen's session [sessionId]: drops its reporter. */
    @Synchronized
    fun release(contentId: String, sessionId: String) {
        evictExpired()
        if (entries[contentId]?.reporter?.sessionId == sessionId) entries.remove(contentId)
    }

    /** Parks the session of a failed playback so a retry of [contentId] can continue it. */
    @Synchronized
    fun park(contentId: String, reporter: CmcdEventReporter) {
        evictExpired()
        entries[contentId] = Entry(reporter, parkedAtMs = clock())
    }

    /** The pending session of [contentId] without taking it, for its session id. */
    @Synchronized
    fun peek(contentId: String): CmcdEventReporter? = live(contentId)

    /** Hands the pending session of [contentId] over to the player. */
    @Synchronized
    fun take(contentId: String): CmcdEventReporter? = live(contentId).also { entries.remove(contentId) }

    /** Drops [reporter] once its playback recovered in place, so it is no longer parked. */
    @Synchronized
    fun remove(contentId: String, reporter: CmcdEventReporter) {
        evictExpired()
        if (entries[contentId]?.reporter === reporter) entries.remove(contentId)
    }

    /** For tests: how many sessions are pending. */
    @Synchronized
    internal fun size(): Int {
        evictExpired()
        return entries.size
    }

    private fun live(contentId: String): CmcdEventReporter? {
        evictExpired()
        return entries[contentId]?.reporter
    }

    private fun evictExpired() {
        val now = clock()
        entries.values.removeAll { entry ->
            entry.parkedAtMs?.let { now - it > RECOVERY_WINDOW_MS } ?: false
        }
    }

    /** How long a failed playback's session waits for a retry. */
    const val RECOVERY_WINDOW_MS = 60_000L
}

/** Sink of a reporter: logs each record and hands it to [sender]. */
internal fun cmcdEventSink(sender: CmcdBeaconSender): (String, Boolean) -> Unit = { record, urgent ->
    runCatching { android.util.Log.d("CmcdBeacon", "event${if (urgent) " (urgent)" else ""}: $record") }
    sender.enqueue(record, urgent)
}
