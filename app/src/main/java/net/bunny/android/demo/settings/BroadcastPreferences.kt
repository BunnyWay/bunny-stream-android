package net.bunny.android.demo.settings

import android.content.SharedPreferences
import net.bunny.bunnystreamcameraupload.LiveIngestProtocol

/**
 * Remembers, per live stream, how this device broadcasts to it: dual publish (primary + backup at
 * once) and the ingest protocol.
 *
 * Both are client-side broadcast options, not properties Bunny stores on the stream, so the demo
 * keeps them locally keyed by stream id: the editor sets them on create/save, and
 * [net.bunny.android.demo.recording.GoLiveActivity] reads them when going live to that stream.
 */
class BroadcastPreferences(private val prefs: SharedPreferences) {

    fun get(streamId: String): BroadcastOptions = BroadcastOptions(
        dualPublish = prefs.getBoolean(streamId, false),
        protocol = prefs.getString(PROTOCOL_PREFIX + streamId, null)
            ?.let { stored -> LiveIngestProtocol.entries.firstOrNull { it.name == stored } }
            ?: LiveIngestProtocol.RTMP,
    )

    fun set(streamId: String, options: BroadcastOptions) {
        prefs.edit()
            .putBoolean(streamId, options.dualPublish)
            .putString(PROTOCOL_PREFIX + streamId, options.protocol.name)
            .apply()
    }

    private companion object {
        // Dual publish keeps the bare stream id it was stored under before the protocol was added.
        const val PROTOCOL_PREFIX = "protocol:"
    }
}

/** How this device publishes to a live stream; see [BroadcastPreferences]. */
data class BroadcastOptions(
    val dualPublish: Boolean = false,
    val protocol: LiveIngestProtocol = LiveIngestProtocol.RTMP,
)
