package net.bunny.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CmcdConfigTest {

    @Test
    fun `defaults keep request mode on and event mode off, at Bunny's collector`() {
        val cmcd = BunnyStreamConfig(libraryId = 1).cmcd
        assertTrue(cmcd.requestMode)
        assertFalse(cmcd.eventMode)
        assertEquals("https://player.mediadelivery.net/cmcd", cmcd.eventEndpoint)
        assertNull(cmcd.eventBasicAuth)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `the event endpoint must be an http url`() {
        CmcdConfig(eventEndpoint = "player.mediadelivery.net/cmcd")
    }

    @Test
    fun `the endpoint scheme is case-insensitive`() {
        CmcdConfig(eventEndpoint = "HTTPS://staging.example.com/cmcd")
    }

    @Test
    fun `the basic auth password never shows, not even through the instance config`() {
        val config = BunnyStreamConfig(
            libraryId = 1,
            cmcd = CmcdConfig(
                eventMode = true,
                eventEndpoint = "https://staging.example.com/cmcd",
                eventBasicAuth = CmcdBasicAuth("user", "s3cret"),
            ),
        )
        assertFalse(config.toString().contains("s3cret"))
        assertTrue(config.toString().contains("eventMode=true"))
    }
}
