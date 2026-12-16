package net.bunny.bunnystreamplayer.livestream

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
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
 * instance has event mode on: one when waiting starts, then one every 30 s, in the live screen's
 * session [sessionId]. The session's reporter is held in [CmcdPendingSessions] for as long as the
 * screen shows [streamId], so every player the screen builds continues it (the live edge, a
 * rebuild, the recording); it is released when the screen goes away.
 */
@Composable
internal fun CmcdWaitingEffect(
    streamId: String,
    sessionId: String,
    waiting: Boolean,
    config: CmcdConfig?,
    userAgent: String?,
    pullZoneId: Long? = null,
    libraryId: Long? = null,
) {
    val endpoint = config?.eventEndpointOrNull(pullZoneId, libraryId)
    LaunchedEffect(streamId, sessionId, waiting, endpoint, userAgent) {
        if (!waiting || endpoint == null) return@LaunchedEffect
        val sender = CmcdBeacons.sender(endpoint, userAgent)
        val reporter = CmcdPendingSessions.hold(streamId, sessionId) {
            CmcdEventReporter(
                sessionId = sessionId,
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
    // Keyed on the session alone: the endpoint arriving later must not end it.
    val currentEndpoint by rememberUpdatedState(endpoint)
    val currentUserAgent by rememberUpdatedState(userAgent)
    DisposableEffect(streamId, sessionId) {
        onDispose {
            CmcdPendingSessions.release(streamId, sessionId)
            currentEndpoint?.let { CmcdBeacons.sender(it, currentUserAgent).flush() }
        }
    }
}
