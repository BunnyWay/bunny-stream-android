package net.bunny.bunnystreamplayer.cmcd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CmcdSegmentIndexTest {

    @Test
    fun `a recorded segment is found by its url, an unknown one is not`() {
        val d = CmcdSegmentIndex()
        d.put("https://cdn/guid/720p/video0.ts", 4_004, 2_500)
        assertEquals(4_004L, d.durationMs("https://cdn/guid/720p/video0.ts"))
        assertEquals(2_500L, d.bitrateKbps("https://cdn/guid/720p/video0.ts"))
        assertNull(d.durationMs("https://cdn/guid/720p/video1.ts"))
        assertNull(d.bitrateKbps("https://cdn/guid/720p/video1.ts"))
    }

    @Test
    fun `non-positive values are unknown, and a segment with neither is left out`() {
        val d = CmcdSegmentIndex()
        d.put("a.ts", 0)
        d.put("b.ts", -1, 0)
        d.put("c.ts", 0, 800)
        d.put("d.ts", 2_000, null)
        assertNull(d.durationMs("a.ts"))
        assertNull(d.durationMs("b.ts"))
        assertNull(d.bitrateKbps("b.ts"))
        assertNull(d.durationMs("c.ts"))
        assertEquals(800L, d.bitrateKbps("c.ts"))
        assertEquals(2_000L, d.durationMs("d.ts"))
        assertNull(d.bitrateKbps("d.ts"))
    }

    @Test
    fun `the oldest segments go first once the bound is reached`() {
        val d = CmcdSegmentIndex(maxEntries = 2)
        d.put("1.ts", 1_000)
        d.put("2.ts", 2_000)
        d.put("3.ts", 3_000)
        assertNull(d.durationMs("1.ts"))
        assertEquals(2_000L, d.durationMs("2.ts"))
        assertEquals(3_000L, d.durationMs("3.ts"))
    }

    @Test
    fun `renditions are found by their media playlist url`() {
        val d = CmcdSegmentIndex()
        d.putRendition("https://cdn/guid/720p/video.m3u8", 2_500)
        d.putRendition("https://cdn/guid/360p/video.m3u8", 0)
        assertEquals(2_500L, d.renditionBitrateKbps("https://cdn/guid/720p/video.m3u8"))
        assertNull(d.renditionBitrateKbps("https://cdn/guid/360p/video.m3u8"))
    }
}
