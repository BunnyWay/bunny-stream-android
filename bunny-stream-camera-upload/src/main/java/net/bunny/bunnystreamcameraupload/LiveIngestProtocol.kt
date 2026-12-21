package net.bunny.bunnystreamcameraupload

/**
 * The protocol a live broadcast is published over. Set it on
 * [StreamCameraUploadView.liveIngestProtocol] before the broadcast starts.
 *
 * All of them publish to the same live stream with the same stream key; the SDK takes the matching
 * primary and backup ingest URLs from the stream (`LiveStream.ingestEndpoints`).
 */
enum class LiveIngestProtocol {
    /** Plain RTMP (`rtmp://`, port 1935). The video and the stream key travel unencrypted. */
    RTMP,

    /**
     * RTMP over TLS (`rtmps://`, port 443). Encrypts the video and the stream key on the way to
     * Bunny, and port 443 is usually open on networks that block 1935. Each (re)connect adds a TLS
     * handshake.
     */
    RTMPS,

    /**
     * SRT (`srt://`, UDP port 8890). Resends lost packets within a fixed latency window (120 ms on
     * Bunny) instead of stalling like a TCP connection, which helps on lossy mobile networks. Not
     * encrypted: the stream key is part of the URL. The URLs come from the stream as they are, so
     * [StreamCameraUploadView.liveIngestEndpoint] does not apply.
     */
    SRT,
}
