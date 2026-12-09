package net.bunny.bunnystreamplayer.cmcd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Record order and content of [CmcdEventReporter], with a fixed context and explicit timestamps. */
class CmcdEventReporterTest {

    private data class Sent(val record: String, val urgent: Boolean)

    private val sid = "11111111-1111-1111-1111-111111111111"
    private val sent = mutableListOf<Sent>()
    private var context = CmcdEventContext(
        playheadMs = 12_345,
        snapshot = CmcdPlayerSnapshot(
            bufferLengthMs = 8_049,
            videoBitrateKbps = 2_500,
            measuredThroughputKbps = 14_260,
        ),
    )

    private fun reporter(streamType: CmcdStreamType = CmcdStreamType.LIVE) = CmcdEventReporter(
        sessionId = sid,
        contentId = "stream-guid",
        streamType = streamType,
        context = { context },
        sink = { record, urgent -> sent += Sent(record, urgent) },
    )

    private fun keys(record: String) = record.split(",").associate {
        it.substringBefore('=') to it.substringAfter('=', "")
    }

    @Test
    fun `a play state record carries every required and recommended key, sorted`() {
        reporter().onStateChange(CmcdPlayState.PLAYING, atMs = 1_790_000_000_000)
        assertEquals(
            "bl=(8000),br=(2500),cid=\"stream-guid\",e=ps,mtp=(14300),pt=12345," +
                "sid=\"$sid\",sn=1,st=l,sta=p,ts=1790000000000,v=2",
            sent.single().record,
        )
        assertTrue("ps is sent at once", sent.single().urgent)
    }

    @Test
    fun `sequence numbers count every record of the session`() {
        val r = reporter()
        r.onStateChange(CmcdPlayState.STARTING, 1)
        r.onStateChange(CmcdPlayState.PLAYING, 2)
        r.onInterval(3)
        r.onBitrateChange(800, 4)
        assertEquals(listOf("1", "2", "3", "4"), sent.map { keys(it.record)["sn"] })
        assertEquals(listOf("ps", "ps", "t", "bc"), sent.map { keys(it.record)["e"] })
        assertEquals(listOf("1", "2", "3", "4"), sent.map { keys(it.record)["ts"] })
    }

    @Test
    fun `a session taken over as another stream type reports it, keeping sid and sn`() {
        // The live screen opens the waiting session as `l`; the ended stream's recording plays as `v`.
        val r = reporter(CmcdStreamType.LIVE)
        r.setWaiting(true, 1)
        r.streamType = CmcdStreamType.VOD
        r.onStateChange(CmcdPlayState.STARTING, 2)
        assertEquals(listOf("l", "v"), sent.map { keys(it.record)["st"] })
        assertEquals(listOf("1", "2"), sent.map { keys(it.record)["sn"] })
        assertEquals(setOf("\"$sid\""), sent.map { keys(it.record)["sid"] }.toSet())
    }

    @Test
    fun `a fatal state sends ps then e, both urgent`() {
        reporter().onStateChange(CmcdPlayState.FATAL, 10)
        assertEquals(listOf("ps", "e"), sent.map { keys(it.record)["e"] })
        assertTrue(sent.all { keys(it.record)["sta"] == "f" && it.urgent })
    }

    @Test
    fun `bc reports the new bitrate, not the snapshot's, and is not urgent`() {
        val r = reporter()
        r.onStateChange(CmcdPlayState.PLAYING, 1)
        r.onBitrateChange(toKbps = 4_500, atMs = 2)
        val bc = sent.last()
        assertEquals("(4500)", keys(bc.record)["br"])
        assertEquals("p", keys(bc.record)["sta"])
        assertFalse(bc.urgent)
    }

    @Test
    fun `heartbeats go out only while a playback is active`() {
        val r = reporter()
        r.onInterval(1) // nothing reported yet
        assertTrue(sent.isEmpty())
        r.onStateChange(CmcdPlayState.PAUSED, 2)
        r.onInterval(3) // paused still counts as an active session
        r.onStateChange(CmcdPlayState.ENDED, 4)
        r.onInterval(5)
        assertEquals(listOf("ps", "t", "ps"), sent.map { keys(it.record)["e"] })
        assertFalse(sent[1].urgent)
    }

    @Test
    fun `waiting sends ce at once and on every interval, without sta or playback keys`() {
        val r = reporter()
        r.setWaiting(true, 100)
        r.setWaiting(true, 150) // already waiting, no extra record
        r.onInterval(30_100)
        assertEquals(2, sent.size)
        val first = keys(sent.first().record)
        assertEquals("ce", first["e"])
        assertEquals("\"waiting\"", first["cen"])
        assertEquals("l", first["st"])
        assertEquals("2", first["v"])
        for (absent in listOf("sta", "pt", "bl", "br", "mtp")) assertFalse("$absent on waiting", absent in first)
        assertEquals(listOf("1", "2"), sent.map { keys(it.record)["sn"] })
        // The first goes out at once; the heartbeat ones with the next batch.
        assertEquals(listOf(true, false), sent.map { it.urgent })
    }

    @Test
    fun `the first state change ends waiting, and heartbeats switch to t`() {
        val r = reporter()
        r.setWaiting(true, 0)
        r.onStateChange(CmcdPlayState.STARTING, 1_000)
        assertFalse(r.waiting)
        r.onInterval(31_000)
        assertEquals(listOf("ce", "ps", "t"), sent.map { keys(it.record)["e"] })
    }

    @Test
    fun `unknown playhead, bitrate and throughput are left out`() {
        context = CmcdEventContext(playheadMs = null, snapshot = CmcdPlayerSnapshot(bufferLengthMs = 0))
        reporter(CmcdStreamType.VOD).onStateChange(CmcdPlayState.STARTING, 5)
        val k = keys(sent.single().record)
        assertEquals("(0)", k["bl"])
        assertEquals("v", k["st"])
        for (absent in listOf("pt", "br", "mtp")) assertFalse("$absent while unknown", absent in k)
    }

    @Test
    fun `a waiting record matches Bunny's example apart from sn`() {
        reporter().setWaiting(true, 1_790_000_000_000)
        assertEquals(
            "cen=\"waiting\",cid=\"stream-guid\",e=ce,sid=\"$sid\",sn=1,st=l,ts=1790000000000,v=2",
            sent.single().record,
        )
    }

    @Test
    fun `a fatal error's e record carries the error code as ec, its ps does not`() {
        reporter().onStateChange(CmcdPlayState.FATAL, 10, errorCode = "ERROR_CODE_IO_BAD_HTTP_STATUS")
        val (ps, e) = sent.map { keys(it.record) }
        assertEquals("(\"ERROR_CODE_IO_BAD_HTTP_STATUS\")", e["ec"])
        assertFalse("ec" in ps)
    }

    @Test
    fun `a fatal error without a code sends no ec`() {
        reporter().onStateChange(CmcdPlayState.FATAL, 10)
        assertTrue(sent.none { "ec" in keys(it.record) })
    }

    @Test
    fun `a fatal http error's e record carries the status as rc`() {
        reporter().onStateChange(CmcdPlayState.FATAL, 10, errorCode = "ERROR_CODE_IO_BAD_HTTP_STATUS", responseCode = 403)
        val (ps, e) = sent.map { keys(it.record) }
        assertEquals("403", e["rc"])
        assertFalse("rc" in ps)
    }
}
