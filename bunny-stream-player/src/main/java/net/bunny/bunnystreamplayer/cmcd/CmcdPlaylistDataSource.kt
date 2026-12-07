package net.bunny.bunnystreamplayer.cmcd

import android.annotation.SuppressLint
import android.net.Uri
import androidx.media3.common.util.UriUtil
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.common.Format
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Passes every request through to [upstream] and, for HLS playlists, keeps a copy of the body to
 * record what it says about the segments in [index]: from the multivariant playlist, the bitrate
 * of each rendition; from each media playlist, the duration of its segments (`d`) and the bitrate
 * of the rendition they belong to (`br`).
 *
 * The player only exposes the playlist of the first rendition it picked, while it plays others
 * and separate audio too. Reading each playlist as it loads covers every rendition and every live
 * refresh, and it happens on close, before the player parses the playlist and asks for its
 * segments.
 */
@SuppressLint("UnsafeOptInUsageError")
internal class CmcdPlaylistDataSource(
    private val upstream: DataSource,
    private val index: CmcdSegmentIndex,
) : DataSource {

    private var playlistUri: Uri? = null
    private var body: ByteArrayOutputStream? = null

    override fun addTransferListener(transferListener: TransferListener) =
        upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        val length = upstream.open(dataSpec)
        if (isHlsPlaylist(dataSpec.uri)) {
            playlistUri = dataSpec.uri
            body = ByteArrayOutputStream()
        }
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = upstream.read(buffer, offset, length)
        val copy = body
        if (read > 0 && copy != null) {
            // A playlist this large is not one worth copying; the player still gets all of it.
            if (copy.size() + read > MAX_PLAYLIST_BYTES) body = null else copy.write(buffer, offset, read)
        }
        return read
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        val copy = body
        val uri = playlistUri
        body = null
        playlistUri = null
        try {
            upstream.close()
        } finally {
            if (copy != null && uri != null) record(uri, copy.toByteArray())
        }
    }

    /** Telemetry must never break playback: a playlist that does not parse is skipped. */
    private fun record(uri: Uri, bytes: ByteArray) {
        when (val playlist = runCatching { HlsPlaylistParser().parse(uri, ByteArrayInputStream(bytes)) }.getOrNull()) {
            is HlsMultivariantPlaylist -> for (variant in playlist.variants) {
                variant.format.bitrate.takeIf { it != Format.NO_VALUE }?.let {
                    index.putRendition(variant.url.toString(), it / BITS_PER_KILOBIT)
                }
            }
            is HlsMediaPlaylist -> {
                // Keyed by the URL the player asked for, as the multivariant playlist resolves it.
                val bitrateKbps = index.renditionBitrateKbps(uri.toString())
                for (segment in playlist.segments) {
                    val url = UriUtil.resolve(playlist.baseUri, segment.url)
                    index.put(url, Util.usToMs(segment.durationUs), bitrateKbps)
                    segment.initializationSegment?.let {
                        index.put(UriUtil.resolve(playlist.baseUri, it.url), durationMs = null, bitrateKbps)
                    }
                }
            }
            else -> Unit
        }
    }

    internal class Factory(
        private val upstream: DataSource.Factory,
        private val index: CmcdSegmentIndex,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            CmcdPlaylistDataSource(upstream.createDataSource(), index)
    }

    private companion object {
        /** A long VOD media playlist is tens of KB; multivariant ones are smaller still. */
        const val MAX_PLAYLIST_BYTES = 2 * 1024 * 1024

        const val BITS_PER_KILOBIT = 1_000L

        fun isHlsPlaylist(uri: Uri): Boolean =
            uri.lastPathSegment?.endsWith(".m3u8", ignoreCase = true) == true
    }
}
