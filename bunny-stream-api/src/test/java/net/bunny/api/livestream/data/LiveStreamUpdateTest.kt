package net.bunny.api.livestream.data

import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import net.bunny.api.api.ManageLiveStreamsApi
import net.bunny.api.error.BunnyError
import net.bunny.api.error.BunnyResult
import net.bunny.api.http.serverErrorMessage
import net.bunny.api.livestream.domain.model.LiveStreamCreateRequest
import net.bunny.api.livestream.domain.model.LiveStreamPatch
import net.bunny.api.livestream.domain.model.LiveStreamType
import net.bunny.api.livestream.domain.model.RtmpOutput
import net.bunny.api.model.LiveStreamStatus
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The live stream PATCH against a local server: what goes on the wire (above all the `null` that
 * removes a field, which the generated client cannot send) and how the API's error bodies come
 * back. Bodies are the shapes the Stream API answered with on 2026-12-04.
 */
class LiveStreamUpdateTest {

    private lateinit var server: MockWebServer
    private lateinit var repo: DefaultLiveStreamRepository

    @Before
    fun start() {
        server = MockWebServer().apply { start() }
        val api = ManageLiveStreamsApi(server.url("/").toString().trimEnd('/'), OkHttpClient())
        repo = DefaultLiveStreamRepository(api, Dispatchers.Unconfined)
    }

    @After
    fun stop() {
        server.shutdown()
    }

