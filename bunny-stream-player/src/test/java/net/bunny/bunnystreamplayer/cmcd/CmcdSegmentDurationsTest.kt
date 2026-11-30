package net.bunny.bunnystreamplayer.cmcd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CmcdSegmentDurationsTest {

    @Test
    fun `a recorded segment is found by its url, an unknown one is not`() {
        val d = CmcdSegmentDurations()
        d.put("https://cdn/guid/720p/video0.ts", 4_004)
        assertEquals(4_004L, d.durationMs("https://cdn/guid/720p/video0.ts"))
        assertNull(d.durationMs("https://cdn/guid/720p/video1.ts"))
    }

    @Test
    fun `segments without a positive duration are left out`() {
        val d = CmcdSegmentDurations()
        d.put("a.ts", 0)
        d.put("b.ts", -1)
        assertNull(d.durationMs("a.ts"))
        assertNull(d.durationMs("b.ts"))
    }

    @Test
    fun `the oldest segments go first once the bound is reached`() {
        val d = CmcdSegmentDurations(maxEntries = 2)
        d.put("1.ts", 1_000)
        d.put("2.ts", 2_000)
        d.put("3.ts", 3_000)
        assertNull(d.durationMs("1.ts"))
        assertEquals(2_000L, d.durationMs("2.ts"))
        assertEquals(3_000L, d.durationMs("3.ts"))
    }
}
