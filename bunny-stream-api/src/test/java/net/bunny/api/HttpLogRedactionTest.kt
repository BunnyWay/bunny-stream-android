package net.bunny.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The SDK logs API request and response bodies to logcat (tag `BunnyLive/HTTP`), in release
 * builds too. Live stream bodies carry stream keys, so the log must not.
 */
class HttpLogRedactionTest {

    @Test
    fun `a stream's key and its outputs' keys are hidden`() {
        val body = """{"guid":"s","streamKey":"bunnylive_secret","outputs":[""" +
            """{"endpoint":"rtmp://a.example/live2","streamKey":"yt-secret"}]}"""

        val logged = redactBodySecrets(body)

        assertEquals(
            """{"guid":"s","streamKey":"***","outputs":[""" +
                """{"endpoint":"rtmp://a.example/live2","streamKey":"***"}]}""",
            logged,
        )
    }

    @Test
    fun `an SRT URL keeps its host and port but not the query with the key`() {
        val body = """{"srt":{"primaryIngestUrl":"srt://global.srt.example:8890?mode=caller""" +
            """&streamid=publish:live/bunnylive_secret&latency=120000","backupIngestUrl":null}}"""

        val logged = redactBodySecrets(body)

        assertEquals(
            """{"srt":{"primaryIngestUrl":"srt://global.srt.example:8890?***","backupIngestUrl":null}}""",
            logged,
        )
    }

    @Test
    fun `the library's auto-create key is hidden whatever its case`() {
        val logged = redactBodySecrets("""{"Live":{"AutoCreate":{"Enabled":true,"StreamKey" : "lib-secret"}}}""")

        assertFalse(logged, "lib-secret" in logged)
        assertTrue(logged, "\"StreamKey\" : \"***\"" in logged)
    }

    @Test
    fun `an empty or null key and other fields stay as they are`() {
        val body = """{"title":"streamKey","streamKey":"","rtmp":{"primaryIngestUrl":"rtmp://a/live"},""" +
            """"outputs":[{"streamKey":null}]}"""

        assertEquals(body, redactBodySecrets(body))
    }

    @Test
    fun `a key cut off where a long body is cut for the log is hidden too`() {
        assertEquals(
            """[{"guid":"a","streamKey":"***"""",
            redactBodySecrets("""[{"guid":"a","streamKey":"bunnylive_01"""),
        )
        assertEquals("""[{"streamKey":"***"""", redactBodySecrets("""[{"streamKey":"bunny\\"""))
    }

    @Test
    fun `an SRT URL with escaped slashes or an upper-case scheme is hidden too`() {
        assertEquals(
            """{"u":"srt:\/\/a.example:8890?***","v":"SRT://b.example:8890?***"}""",
            redactBodySecrets("""{"u":"srt:\/\/a.example:8890?streamid=k","v":"SRT://b.example:8890?streamid=k"}"""),
        )
    }

    @Test
    fun `an escaped quote inside a key does not end the match early`() {
        val logged = redactBodySecrets("""{"streamKey":"a\"b","title":"t"}""")

        assertEquals("""{"streamKey":"***","title":"t"}""", logged)
    }
}
