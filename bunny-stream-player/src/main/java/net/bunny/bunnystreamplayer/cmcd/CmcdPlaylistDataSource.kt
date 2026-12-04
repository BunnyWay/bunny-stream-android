package net.bunny.bunnystreamplayer.cmcd

import android.annotation.SuppressLint
import android.net.Uri
import androidx.media3.common.util.UriUtil
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Passes every request through to [upstream] and, for HLS playlists, keeps a copy of the body to
 * record its segment durations in [durations], for the request-mode `d` key.
 *
 * The player only exposes the playlist of the first rendition it picked, while it plays others
 * and separate audio too. Reading each media playlist as it loads covers every rendition and
 * every live refresh, and it happens on close, before the player parses the playlist and asks for
 * its segments.
 */
@SuppressLint("UnsafeOptInUsageError")
internal class CmcdPlaylistDataSource(
    private val upstream: DataSource,
    private val durations: CmcdSegmentDurations,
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
        val playlist = runCatching { HlsPlaylistParser().parse(uri, ByteArrayInputStream(bytes)) }
            .getOrNull() as? HlsMediaPlaylist ?: return
        for (segment in playlist.segments) {
            durations.put(UriUtil.resolve(playlist.baseUri, segment.url), Util.usToMs(segment.durationUs))
        }
    }

    internal class Factory(
        private val upstream: DataSource.Factory,
        private val durations: CmcdSegmentDurations,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            CmcdPlaylistDataSource(upstream.createDataSource(), durations)
    }

    private companion object {
        /** A long VOD media playlist is tens of KB; multivariant ones are smaller still. */
        const val MAX_PLAYLIST_BYTES = 2 * 1024 * 1024

        fun isHlsPlaylist(uri: Uri): Boolean =
            uri.lastPathSegment?.endsWith(".m3u8", ignoreCase = true) == true
    }
}
