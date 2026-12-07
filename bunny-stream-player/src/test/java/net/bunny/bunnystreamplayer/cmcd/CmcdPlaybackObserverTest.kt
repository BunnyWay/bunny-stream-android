package net.bunny.bunnystreamplayer.cmcd

import androidx.media3.common.Player
import net.bunny.bunnystreamplayer.cmcd.CmcdPlaybackObserver.Companion.contentFacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the observer turns the player's state into content facts around ads. */
class CmcdPlaybackObserverTest {

    private fun facts(
        state: Int = Player.STATE_READY,
        isPlaying: Boolean = true,
        isPlayingAd: Boolean = false,
        hasStarted: Boolean = false,
        failed: Boolean = false,
    ) = contentFacts(
        playWhenReady = true,
        playbackState = state,
        isPlaying = isPlaying,
        isPlayingAd = isPlayingAd,
        seeking = false,
        hasStarted = hasStarted,
        failed = failed,
    )

    @Test
    fun `a playing pre-roll is not the content, and does not start it`() {
        assertNull(facts(isPlayingAd = true))
        assertNull(facts(state = Player.STATE_BUFFERING, isPlaying = false, isPlayingAd = true))
    }

    @Test
    fun `content buffering after a pre-roll is still starting, not rebuffering`() {
        // The pre-roll gave no facts, so hasStarted is still false when the content buffers.
        val afterAd = facts(state = Player.STATE_BUFFERING, isPlaying = false, hasStarted = false)
        assertNotNull(afterAd)
        assertFalse(afterAd!!.hasStarted)
        assertEquals(CmcdPlayState.STARTING, CmcdStateTracker.derive(afterAd))
    }

    @Test
    fun `content playing starts it, even without a new isPlaying change`() {
        assertTrue(facts(isPlaying = true)!!.hasStarted)
        assertTrue("stays started", facts(state = Player.STATE_BUFFERING, isPlaying = false, hasStarted = true)!!.hasStarted)
    }

    @Test
    fun `a failure during an ad is still reported`() {
        assertEquals(CmcdPlayState.FATAL, CmcdStateTracker.derive(facts(isPlayingAd = true, failed = true)!!))
    }
}
