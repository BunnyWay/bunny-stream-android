package net.bunny.bunnystreamplayer.cmcd

import net.bunny.bunnystreamplayer.cmcd.CmcdPlayState.ENDED
import net.bunny.bunnystreamplayer.cmcd.CmcdPlayState.FATAL
import net.bunny.bunnystreamplayer.cmcd.CmcdPlayState.PAUSED
import net.bunny.bunnystreamplayer.cmcd.CmcdPlayState.PLAYING
import net.bunny.bunnystreamplayer.cmcd.CmcdPlayState.PRELOADING
import net.bunny.bunnystreamplayer.cmcd.CmcdPlayState.REBUFFERING
import net.bunny.bunnystreamplayer.cmcd.CmcdPlayState.SEEKING
import net.bunny.bunnystreamplayer.cmcd.CmcdPlayState.STARTING
import net.bunny.bunnystreamplayer.cmcd.CmcdPlayerFacts.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** CMCD `sta` mapping, debounce and `bc` detection in [CmcdStateTracker], driven by a fake clock. */
class CmcdStateTrackerTest {

    private data class Change(val from: CmcdPlayState?, val to: CmcdPlayState, val atMs: Long)
    private data class Bitrate(val from: Long, val to: Long, val atMs: Long)

    private val changes = mutableListOf<Change>()
    private val bitrates = mutableListOf<Bitrate>()
    private val tracker = CmcdStateTracker(
        debounceMs = 500,
        onStateChange = { from, to, at -> changes += Change(from, to, at) },
        onBitrateChange = { from, to, at -> bitrates += Bitrate(from, to, at) },
    )

    private fun facts(
        playWhenReady: Boolean = true,
        phase: Phase = Phase.READY,
        isPlaying: Boolean = false,
        seeking: Boolean = false,
        hasStarted: Boolean = true,
        failed: Boolean = false,
    ) = CmcdPlayerFacts(playWhenReady, phase, isPlaying, seeking, hasStarted, failed)

    // --- mapping ---

    @Test
    fun `before the first frame a requested playback is starting, an unrequested one preloading`() {
        assertEquals(STARTING, CmcdStateTracker.derive(facts(phase = Phase.BUFFERING, hasStarted = false)))
        assertEquals(STARTING, CmcdStateTracker.derive(facts(phase = Phase.READY, hasStarted = false)))
        assertEquals(PRELOADING, CmcdStateTracker.derive(facts(playWhenReady = false, hasStarted = false)))
    }

    @Test
    fun `after the start a stall with playback requested is a rebuffer`() {
        assertEquals(REBUFFERING, CmcdStateTracker.derive(facts(phase = Phase.BUFFERING)))
        assertEquals(PAUSED, CmcdStateTracker.derive(facts(playWhenReady = false, phase = Phase.BUFFERING)))
    }

    @Test
    fun `playing, paused, seeking, ended and fatal`() {
        assertEquals(PLAYING, CmcdStateTracker.derive(facts(isPlaying = true)))
        assertEquals(PAUSED, CmcdStateTracker.derive(facts(playWhenReady = false)))
        // Ready and requested but not advancing (audio focus loss, for one) is not playing.
        assertEquals(PAUSED, CmcdStateTracker.derive(facts(playWhenReady = true, isPlaying = false)))
        assertEquals(SEEKING, CmcdStateTracker.derive(facts(phase = Phase.BUFFERING, seeking = true)))
        assertEquals(ENDED, CmcdStateTracker.derive(facts(phase = Phase.ENDED, seeking = true)))
        assertEquals(FATAL, CmcdStateTracker.derive(facts(phase = Phase.ENDED, failed = true)))
    }

    @Test
    fun `seeking before the first frame is still seeking`() {
        assertEquals(SEEKING, CmcdStateTracker.derive(facts(seeking = true, hasStarted = false)))
    }

    // --- debounce ---

    @Test
    fun `the first state is reported at once`() {
        assertNull(tracker.onFacts(facts(phase = Phase.BUFFERING, hasStarted = false), nowMs = 1_000))
        assertEquals(listOf(Change(null, STARTING, 1_000)), changes)
        assertEquals(STARTING, tracker.state)
    }

    @Test
    fun `a new state is reported once it held for the debounce, stamped with when it began`() {
        tracker.onFacts(facts(phase = Phase.BUFFERING, hasStarted = false), nowMs = 0)
        assertEquals(500L, tracker.onFacts(facts(isPlaying = true), nowMs = 1_000))
        assertEquals(200L, tracker.onTick(nowMs = 1_300))
        assertEquals(1, changes.size)
        assertNull(tracker.onTick(nowMs = 1_500))
        assertEquals(Change(STARTING, PLAYING, 1_000), changes.last())
    }

