package net.bunny.bunnystreamplayer.cmcd

/**
 * What the HLS playlists the player loaded say about each segment, for request-mode keys that a
 * segment request cannot carry by itself: its duration (`d`) and the bitrate of the rendition it
 * belongs to (`br`).
 *
 * A segment request carries nothing but its URL, so both are looked up by the segment's absolute
 * URL, resolved against its playlist the way the player resolves it. The bitrate is that of the
 * rendition whose media playlist listed the segment, so a segment fetched for an up- or downswitch
 * reports its own rendition even while the decoder still plays the old one from the buffer.
 *
 * Bounded, oldest first out: a live playlist adds segments on every refresh. Thread-safe: written
 * on the loader thread that read a playlist, read on the loader threads of segment requests.
 */
internal class CmcdSegmentIndex(private val maxEntries: Int = MAX_ENTRIES) {

    private class Segment(val durationMs: Long?, val bitrateKbps: Long?)

    private val segments = bounded<Segment>(maxEntries)

    /** Media playlist URL to the bitrate its multivariant playlist declared for it. */
    private val renditions = bounded<Long>(MAX_RENDITIONS)

    /** Records the bitrate of the rendition whose media playlist is at [playlistUrl]. */
    fun putRendition(playlistUrl: String, bitrateKbps: Long) {
        if (bitrateKbps <= 0) return
        synchronized(this) { renditions[playlistUrl] = bitrateKbps }
    }

    /** The bitrate of the rendition whose media playlist is at [playlistUrl], null when unknown. */
    fun renditionBitrateKbps(playlistUrl: String): Long? = synchronized(this) { renditions[playlistUrl] }

    /**
     * Records the segment at [url]; non-positive values count as unknown, and a segment with
     * neither is left out.
     */
    fun put(url: String, durationMs: Long?, bitrateKbps: Long? = null) {
        val duration = durationMs?.takeIf { it > 0 }
        val bitrate = bitrateKbps?.takeIf { it > 0 }
        if (duration == null && bitrate == null) return
        synchronized(this) { segments[url] = Segment(duration, bitrate) }
    }

    /** The duration of the segment at [url] in ms, or null when no loaded playlist listed it. */
    fun durationMs(url: String): Long? = synchronized(this) { segments[url]?.durationMs }

    /** The bitrate of the rendition the segment at [url] belongs to, or null when unknown. */
    fun bitrateKbps(url: String): Long? = synchronized(this) { segments[url]?.bitrateKbps }

    internal companion object {
        /** Several hours of 2-6 s segments across a few renditions; a live window is far smaller. */
        const val MAX_ENTRIES = 4_000

        /** Far more renditions than a multivariant playlist lists, across a few reloads of it. */
        const val MAX_RENDITIONS = 64

        private fun <V> bounded(max: Int) = object : LinkedHashMap<String, V>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?): Boolean = size > max
        }
    }
}
