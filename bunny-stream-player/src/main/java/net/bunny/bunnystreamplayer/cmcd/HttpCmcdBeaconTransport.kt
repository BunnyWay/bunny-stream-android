package net.bunny.bunnystreamplayer.cmcd

import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

/**
 * Where CMCD v2 event-mode beacons go.
 *
 * @param endpoint the collector URL. Production by default; a staging URL only ever comes from
 *   configuration, never from a build flag.
 * @param basicAuthUser with [basicAuthPassword], HTTP basic auth for a staging collector. Both
 *   null for production.
 */
internal data class CmcdEventEndpoint(
    val endpoint: String = DEFAULT_ENDPOINT,
    val basicAuthUser: String? = null,
    val basicAuthPassword: String? = null,
) {
    override fun toString(): String = "CmcdEventEndpoint(endpoint=$endpoint, basicAuth=${basicAuthUser != null})"

    internal companion object {
        const val DEFAULT_ENDPOINT = "https://player.mediadelivery.net/cmcd"
    }
}

/**
 * Posts a batch of CMCD records, one per line, to [CmcdEventEndpoint.endpoint].
 *
 * A 2xx is delivered. A 4xx other than 408 and 429 means the collector will never take this batch,
 * so it is dropped instead of retried forever. Anything else (5xx, 408, 429, no network) is retried.
 */
internal class HttpCmcdBeaconTransport(
    private val config: CmcdEventEndpoint,
    private val userAgent: String?,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
) : CmcdBeaconTransport {

    override fun post(body: String): Boolean {
        val connection = URL(config.endpoint).openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.setRequestProperty("Content-Type", CONTENT_TYPE)
            userAgent?.let { connection.setRequestProperty("User-Agent", it) }
            basicAuthHeader()?.let { connection.setRequestProperty("Authorization", it) }
            val bytes = body.toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val code = connection.responseCode
            val done = isDone(code)
            if (!done || code !in 200..299) logWarn("CMCD beacon batch got HTTP $code (${if (done) "dropped" else "will retry"})")
            done
        } catch (e: java.io.IOException) {
            logWarn("CMCD beacon batch failed, will retry: ${e.message}")
            false
        } finally {
            connection.disconnect()
        }
    }

    private fun basicAuthHeader(): String? {
        val user = config.basicAuthUser ?: return null
        val password = config.basicAuthPassword.orEmpty()
        val token = Base64.getEncoder().encodeToString("$user:$password".toByteArray(Charsets.UTF_8))
        return "Basic $token"
    }

    private fun logWarn(message: String) {
        // android.util.Log is a stub in JVM unit tests; telemetry logging must never throw.
        runCatching { Log.w(TAG, message) }
    }

    internal companion object {
        private const val TAG = "CmcdBeacon"
        const val DEFAULT_TIMEOUT_MS = 10_000

        /**
         * Not confirmed with bunny.net yet: the collector's expected Content-Type is an open
         * question in the iOS plan too. `text/cmcd` names the one-record-per-line CMCD text form.
         */
        const val CONTENT_TYPE = "text/cmcd"

        fun isDone(code: Int): Boolean = when (code) {
            in 200..299 -> true
            408, 429 -> false
            in 400..499 -> true
            else -> false
        }
    }
}
