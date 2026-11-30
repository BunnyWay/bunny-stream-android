package net.bunny.bunnystreamplayer.livestream

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import net.bunny.api.CmcdConfig
import net.bunny.bunnystreamplayer.cmcd.CmcdBeacons
import net.bunny.bunnystreamplayer.cmcd.CmcdEventContext
import net.bunny.bunnystreamplayer.cmcd.CmcdEventReporter
import net.bunny.bunnystreamplayer.cmcd.CmcdPendingSessions
import net.bunny.bunnystreamplayer.cmcd.CmcdStreamType
import net.bunny.bunnystreamplayer.cmcd.cmcdEventSink
import net.bunny.bunnystreamplayer.cmcd.eventEndpointOrNull
import java.util.UUID

/**
 * Whether this state is a live stream that has not started yet: offline because it is not active,
 * counting down, or showing its pre-stream trailer. An ended or failed stream is not waiting.
 */
internal fun LiveStreamPlayerState.isWaitingForLive(): Boolean = when (this) {
    is LiveStreamPlayerState.Offline -> reason == LiveStreamPlayerState.OfflineReason.NotActive
    is LiveStreamPlayerState.Countdown, is LiveStreamPlayerState.Trailer -> true
    else -> false
}

/**
 * Reports a live stream that is waiting to start as CMCD v2 `ce` "waiting" events, when the
 * instance has event mode on: one when waiting starts, then one every 30 s. The session stays in
 * [CmcdPendingSessions] when waiting ends, so the player continues it once the stream plays; it is
 * dropped when the live screen goes away first.
 */
@Composable
internal fun CmcdWaitingEffect(
    streamId: String,
    waiting: Boolean,
    config: CmcdConfig?,
    userAgent: String?,
    pullZoneId: Long? = null,
    libraryId: Long? = null,
) {
    val endpoint = config?.eventEndpointOrNull(pullZoneId, libraryId)
    LaunchedEffect(streamId, waiting, endpoint, userAgent) {
        if (!waiting || endpoint == null) return@LaunchedEffect
        val sender = CmcdBeacons.sender(endpoint, userAgent)
        val reporter = CmcdPendingSessions.getOrCreate(streamId) {
            CmcdEventReporter(
                sessionId = UUID.randomUUID().toString(),
                contentId = streamId,
                streamType = CmcdStreamType.LIVE,
                context = { CmcdEventContext() },
                sink = cmcdEventSink(sender),
            )
        }
        // The pull zone can arrive after waiting started; later records go to the endpoint with it.
        reporter.sink = cmcdEventSink(sender)
        reporter.setWaiting(true, System.currentTimeMillis())
        while (isActive) {
            delay(CmcdEventReporter.INTERVAL_MS)
            reporter.onInterval(System.currentTimeMillis())
            sender.flush()
        }
    }
    DisposableEffect(streamId, endpoint, userAgent) {
        onDispose {
            val reporter = CmcdPendingSessions.peek(streamId) ?: return@onDispose
            // Still waiting means the player never took it over: this session ends here.
            if (reporter.waiting) {
                CmcdPendingSessions.remove(streamId, reporter)
                if (endpoint != null) CmcdBeacons.sender(endpoint, userAgent).flush()
            }
        }
    }
}
