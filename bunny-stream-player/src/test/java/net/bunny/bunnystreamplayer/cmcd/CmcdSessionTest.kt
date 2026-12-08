package net.bunny.bunnystreamplayer.cmcd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies the CMCD request-mode `CMCD=` query string produced by [CmcdSession]: CMCD **v1** (no
 * `v` key, as agreed with bunny.net), keys `bl`, `br`, `bs`, `cid`, `mtp`, `ot`, `sf`, `sid`, `st`,
 * `su`, RFC 8941 encoded and alphabetically ordered. Uses the Uri-free helpers so no Android
 * framework (or Robolectric) is needed.
 */
class CmcdSessionTest {

    private val sid = "11111111-1111-1111-1111-111111111111"
    private val cid = "abc-guid"

    private fun session(
        streamType: CmcdStreamType = CmcdStreamType.LIVE,
        streamingFormat: String = "h",
        snapshot: () -> CmcdPlayerSnapshot = { CmcdPlayerSnapshot() },
    ) = CmcdSession(
        contentId = cid,
        streamType = streamType,
        streamingFormat = streamingFormat,
        sessionId = sid,
        snapshotProvider = snapshot,
    )

    @Test
    fun `query value is alphabetically ordered with quoting and no version key`() {
        // Manifest, startup, calm buffer -> keys bl,cid,ot,sf,sid,st,su (alphabetical), bl=0.
        val s = session(CmcdStreamType.LIVE) { CmcdPlayerSnapshot(0, false) }
        assertEquals(
            "bl=0,cid=\"$cid\",ot=m,sf=h,sid=\"$sid\",st=l,su",
            s.queryValueForSegment("live.m3u8"),
        )
    }

    @Test
    fun `request mode is CMCD v1 - no v key on any request`() {
        val s = session { CmcdPlayerSnapshot(bufferLengthMs = 4_000, videoBitrateKbps = 2_500) }
        for (segment in listOf("master.m3u8", "init.mp4", "seg0.ts", "audio.m4a", "seg1.ts")) {
            val keys = s.queryValueForSegment(segment).split(",").map { it.substringBefore('=') }
            assertFalse("$segment carries no v", "v" in keys)
        }
    }

    @Test
    fun `live segment carries every agreed request mode key`() {
        val s = session(CmcdStreamType.LIVE) {
            CmcdPlayerSnapshot(
                bufferLengthMs = 3_449,
                buffering = true,
                videoBitrateKbps = 2_500,
                audioBitrateKbps = 128,
                measuredThroughputKbps = 12_345,
            )
        }
        s.onRebuffer()
        assertEquals(
            "bl=3400,br=2500,bs,cid=\"$cid\",mtp=12300,ot=v,sf=h,sid=\"$sid\",st=l,su",
            s.queryValueForSegment("segment_1.ts"),
        )
    }

    @Test
    fun `stream type maps to st l v e`() {
        assertTrue(session(CmcdStreamType.LIVE).queryValueForSegment("live.m3u8").contains(",st=l,"))
        assertTrue(session(CmcdStreamType.VOD).queryValueForSegment("live.m3u8").contains(",st=v,"))
        assertTrue(session(CmcdStreamType.EVENT).queryValueForSegment("live.m3u8").contains(",st=e,"))
    }

    @Test
    fun `streaming format drives sf - default h for HLS, d for DASH`() {
        assertTrue("HLS default", session().queryValueForSegment("live.m3u8").contains(",sf=h,"))
        assertTrue(
            "DASH reports sf=d",
            session(streamingFormat = "d").queryValueForSegment("manifest.mpd").contains(",sf=d,"),
        )
        // A DASH init/media segment on a DASH session still carries sf=d.
        assertTrue(session(streamingFormat = "d").queryValueForSegment("seg1.m4s").contains(",sf=d,"))
    }

    @Test
    fun `bs is absent without a stall, buffering alone included`() {
        assertFalse(session().queryValueForSegment("seg.ts").contains("bs"))
        assertFalse(
            "buffering alone (start, seek) is not a stall",
            session { CmcdPlayerSnapshot(buffering = true) }.queryValueForSegment("seg.ts").contains("bs"),
        )
    }

