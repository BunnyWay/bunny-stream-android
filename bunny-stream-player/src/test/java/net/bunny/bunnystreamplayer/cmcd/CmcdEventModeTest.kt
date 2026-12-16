package net.bunny.bunnystreamplayer.cmcd

import net.bunny.api.CmcdBasicAuth
import net.bunny.api.CmcdConfig
import net.bunny.bunnystreamplayer.livestream.LiveStreamPlayerState
import net.bunny.bunnystreamplayer.livestream.LiveStreamPlayerState.OfflineReason
import net.bunny.bunnystreamplayer.livestream.isWaitingForLive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Config mapping, the waiting-session hand-over and which live states count as waiting. */
class CmcdEventModeTest {

    private fun reporter(sid: String = "sid") = CmcdEventReporter(
        sessionId = sid,
        contentId = "stream",
        streamType = CmcdStreamType.LIVE,
        context = { CmcdEventContext() },
        sink = { _, _ -> },
    )

    @Test
    fun `event mode off has no endpoint, on maps endpoint and auth`() {
        assertNull(CmcdConfig().eventEndpointOrNull(PULL_ZONE))
        assertEquals(
            CmcdEventEndpoint(pullZoneId = PULL_ZONE),
            CmcdConfig(eventMode = true).eventEndpointOrNull(PULL_ZONE),
        )
        assertEquals(
            CmcdEventEndpoint("https://staging.example.com/cmcd", "user", "pw", pullZoneId = PULL_ZONE),
            CmcdConfig(
                eventMode = true,
                eventEndpoint = "https://staging.example.com/cmcd",
                eventBasicAuth = CmcdBasicAuth("user", "pw"),
            ).eventEndpointOrNull(PULL_ZONE),
        )
    }

    @Test
    fun `no endpoint until the pull zone is known, unless the configured url carries one`() {
        // The collector answers 400 to a batch without pullZoneId, so nothing is sent without it.
        assertNull(CmcdConfig(eventMode = true).eventEndpointOrNull())
        assertNull(CmcdConfig(eventMode = true).eventEndpointOrNull(videoLibraryId = 694_192))
        assertEquals(
            "https://staging.example.com/cmcd?PullZoneId=1&videoLibraryId=694192",
            CmcdConfig(eventMode = true, eventEndpoint = "https://staging.example.com/cmcd?PullZoneId=1")
                .eventEndpointOrNull(videoLibraryId = 694_192)?.url,
        )
    }

    @Test
    fun `a live screen's session is one reporter for waiting, live and recording`() {
        val waiting = CmcdPendingSessions.hold("s1", "screen-sid") { reporter("screen-sid") }
        // The live edge's player, then the recording's: same reporter, so sn carries on.
        assertSame(waiting, CmcdPendingSessions.hold("s1", "screen-sid") { reporter("screen-sid") })
        assertSame(waiting, CmcdPendingSessions.hold("s1", "screen-sid") { reporter("screen-sid") })
        assertEquals("screen-sid", CmcdPendingSessions.peek("s1")?.sessionId)
        CmcdPendingSessions.release("s1", "screen-sid")
        assertNull(CmcdPendingSessions.peek("s1"))
    }

    @Test
    fun `another screen's session replaces the held one, and release drops only its own`() {
        val first = CmcdPendingSessions.hold("s2", "a") { reporter("a") }
        val second = CmcdPendingSessions.hold("s2", "b") { reporter("b") }
        assertNotSame(first, second)
        CmcdPendingSessions.release("s2", "a")
        assertSame(second, CmcdPendingSessions.peek("s2"))
        CmcdPendingSessions.release("s2", "b")
        assertNull(CmcdPendingSessions.peek("s2"))
    }

    @Test
    fun `a retry takes a parked session once, and remove only drops the reporter it was given`() {
        val failed = reporter("failed")
        CmcdPendingSessions.park("s3", failed)
        assertSame(failed, CmcdPendingSessions.take("s3"))
        assertNull(CmcdPendingSessions.take("s3"))
        val other = reporter("other")
        CmcdPendingSessions.park("s3", other)
        CmcdPendingSessions.remove("s3", failed)
        assertSame(other, CmcdPendingSessions.peek("s3"))
        CmcdPendingSessions.remove("s3", other)
        assertNull(CmcdPendingSessions.peek("s3"))
    }

