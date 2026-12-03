package net.bunny.bunnystreamplayer.cmcd

import android.util.Log
import net.bunny.api.CmcdConfig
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
 * @param pullZoneId the library's pull zone (from the `/play` endpoint). The collector files beacons
 *   under it, so it goes on the URL as `pullZoneId`.
 * @param videoLibraryId the library, sent as `videoLibraryId` for extra context.
 */
internal data class CmcdEventEndpoint(
    val endpoint: String = CmcdConfig.DEFAULT_EVENT_ENDPOINT,
    val basicAuthUser: String? = null,
    val basicAuthPassword: String? = null,
    val pullZoneId: Long? = null,
    val videoLibraryId: Long? = null,
) {
    /**
     * The URL beacons are posted to: [endpoint] plus `pullZoneId` and `videoLibraryId` when they
     * are known. A parameter the configured endpoint already carries is kept as configured.
     */
    val url: String
        get() {
            val params = buildList {
                if (pullZoneId != null && !hasParam(PULL_ZONE_PARAM)) add("$PULL_ZONE_PARAM=$pullZoneId")
                if (videoLibraryId != null && !hasParam(LIBRARY_PARAM)) add("$LIBRARY_PARAM=$videoLibraryId")
            }
            if (params.isEmpty()) return endpoint
            val separator = if ('?' in endpoint) "&" else "?"
            return endpoint + separator + params.joinToString("&")
        }

    /** Whether the beacon URL names a pull zone, which the collector requires. */
    val hasPullZone: Boolean
        get() = pullZoneId != null || hasParam(PULL_ZONE_PARAM)

    private fun hasParam(name: String): Boolean =
        endpoint.substringAfter('?', "").substringBefore('#').split('&')
            .any { it.substringBefore('=').equals(name, ignoreCase = true) }

    override fun toString(): String =
        "CmcdEventEndpoint(endpoint=$endpoint, basicAuth=${basicAuthUser != null}, " +
            "pullZoneId=$pullZoneId, videoLibraryId=$videoLibraryId)"

    private companion object {
        const val PULL_ZONE_PARAM = "pullZoneId"
        const val LIBRARY_PARAM = "videoLibraryId"
    }
}

/**
 * Posts a batch of CMCD records, one per line, to [CmcdEventEndpoint.endpoint].
 *
 * A 2xx (the collector answers 202) is delivered. A 4xx other than 408 and 429 means the collector
 * will never take this batch, so it is dropped instead of retried forever. Anything else (5xx, 408,
 * 429, which the collector also sends when its buffer is full, or no network) is retried.
 */
internal class HttpCmcdBeaconTransport(
    private val config: CmcdEventEndpoint,
    private val userAgent: String?,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
) : CmcdBeaconTransport {

    override fun post(body: String): Boolean {
        val connection = URL(config.url).openConnection() as HttpURLConnection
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
         * What Bunny's collector requires (its OpenAPI spec, CTA-5004-B event mode): any other
         * type is refused with 415.
         */
        const val CONTENT_TYPE = "application/cmcd"

        fun isDone(code: Int): Boolean = when (code) {
            in 200..299 -> true
            408, 429 -> false
            in 400..499 -> true
            else -> false
        }
    }
}
