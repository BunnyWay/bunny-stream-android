package net.bunny.bunnystreamplayer.cmcd

/**
 * Segment durations from the HLS media playlists the player loaded, for the request-mode `d` key.
 *
 * A segment request carries nothing but its URL, so the duration is looked up by the segment's
 * absolute URL, resolved against its playlist the way the player resolves it. Bounded, oldest
 * first out: a live playlist adds segments on every refresh. Thread-safe: written on the main
 * thread, read on ExoPlayer's loader threads.
 */
internal class CmcdSegmentDurations(private val maxEntries: Int = MAX_ENTRIES) {

    private val durations = object : LinkedHashMap<String, Long>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean =
            size > maxEntries
    }

    /** Records [url]'s duration; a segment without a positive duration is left out. */
    fun put(url: String, durationMs: Long) {
        if (durationMs <= 0) return
        synchronized(durations) { durations[url] = durationMs }
    }

    /** The duration of the segment at [url] in ms, or null when no loaded playlist listed it. */
    fun durationMs(url: String): Long? = synchronized(durations) { durations[url] }

    internal companion object {
        /** Several hours of 2-6 s segments across a few renditions; a live window is far smaller. */
        const val MAX_ENTRIES = 4_000
    }
}