    @Test
    fun `a parked failed session is continued by a retry within the window, then expires`() {
        var now = 1_000_000L
        CmcdPendingSessions.clock = { now }
        try {
            val failed = reporter("failed-sid")
            CmcdPendingSessions.park("v1", failed)
            now += CmcdPendingSessions.RECOVERY_WINDOW_MS
            assertSame(failed, CmcdPendingSessions.peek("v1"))
            assertSame(failed, CmcdPendingSessions.take("v1"))

            CmcdPendingSessions.park("v2", reporter("late"))
            now += CmcdPendingSessions.RECOVERY_WINDOW_MS + 1
            assertNull("expired", CmcdPendingSessions.peek("v2"))
            assertNull(CmcdPendingSessions.take("v2"))
        } finally {
            CmcdPendingSessions.clock = System::currentTimeMillis
        }
    }

    @Test
    fun `expired parked sessions are dropped by any call, not only one for their content`() {
        var now = 0L
        CmcdPendingSessions.clock = { now }
        try {
            val before = CmcdPendingSessions.size()
            CmcdPendingSessions.park("failed-a", reporter("a"))
            CmcdPendingSessions.park("failed-b", reporter("b"))
            assertEquals(before + 2, CmcdPendingSessions.size())
            now += CmcdPendingSessions.RECOVERY_WINDOW_MS + 1
            // Watching other content is enough to let the failed ones go.
            CmcdPendingSessions.peek("other")
            assertEquals(before, CmcdPendingSessions.size())
        } finally {
            CmcdPendingSessions.clock = System::currentTimeMillis
        }
    }

    @Test
    fun `a live screen's session never expires`() {
        var now = 0L
        CmcdPendingSessions.clock = { now }
        try {
            val held = CmcdPendingSessions.hold("live", "w") { reporter("w") }
            now += 10 * CmcdPendingSessions.RECOVERY_WINDOW_MS
            assertSame(held, CmcdPendingSessions.hold("live", "w") { reporter("w") })
            CmcdPendingSessions.release("live", "w")
        } finally {
            CmcdPendingSessions.clock = System::currentTimeMillis
        }
    }

    @Test
    fun `offline-not-active, countdown and trailer are waiting, the rest is not`() {
        assertTrue(LiveStreamPlayerState.Offline(OfflineReason.NotActive).isWaitingForLive())
        assertTrue(LiveStreamPlayerState.Countdown(targetEpochMs = 1).isWaitingForLive())
        assertTrue(LiveStreamPlayerState.Trailer("https://x/trailer.m3u8").isWaitingForLive())
        assertFalse(LiveStreamPlayerState.Offline(OfflineReason.Ended).isWaitingForLive())
        assertFalse(LiveStreamPlayerState.Offline(OfflineReason.Error).isWaitingForLive())
        assertFalse(LiveStreamPlayerState.Loading.isWaitingForLive())
        assertFalse(LiveStreamPlayerState.VodPlay("https://x/vod.m3u8").isWaitingForLive())
    }

    private companion object {
        const val PULL_ZONE = 6_084_509L
    }

    @Test
    fun `the beacon url carries the pull zone and library, without overriding a configured one`() {
        assertEquals(
            "https://player.mediadelivery.net/cmcd?pullZoneId=6084509&videoLibraryId=694192",
            CmcdConfig(eventMode = true).eventEndpointOrNull(6_084_509, 694_192)?.url,
        )
        assertEquals(
            "https://player.mediadelivery.net/cmcd?pullZoneId=6084509",
            CmcdConfig(eventMode = true).eventEndpointOrNull(6_084_509)?.url,
        )
        assertEquals(
            "https://staging.example.com/cmcd?pullZoneId=1&videoLibraryId=694192",
            CmcdConfig(eventMode = true, eventEndpoint = "https://staging.example.com/cmcd?pullZoneId=1")
                .eventEndpointOrNull(6_084_509, 694_192)?.url,
        )
    }
}
