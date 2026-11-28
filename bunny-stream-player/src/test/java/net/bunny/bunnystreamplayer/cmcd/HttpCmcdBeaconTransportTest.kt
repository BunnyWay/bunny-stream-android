package net.bunny.bunnystreamplayer.cmcd

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Base64

/** [HttpCmcdBeaconTransport] against a local HTTP server: method, headers, body, status handling. */
class HttpCmcdBeaconTransportTest {

    private data class Received(val method: String, val headers: Map<String, String?>, val body: String)

    private val received = mutableListOf<Received>()
    private var status = 204
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/cmcd") { exchange ->
            received += Received(
                method = exchange.requestMethod,
                headers = listOf("Content-Type", "User-Agent", "Authorization")
                    .associateWith { exchange.requestHeaders.getFirst(it) },
                body = exchange.requestBody.readBytes().toString(Charsets.UTF_8),
            )
            exchange.sendResponseHeaders(status, -1)
            exchange.close()
        }
        start()
    }
    private val url = "http://127.0.0.1:${server.address.port}/cmcd"

    @After
    fun stop() = server.stop(0)

    @Test
    fun `posts the batch as text with the user agent and no auth by default`() {
        val transport = HttpCmcdBeaconTransport(CmcdEventEndpoint(endpoint = url), userAgent = "BunnyStream/4.3 (Android 16; Pixel)")
        assertTrue(transport.post("e=ps,sn=1\ne=t,sn=2"))
        val r = received.single()
        assertEquals("POST", r.method)
        assertEquals("e=ps,sn=1\ne=t,sn=2", r.body)
        assertEquals(HttpCmcdBeaconTransport.CONTENT_TYPE, r.headers["Content-Type"])
        assertEquals("BunnyStream/4.3 (Android 16; Pixel)", r.headers["User-Agent"])
        assertNull(r.headers["Authorization"])
    }

    @Test
    fun `a staging endpoint sends basic auth`() {
        val transport = HttpCmcdBeaconTransport(
            CmcdEventEndpoint(endpoint = url, basicAuthUser = "user", basicAuthPassword = "secret"),
            userAgent = null,
        )
        transport.post("e=ps")
        val expected = "Basic " + Base64.getEncoder().encodeToString("user:secret".toByteArray())
        assertEquals(expected, received.single().headers["Authorization"])
    }

    @Test
    fun `status codes decide between done and retry`() {
        val transport = HttpCmcdBeaconTransport(CmcdEventEndpoint(endpoint = url), userAgent = null)
        status = 200; assertTrue(transport.post("x"))
        status = 400; assertTrue("rejected for good, dropped", transport.post("x"))
        status = 429; assertFalse("throttled, retried", transport.post("x"))
        status = 503; assertFalse("server error, retried", transport.post("x"))
    }

    @Test
    fun `no server means retry, not a crash`() {
        server.stop(0)
        val transport = HttpCmcdBeaconTransport(CmcdEventEndpoint(endpoint = url), userAgent = null, timeoutMs = 1_000)
        assertFalse(transport.post("x"))
    }

    @Test
    fun `basic auth password never shows in toString`() {
        val text = CmcdEventEndpoint(endpoint = url, basicAuthUser = "user", basicAuthPassword = "secret").toString()
        assertFalse(text.contains("secret"))
    }
}