    @Test
    fun `a patch is a merge patch with removals written as null`() = runTest {
        server.enqueue(ok(STREAM_JSON))

        val result = repo.updateLiveStream(
            LIBRARY_ID,
            STREAM_ID,
            LiveStreamPatch {
                title("New title")
                scheduledEndTime("2026-12-05T20:00:00Z")
                scheduledStartTime(null)
                description(null)
            },
        )

        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/library/$LIBRARY_ID/live/$STREAM_ID", request.path)
        assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("application/merge-patch+json"))
        assertEquals(
            JsonParser.parseString(
                """{"title":"New title","scheduledEndTime":"2026-12-05T20:00:00Z",""" +
                    """"scheduledStartTime":null,"description":null}""",
            ),
            request.json(),
        )
        val stream = (result as BunnyResult.Ok).value
        assertEquals(STREAM_ID, stream.id)
        assertEquals(LiveStreamStatus.CREATED, stream.status)
        assertEquals(LiveStreamType.CHANNEL, stream.streamType)
        assertEquals(true, stream.autoStartOnIngestDetected)
    }

    @Test
    fun `stream type goes as its number, outputs as objects or null`() = runTest {
        server.enqueue(ok(STREAM_JSON))
        server.enqueue(ok(STREAM_JSON))

        repo.updateLiveStream(
            LIBRARY_ID,
            STREAM_ID,
            LiveStreamPatch {
                streamType(LiveStreamType.CHANNEL)
                recordVod(false)
                autoStartOnIngestDetected(true)
                outputs(listOf(RtmpOutput("rtmp://a.example/live", "key"), RtmpOutput("rtmp://b.example/live", null)))
            },
        )
        repo.updateLiveStream(LIBRARY_ID, STREAM_ID, LiveStreamPatch { outputs(null) })

        assertEquals(
            JsonParser.parseString(
                """{"streamType":1,"recordVod":false,"autoStartOnIngestDetected":true,"outputs":[""" +
                    """{"endpoint":"rtmp://a.example/live","streamKey":"key"},{"endpoint":"rtmp://b.example/live"}]}""",
            ),
            server.takeRequest().json(),
        )
        assertEquals(JsonParser.parseString("""{"outputs":null}"""), server.takeRequest().json())
    }

    @Test
    fun `an empty patch sends an empty object`() = runTest {
        server.enqueue(ok(STREAM_JSON))

        val result = repo.updateLiveStream(LIBRARY_ID, STREAM_ID, LiveStreamPatch {})

        assertTrue(result is BunnyResult.Ok)
        assertEquals("{}", server.takeRequest().body.readUtf8())
    }

    @Test
    fun `a refused patch carries the server's reason`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(400).setBody(
                """{"data":["StreamType can only be changed before the live stream has started"],""" +
                    """"success":false,"message":"Invalid request","statusCode":400}""",
            ),
        )

        val patch = LiveStreamPatch { streamType(LiveStreamType.CHANNEL) }
        val result = repo.updateLiveStream(LIBRARY_ID, STREAM_ID, patch)

        assertEquals(
            BunnyError.Http(400, "StreamType can only be changed before the live stream has started"),
            (result as BunnyResult.Err).error,
        )
    }

    @Test
    fun `a validation problem carries its field errors`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(400)
                .setHeader("Content-Type", "application/problem+json; charset=utf-8")
                .setBody(
                    """{"type":"https://tools.ietf.org/html/rfc9110#section-15.5.1",""" +
                        """"title":"One or more validation errors occurred.","status":400,""" +
                        """"errors":{"$.foo":["The JSON property 'foo' could not be mapped."]}}""",
                ),
        )

        val result = repo.updateLiveStream(LIBRARY_ID, STREAM_ID, LiveStreamPatch { title("x") })

        assertEquals(
            BunnyError.Http(400, "The JSON property 'foo' could not be mapped."),
            (result as BunnyResult.Err).error,
        )
    }

    @Test
    fun `a server error stays transient`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503).setBody("<html>busy</html>"))

        val result = repo.updateLiveStream(LIBRARY_ID, STREAM_ID, LiveStreamPatch { title("x") })
        val error = (result as BunnyResult.Err).error

        assertEquals(503, error.httpStatus)
        assertEquals("Failed to update live stream", error.message)
        assertFalse(error.isTerminal)
    }

    @Suppress("DEPRECATION")
    @Test
    fun `the old update sends its non-null fields as a patch, outputs included`() = runTest {
        server.enqueue(ok(STREAM_JSON))

        val result = repo.updateLiveStream(
            LIBRARY_ID,
            STREAM_ID,
            LiveStreamCreateRequest(
                title = "t",
                scheduledEndTime = "2026-12-05T20:00:00Z",
                rtmpOutputs = listOf(RtmpOutput("rtmp://a.example/live", "key")),
            ),
        )

        assertEquals(BunnyResult.Ok(Unit), result)
        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals(
            JsonParser.parseString(
                """{"title":"t","scheduledEndTime":"2026-12-05T20:00:00Z",""" +
                    """"outputs":[{"endpoint":"rtmp://a.example/live","streamKey":"key"}]}""",
            ),
            request.json(),
        )
    }

    @Test
    fun `the last value set wins and the builder copies on build`() {
        val builder = LiveStreamPatch.Builder().scheduledEndTime("2026-12-05T20:00:00Z").scheduledEndTime(null)
        val patch = builder.build()
        builder.title("later")

        assertEquals(mapOf("scheduledEndTime" to null), patch.fields)
        assertFalse(patch.isEmpty)
        assertTrue(LiveStreamPatch {}.isEmpty)
    }

    @Test
    fun `unknown stream types read as Event`() {
        assertEquals(LiveStreamType.EVENT, LiveStreamType.fromValue(0))
        assertEquals(LiveStreamType.CHANNEL, LiveStreamType.fromValue(1))
        assertEquals(LiveStreamType.EVENT, LiveStreamType.fromValue(7))
        assertEquals(LiveStreamType.EVENT, LiveStreamType.fromValue(null))
    }

    @Test
    fun `error messages come from the specific reasons, else the summary, else short plain text`() {
        assertEquals("a; b", serverErrorMessage("""{"data":["a","b"],"message":"Invalid request"}"""))
        assertEquals("Invalid request", serverErrorMessage("""{"data":[],"message":"Invalid request"}"""))
        assertEquals("Not allowed", serverErrorMessage("""{"Message":"Not allowed"}"""))
        assertEquals("plain reason", serverErrorMessage("  plain reason "))
        assertNull(serverErrorMessage("<html><body>502</body></html>"))
        assertNull(serverErrorMessage(""))
    }

    private fun ok(body: String) = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json; charset=utf-8")
        .setBody(body)

    private fun RecordedRequest.json() = JsonParser.parseString(body.readUtf8())

    private companion object {
        const val LIBRARY_ID = 694_192L
        const val STREAM_ID = "019f46b5-ee42-721c-90ad-e436e400471f"
        val STREAM_JSON = """
            {"videoLibraryId":694192,"guid":"$STREAM_ID","title":"New title","description":null,
             "public":true,"status":1,"dateCreated":"2026-12-02T08:58:35.448","scheduledStartTime":null,
             "scheduledEndTime":"2026-12-05T20:00:00","streamType":1,"autoStartOnIngestDetected":true,
             "outputs":[],"rtmpOutputs":[],"recordVod":false,"dvrEnabled":false}
        """.trimIndent()
    }
}
