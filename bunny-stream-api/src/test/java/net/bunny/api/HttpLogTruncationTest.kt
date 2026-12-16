package net.bunny.api

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import net.bunny.api.error.BunnyResult
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The live API answers lists chunked, without a `Content-Length`, so the HTTP log cuts every body
 * at 64 KB, and a library with a few dozen streams already passes that. Runs a list through the
 * SDK's own HTTP client, with the cut falling inside a stream key.
 */
class HttpLogTruncationTest {

    private lateinit var server: MockWebServer
    private val httpLog = mutableListOf<String>()

    @Before
    fun setUp() {
        BunnyStreamApi.release()
        server = MockWebServer().apply { start() }
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } answers {
            if (firstArg<String>() == "BunnyLive/HTTP") httpLog += secondArg<String>()
            0
        }
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
        BunnyStreamApi.release()
        server.shutdown()
    }

    @Test
    fun `a key cut in half where a long list is cut for the log does not reach the log`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setChunkedBody(listCutInsideKey(), CHUNK_BYTES),
        )
        val sdk = BunnyStreamApi.create(
            fakeContext(),
            BunnyStreamConfig(ACCESS_KEY, LIBRARY_ID, baseApi = server.url("/").toString().trimEnd('/')),
        )

        val result = runBlocking { sdk.liveStreamRepository.listLiveStreams(LIBRARY_ID) }

        // The app still reads every key: only the log is redacted.
        val streams = (result as BunnyResult.Ok).value.items
        assertEquals(CUT_KEY, streams.single { it.id == "cut" }.streamKey)
        val logged = httpLog.single { it.startsWith("<-- 200") }
        assertTrue("the body was not cut for the log", logged.length < LOG_LIMIT + 1_000)
        assertFalse(logged.takeLast(200), KEY_PREFIX in logged)
        assertTrue(logged.takeLast(200), logged.endsWith("\"streamKey\":\"***\""))
    }

    /** A list whose 65,536th byte falls in the middle of [CUT_KEY]. */
    private fun listCutInsideKey(): String {
        val head = """{"totalItems":32,"currentPage":1,"itemsPerPage":100,"items":["""
        val filler = (1..30).joinToString(",", postfix = ",") { i ->
            """{"guid":"f$i","title":"filler","streamKey":"${KEY_PREFIX}filler$i",""" +
                """"description":"${"x".repeat(1_700)}"}"""
        }
        val beforeKey = """{"guid":"cut","title":"cut","description":""""
        val keyStart = """","streamKey":""""
        val used = head.length + filler.length + beforeKey.length + keyStart.length
        // Pad the description so the cut lands 12 characters into the key.
        val padding = "y".repeat(LOG_LIMIT - 12 - used)
        val tail = """"},{"guid":"after","title":"after","streamKey":"${KEY_PREFIX}after"}]}"""
        return head + filler + beforeKey + padding + keyStart + CUT_KEY + tail
    }

    private fun fakeContext(): Context {
        val preferences = mockk<SharedPreferences>(relaxed = true)
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns context
        every { context.getSharedPreferences(any(), any()) } returns preferences
        return context
    }

    private companion object {
        const val ACCESS_KEY = "8f2c1a94-0e3d-4b77-9a51-6c8de2f04b13"
        const val LIBRARY_ID = 694192L
        const val LOG_LIMIT = 64 * 1024
        const val CHUNK_BYTES = 4_096
        const val KEY_PREFIX = "bunnylive_"
        const val CUT_KEY = "${KEY_PREFIX}0123456789abcdef0123456789abcdef"
    }
}