    @Test
    fun `a blip shorter than the debounce is swallowed`() {
        tracker.onFacts(facts(isPlaying = true), nowMs = 0)
        tracker.onFacts(facts(phase = Phase.BUFFERING), nowMs = 1_000) // short stall
        tracker.onFacts(facts(isPlaying = true), nowMs = 1_200) // back before 500 ms
        assertNull(tracker.onTick(nowMs = 2_000))
        assertEquals(listOf(Change(null, PLAYING, 0)), changes)
    }

    @Test
    fun `only the last of several quick changes is reported, from when it began`() {
        tracker.onFacts(facts(isPlaying = true), nowMs = 0)
        tracker.onFacts(facts(playWhenReady = false), nowMs = 1_000) // pause
        tracker.onFacts(facts(seeking = true, playWhenReady = false), nowMs = 1_100) // then seek
        tracker.onTick(nowMs = 1_600)
        assertEquals(Change(PLAYING, SEEKING, 1_100), changes.last())
        assertEquals(2, changes.size)
    }

    @Test
    fun `repeating the same facts does not restart the debounce`() {
        tracker.onFacts(facts(isPlaying = true), nowMs = 0)
        tracker.onFacts(facts(phase = Phase.BUFFERING), nowMs = 1_000)
        tracker.onFacts(facts(phase = Phase.BUFFERING), nowMs = 1_400)
        assertNull(tracker.onTick(nowMs = 1_500))
        assertEquals(Change(PLAYING, REBUFFERING, 1_000), changes.last())
    }

    @Test
    fun `fatal and ended are reported at once`() {
        tracker.onFacts(facts(isPlaying = true), nowMs = 0)
        assertNull(tracker.onFacts(facts(failed = true), nowMs = 1_000))
        assertEquals(Change(PLAYING, FATAL, 1_000), changes.last())

        val other = mutableListOf<CmcdPlayState>()
        val t = CmcdStateTracker(500, onStateChange = { _, to, _ -> other += to })
        t.onFacts(facts(isPlaying = true), nowMs = 0)
        t.onFacts(facts(phase = Phase.ENDED), nowMs = 10)
        assertEquals(listOf(PLAYING, ENDED), other)
    }

    @Test
    fun `an idle player before prepare reports nothing, the session opens at starting`() {
        assertNull(tracker.onFacts(facts(playWhenReady = false, phase = Phase.IDLE, hasStarted = false), nowMs = 0))
        assertEquals(emptyList<Change>(), changes)
        tracker.onFacts(facts(phase = Phase.BUFFERING, hasStarted = false), nowMs = 5)
        assertEquals(listOf(Change(null, STARTING, 5)), changes)
    }

    @Test
    fun `a failure while idle is still reported`() {
        tracker.onFacts(facts(phase = Phase.IDLE, hasStarted = false, failed = true), nowMs = 0)
        assertEquals(listOf(Change(null, FATAL, 0)), changes)
    }

    @Test
    fun `tick with nothing pending does nothing`() {
        assertNull(tracker.onTick(nowMs = 0))
        assertEquals(emptyList<Change>(), changes)
    }

    @Test
    fun `a typical session reports start, play, rebuffer, play, pause, seek, play, end`() {
        var now = 0L
        fun feed(f: CmcdPlayerFacts, holdMs: Long = 600) {
            tracker.onFacts(f, now)
            now += holdMs
            tracker.onTick(now)
        }
        feed(facts(phase = Phase.BUFFERING, hasStarted = false))
        feed(facts(isPlaying = true))
        feed(facts(phase = Phase.BUFFERING))
        feed(facts(isPlaying = true))
        feed(facts(playWhenReady = false))
        feed(facts(playWhenReady = false, seeking = true, phase = Phase.BUFFERING))
        feed(facts(isPlaying = true))
        feed(facts(phase = Phase.ENDED))
        assertEquals(
            listOf(STARTING, PLAYING, REBUFFERING, PLAYING, PAUSED, SEEKING, PLAYING, ENDED),
            changes.map { it.to },
        )
    }

    // --- bitrate change ---

    @Test
    fun `the first known bitrate is not a change, a different one is`() {
        tracker.onVideoBitrate(null, nowMs = 0)
        tracker.onVideoBitrate(800, nowMs = 1_000)
        tracker.onVideoBitrate(800, nowMs = 2_000)
        tracker.onVideoBitrate(2_500, nowMs = 3_000)
        tracker.onVideoBitrate(0, nowMs = 4_000) // unknown, ignored
        tracker.onVideoBitrate(800, nowMs = 5_000)
        assertEquals(listOf(Bitrate(800, 2_500, 3_000), Bitrate(2_500, 800, 5_000)), bitrates)
    }
}
