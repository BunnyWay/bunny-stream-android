package net.bunny.bunnystreamplayer.cmcd

import net.bunny.api.CmcdConfig
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * The beacon endpoint of [this] config for content in [pullZoneId] and [videoLibraryId], or null
 * while event mode is off or the pull zone is not known yet.
 *
 * The collector refuses a batch without `pullZoneId` (HTTP 400, dropped), so records sent before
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
 *  - a live stream that has not started yet: the live screen opens the session while the stream is
 *    offline, counting down or showing its trailer, and the player takes it over once it plays;
 *  - a playback that failed: the player parks its session for [RECOVERY_WINDOW_MS], and a retry of
 *    the same content in that time (the live screen's recovery loop, a user tapping retry)
 *    continues it instead of opening a new one.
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

    /** The waiting session of a live stream; created on first call, kept until taken or removed. */
    @Synchronized
    fun getOrCreate(contentId: String, create: () -> CmcdEventReporter): CmcdEventReporter =
        live(contentId) ?: create().also { entries[contentId] = Entry(it, parkedAtMs = null) }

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

    /** Drops [reporter] when the live screen goes away without the player having taken it. */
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
