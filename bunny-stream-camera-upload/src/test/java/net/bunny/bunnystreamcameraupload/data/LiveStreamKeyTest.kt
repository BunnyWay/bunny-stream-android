package net.bunny.bunnystreamcameraupload.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.bunny.api.error.BunnyError
import net.bunny.api.error.BunnyResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A stream with no key yet gets one moments after creation, so the camera may retry it. A stream
 * auto-created by publishing with the library's stream key has an empty key and never gets one of
 * its own, so retrying would only burn the failover's attempts.
 */
class LiveStreamKeyTest {

    @Test
    fun `a stream whose key is not issued yet is worth retrying`() {
        val error = prepare(streamKey = null)

        assertTrue("expected InvalidState, was $error", error is BunnyError.InvalidState)
        assertEquals(false, error.isTerminal)
    }

    @Test
    fun `an auto-created stream with an empty key fails for good and says why`() {
        val error = prepare(streamKey = "")

        assertTrue("expected InvalidState, was $error", error is BunnyError.InvalidState)
        assertEquals(true, error.isTerminal)
        assertTrue(error.message, error.message.contains("library's stream key"))
    }

    private fun prepare(streamKey: String?): BunnyError {
        val repository = DefaultRecordingRepository(
            coroutineDispatcher = Dispatchers.Unconfined,
            sdk = { SdkWith(liveStream(streamKey)) },
        )
        val result = runBlocking { repository.prepareLiveBroadcast(LIBRARY_ID, STREAM_ID, ingestEndpoint = null) }
        return (result as? BunnyResult.Err)?.error ?: throw AssertionError("expected an error, was $result")
    }
}
