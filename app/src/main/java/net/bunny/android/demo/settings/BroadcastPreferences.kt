package net.bunny.android.demo.settings

import android.content.SharedPreferences

/**
 * Remembers, per live stream, how this device broadcasts to it: dual publish (primary + backup at
 * once) and RTMPS.
 *
 * Both are client-side broadcast options, not properties Bunny stores on the stream, so the demo
 * keeps them locally keyed by stream id: the editor sets them on create/save, and
 * [net.bunny.android.demo.recording.GoLiveActivity] reads them when going live to that stream.
 */
class BroadcastPreferences(private val prefs: SharedPreferences) {

    fun get(streamId: String): BroadcastOptions = BroadcastOptions(
        dualPublish = prefs.getBoolean(streamId, false),
        rtmps = prefs.getBoolean(RTMPS_PREFIX + streamId, false),
    )

    fun set(streamId: String, options: BroadcastOptions) {
        prefs.edit()
            .putBoolean(streamId, options.dualPublish)
            .putBoolean(RTMPS_PREFIX + streamId, options.rtmps)
            .apply()
    }

    private companion object {
        // Dual publish keeps the bare stream id it was stored under before RTMPS was added.
        const val RTMPS_PREFIX = "rtmps:"
    }
}

/** How this device publishes to a live stream; see [BroadcastPreferences]. */
data class BroadcastOptions(
    val dualPublish: Boolean = false,
    val rtmps: Boolean = false,
)
