package net.bunny.api.livestream.domain.model

/**
 * Where an encoder publishes a live stream, per protocol: `ingestEndpoints` of a [LiveStream], or
 * [net.bunny.api.livestream.domain.LiveStreamRepository.getLiveIngestEndpoints].
 *
 * @property rtmp RTMP base URLs. Append the stream key to publish.
 * @property rtmps RTMPS (RTMP over TLS) base URLs. Append the stream key to publish.
 * @property srt full SRT URLs that already carry the stream key. Null when SRT ingest is not
 *   configured, when the library has no auto-create stream key, and for a stream auto-created by
 *   publishing with the library's key.
 */
data class LiveIngestEndpoints(
    val rtmp: IngestUrls?,
    val rtmps: IngestUrls?,
    val srt: SrtIngestUrls?,
)

/** Primary and backup ingest base URLs for RTMP or RTMPS. Append the stream key to publish. */
data class IngestUrls(
    val primary: String?,
    val backup: String?,
)

/**
 * Primary and backup SRT ingest URLs. They carry the stream key, so treat them like one:
 * [toString] shows only the scheme, host and port, never the query with the key.
 */
data class SrtIngestUrls(
    val primary: String?,
    val backup: String?,
) {
    override fun toString(): String =
        "SrtIngestUrls(primary=${primary.withoutQuery()}, backup=${backup.withoutQuery()})"
}

/** `srt://host:port?streamid=…` becomes `srt://host:port?***`. */
private fun String?.withoutQuery(): String? =
    this?.let { url -> if ('?' in url) url.substringBefore('?') + "?***" else url }