    @Test
    fun `buffer length is rounded to the nearest 100 ms`() {
        fun bl(ms: Long) = session { CmcdPlayerSnapshot(bufferLengthMs = ms) }
            .queryValueForSegment("live.m3u8").substringBefore(',')
        assertEquals("bl=0", bl(49))
        assertEquals("bl=100", bl(50))
        assertEquals("bl=1200", bl(1_234))
        assertEquals("bl=0", bl(-5))
    }

    @Test
    fun `br is the video bitrate on video and init, the audio bitrate on audio, absent on manifests`() {
        val snapshot = CmcdPlayerSnapshot(videoBitrateKbps = 2_500, audioBitrateKbps = 128)
        assertTrue(session { snapshot }.queryValueForSegment("seg.ts").contains(",br=2500,"))
        assertTrue(session { snapshot }.queryValueForSegment("init.mp4").contains(",br=2500,"))
        assertTrue(session { snapshot }.queryValueForSegment("audio.m4a").contains(",br=128,"))
        assertFalse(session { snapshot }.queryValueForSegment("live.m3u8").contains("br="))
        assertFalse(session { snapshot }.queryValueForSegment("license.key").contains("br="))
    }

    @Test
    fun `br is the requested segment's rendition when known, not the playing one`() {
        // Mid upswitch: the decoder still plays 800 kbps from the buffer, the loader fetches 2500.
        val snapshot = CmcdPlayerSnapshot(videoBitrateKbps = 800, audioBitrateKbps = 64)
        assertTrue(session { snapshot }.queryValueForSegment("seg.ts", 4_000, 2_500).contains(",br=2500,"))
        assertTrue(session { snapshot }.queryValueForSegment("init.mp4", null, 2_500).contains(",br=2500,"))
        assertTrue(session { snapshot }.queryValueForSegment("audio.m4a", 4_000, 128).contains(",br=128,"))
        assertTrue("unknown falls back", session { snapshot }.queryValueForSegment("seg.ts", 4_000, null).contains(",br=800,"))
        assertFalse(session { snapshot }.queryValueForSegment("live.m3u8", null, 2_500).contains("br="))
    }

    @Test
    fun `br and mtp are left out while unknown`() {
        val value = session { CmcdPlayerSnapshot(videoBitrateKbps = null, measuredThroughputKbps = 0) }
            .queryValueForSegment("seg.ts")
        assertFalse(value.contains("br="))
        assertFalse(value.contains("mtp="))
    }

    @Test
    fun `mtp is rounded to the nearest 100 kbps`() {
        assertTrue(session { CmcdPlayerSnapshot(measuredThroughputKbps = 5_050) }.queryValueForSegment("live.m3u8").contains(",mtp=5100,"))
        assertTrue(session { CmcdPlayerSnapshot(measuredThroughputKbps = 5_049) }.queryValueForSegment("live.m3u8").contains(",mtp=5000,"))
    }

    @Test
    fun `su survives manifests and the first segment then drops`() {
        val s = session { CmcdPlayerSnapshot(bufferLengthMs = 10) }
        assertTrue("master manifest keeps su", s.queryValueForSegment("master.m3u8").endsWith(",su"))
        assertTrue("media manifest keeps su", s.queryValueForSegment("chunklist.m3u8").endsWith(",su"))
        assertTrue("first segment keeps su", s.queryValueForSegment("seg0.ts").endsWith(",su"))
        assertFalse("second segment drops su", s.queryValueForSegment("seg1.ts").contains("su"))
    }

    @Test
    fun `init segments keep su for the first media segment`() {
        val s = session { CmcdPlayerSnapshot(bufferLengthMs = 10) }
        assertTrue(s.queryValueForSegment("master.m3u8").endsWith(",su"))
        assertTrue("video init", s.queryValueForSegment("video-init.mp4").endsWith(",su"))
        assertTrue("audio init", s.queryValueForSegment("audio-init.mp4").endsWith(",su"))
        assertTrue("first segment", s.queryValueForSegment("video-1.m4s").endsWith(",su"))
        assertFalse(s.queryValueForSegment("video-2.m4s").contains("su"))
    }

