package net.bunny.api

/**
 * Common Media Client Data (CTA-5004) settings of an SDK instance. CMCD tells Bunny how playback
 * is going (buffer, bitrate, throughput, player state), so it can be measured and tuned on its
 * side. It carries no personal data: a random per-playback session id, the video or stream id and
 * playback figures.
 *
 * Two independent transports:
 *  - **Request mode** ([requestMode], on by default, as since 4.0.0): a `CMCD=` query parameter
 *    on every manifest and segment request to the video's host. CMCD v1.
 *  - **Event mode** ([eventMode], off by default): CMCD v2 beacons with the player state and
 *    events (play state changes, a heartbeat every 30 s, bitrate changes, fatal errors, waiting for
 *    a live stream to start) sent to [eventEndpoint]. Request and event records of one playback
 *    share a session id.
 *
 * @param requestMode attach CMCD to media requests.
 * @param eventMode send CMCD v2 event beacons.
 * @param eventEndpoint where beacons go. Leave the default unless Bunny gives you another one.
 * @param eventBasicAuth credentials for a collector behind HTTP basic auth, such as a staging one.
 *   Null for the default endpoint.
 */
public data class CmcdConfig(
    val requestMode: Boolean = true,
    val eventMode: Boolean = false,
    val eventEndpoint: String = DEFAULT_EVENT_ENDPOINT,
    val eventBasicAuth: CmcdBasicAuth? = null,
) {
    init {
        // The scheme is case-insensitive (RFC 3986): "HTTPS://" from an auto-capitalising keyboard
        // is still a valid endpoint.
        require(
            eventEndpoint.startsWith("https://", ignoreCase = true) ||
                eventEndpoint.startsWith("http://", ignoreCase = true),
        ) {
            "eventEndpoint must be an http(s) URL, was $eventEndpoint"
        }
    }

    public companion object {
        /** Bunny's CMCD collector. */
        public const val DEFAULT_EVENT_ENDPOINT: String = "https://player.mediadelivery.net/cmcd"
    }
}

/** HTTP basic auth credentials for a CMCD collector. The password never shows in [toString]. */
public data class CmcdBasicAuth(
    val user: String,
    val password: String,
) {
    override fun toString(): String = "CmcdBasicAuth(user=$user, password=***)"
}
