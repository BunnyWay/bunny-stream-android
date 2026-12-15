package net.bunny.bunnystreamcameraupload.data

import com.pedro.common.UrlParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.bunny.api.BuildConfig
import net.bunny.api.error.BunnyResult
import net.bunny.api.livestream.domain.model.IngestUrls
import net.bunny.api.livestream.domain.model.LiveIngestEndpoints
import net.bunny.api.livestream.domain.model.LiveStream
import net.bunny.bunnystreamcameraupload.LiveIngestProtocol
import net.bunny.bunnystreamcameraupload.domain.ResolvedIngest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The camera publishes to the stream's own primary and backup ingest for the protocol it was asked
 * for, and never sends a broadcast that asked for RTMPS over plain RTMP.
 */
class LiveIngestProtocolTest {

    @Test
    fun `RTMP publishes to the stream's RTMP primary and backup`() {
        val ingest = prepare(apiStream(), LiveIngestProtocol.RTMP)

        assertEquals("rtmp://global.rtmp.mediadelivery.net/live/$KEY", ingest.primaryUrl)
        assertEquals("rtmp://global-backup.rtmp.mediadelivery.net/live/$KEY", ingest.backupUrl)
    }

    @Test
    fun `RTMP stays the default`() {
        val repository = DefaultRecordingRepository(Dispatchers.Unconfined, sdk = { SdkWith(apiStream()) })
        val result = runBlocking { repository.prepareLiveBroadcast(LIBRARY_ID, STREAM_ID) }

        assertEquals("rtmp://global.rtmp.mediadelivery.net/live/$KEY", (result as BunnyResult.Ok).value.primaryUrl)
    }

    @Test
    fun `RTMPS publishes to the stream's RTMPS primary and backup`() {
        val ingest = prepare(apiStream(), LiveIngestProtocol.RTMPS)

        assertEquals("rtmps://global.rtmp.mediadelivery.net:443/live/$KEY", ingest.primaryUrl)
        assertEquals("rtmps://global-backup.rtmp.mediadelivery.net:443/live/$KEY", ingest.backupUrl)
    }

    @Test
    fun `RTMPS URLs connect with TLS to port 443 and publish the key`() {
        val ingest = prepare(apiStream(), LiveIngestProtocol.RTMPS)

        for (url in listOfNotNull(ingest.primaryUrl, ingest.backupUrl)) {
            val parsed = UrlParser.parse(url, arrayOf("rtmp", "rtmps", "rtmpt", "rtmpts"))
            assertEquals(url, "rtmps", parsed.scheme)
            assertEquals(url, 443, parsed.port)
            assertEquals(url, "live", parsed.getAppName())
            assertEquals(url, KEY, parsed.getStreamName())
        }
    }

    @Test
    fun `RTMPS without RTMPS endpoints falls back to the RTMPS default, never to RTMP`() {
        val stream = apiStream().copy(
            ingestEndpoints = LiveIngestEndpoints(rtmp = RTMP_URLS, rtmps = null, srt = null),
        )

        val ingest = prepare(stream, LiveIngestProtocol.RTMPS)

        assertEquals("${BuildConfig.LIVE_RTMPS_ENDPOINT}/$KEY", ingest.primaryUrl)
        assertTrue(ingest.primaryUrl, ingest.primaryUrl.startsWith("rtmps://"))
        assertNull(ingest.backupUrl)
    }

    @Test
    fun `an ingest override is used as given and the backup follows the protocol`() {
        val ingest = prepare(
            apiStream(),
            LiveIngestProtocol.RTMPS,
            override = "rtmps://regional.example.net:443/live/",
        )

        assertEquals("rtmps://regional.example.net:443/live/$KEY", ingest.primaryUrl)
        assertEquals("rtmps://global-backup.rtmp.mediadelivery.net:443/live/$KEY", ingest.backupUrl)
    }

    private fun prepare(
        stream: LiveStream,
        protocol: LiveIngestProtocol,
        override: String? = null,
    ): ResolvedIngest {
        val repository = DefaultRecordingRepository(Dispatchers.Unconfined, sdk = { SdkWith(stream) })
        val result = runBlocking { repository.prepareLiveBroadcast(LIBRARY_ID, STREAM_ID, override, protocol) }
        return (result as? BunnyResult.Ok)?.value ?: throw AssertionError("expected ingest URLs, was $result")
    }

    private companion object {
        const val KEY = "test-stream-key"

        val RTMP_URLS = IngestUrls(
            primary = "rtmp://global.rtmp.mediadelivery.net/live",
            backup = "rtmp://global-backup.rtmp.mediadelivery.net/live",
        )

        /** What the API returns for a stream: the RTMP pair at the top and every protocol inside. */
        fun apiStream() = liveStream(
            streamKey = KEY,
            primaryIngestUrl = RTMP_URLS.primary,
            backupIngestUrl = RTMP_URLS.backup,
            ingestEndpoints = LiveIngestEndpoints(
                rtmp = RTMP_URLS,
                rtmps = IngestUrls(
                    primary = "rtmps://global.rtmp.mediadelivery.net:443/live",
                    backup = "rtmps://global-backup.rtmp.mediadelivery.net:443/live",
                ),
                srt = null,
            ),
        )
    }
}