    @Test
    fun `su comes back while the buffer is empty after startup`() {
        var starved = false
        val s = session { CmcdPlayerSnapshot(bufferLengthMs = 10, buffering = starved) }
        s.queryValueForSegment("seg0.ts")
        assertFalse(s.queryValueForSegment("seg1.ts").contains("su"))
        starved = true
        assertTrue("rebuffering", s.queryValueForSegment("seg2.ts").endsWith(",su"))
        starved = false
        assertFalse(s.queryValueForSegment("seg3.ts").contains("su"))
    }

    @Test
    fun `bs goes once per stall, on the next media segment`() {
        val s = session { CmcdPlayerSnapshot(buffering = true) }
        s.onRebuffer()
        assertFalse("a manifest refresh does not take it", s.queryValueForSegment("live.m3u8").contains(",bs"))
        assertFalse(s.queryValueForSegment("init.mp4").contains(",bs"))
        assertTrue(s.queryValueForSegment("seg1.ts").contains(",bs,"))
        assertFalse("still buffering, same stall", s.queryValueForSegment("seg2.ts").contains(",bs"))
        s.onRebuffer()
        assertTrue("the next stall", s.queryValueForSegment("audio3.m4a").contains(",bs,"))
    }

    @Test
    fun `object type is derived from the last path segment`() {
        val s = session()
        assertEquals(CmcdObjectType.MANIFEST, s.objectTypeForSegment("live.m3u8"))
        assertEquals(CmcdObjectType.MANIFEST, s.objectTypeForSegment("manifest.mpd"))
        assertEquals(CmcdObjectType.VIDEO, s.objectTypeForSegment("segment_00042.ts"))
        assertEquals(CmcdObjectType.VIDEO, s.objectTypeForSegment("chunk.m4s"))
        assertEquals(CmcdObjectType.VIDEO, s.objectTypeForSegment("bbb_1920x1080_15.m4v"))
        assertEquals(CmcdObjectType.AUDIO, s.objectTypeForSegment("audio.aac"))
        assertEquals(CmcdObjectType.AUDIO, s.objectTypeForSegment("audio.m4a"))
        assertEquals(CmcdObjectType.INIT, s.objectTypeForSegment("init.mp4"))
        assertEquals(CmcdObjectType.VIDEO, s.objectTypeForSegment("movie.mp4"))
        assertEquals(CmcdObjectType.OTHER, s.objectTypeForSegment("license.key"))
        assertEquals(CmcdObjectType.OTHER, s.objectTypeForSegment(null))
    }

    @Test
    fun `ot is reflected in the query`() {
        // Fresh session per case so startup (su) doesn't cross-contaminate; default st=l avoids a
        // collision with the ot=v token.
        assertTrue(session().queryValueForSegment("live.m3u8").contains(",ot=m,"))
        assertTrue(session().queryValueForSegment("seg.ts").contains(",ot=v,"))
        assertTrue(session().queryValueForSegment("audio.m4a").contains(",ot=a,"))
        assertTrue(session().queryValueForSegment("init.mp4").contains(",ot=i,"))
    }

    @Test
    fun `d is the duration of audio and video segments, absent elsewhere or while unknown`() {
        assertTrue(session().queryValueForSegment("seg.ts", 4_004).contains(",d=4004,"))
        assertTrue(session().queryValueForSegment("audio.m4a", 6_000).contains(",d=6000,"))
        assertFalse(session().queryValueForSegment("live.m3u8", 4_004).contains(",d="))
        assertFalse(session().queryValueForSegment("init.mp4", 4_004).contains(",d="))
        assertFalse(session().queryValueForSegment("seg.ts", null).contains(",d="))
        assertFalse(session().queryValueForSegment("seg.ts", 0).contains(",d="))
    }
}
