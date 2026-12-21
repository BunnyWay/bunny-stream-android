package net.bunny.bunnystreamcameraupload.data

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import net.bunny.api.BuildConfig
import net.bunny.api.BunnyStreamApi
import net.bunny.api.StreamApi
import net.bunny.api.error.BunnyError
import net.bunny.api.error.BunnyResult
import net.bunny.api.error.map
import net.bunny.api.livestream.domain.model.LiveStreamIngestStatus
import net.bunny.api.model.LiveStreamStatus
import net.bunny.api.livestream.domain.model.LiveStream
import net.bunny.api.video.domain.model.CreateVideoRequest
import net.bunny.bunnystreamcameraupload.LiveIngestProtocol
import net.bunny.bunnystreamcameraupload.domain.RecordingRepository
import net.bunny.bunnystreamcameraupload.domain.ResolvedIngest
import net.bunny.bunnystreamcameraupload.util.redactSecrets

internal class DefaultRecordingRepository(
    private val coroutineDispatcher: CoroutineDispatcher,
    /**
     * The instance to work through, resolved per call. The camera view passes its own [bunny] when
     * it has one, so a recording goes to the library that view belongs to rather than to whichever
     * instance happens to be the default.
     */
    private val sdk: () -> StreamApi = { BunnyStreamApi.getInstance() },
) : RecordingRepository {

    companion object {
        private const val TAG = "DefaultRecordingRepository"

        /**
         * Builds the VOD ingest URL. The ingest server accepts a publish only as app="ingest"
         * with stream name "?vid=...&accessKey=...&lib=..." (leading '?' required).
         * RootEncoder's UrlParser needs the '/' to split app from stream name and strips
         * exactly one leading '?' from it — so the URL must carry "/??". Without the slash the
         * app name is parsed as "ingest?" and the server rejects the publish
         * ("Invalid stream data"), which used to leave every camera-upload VOD empty (0 bytes).
         */
        internal fun buildVodIngestUrl(
            rtmpEndpoint: String,
            videoGuid: String,
            accessKey: String,
            libraryId: Long,
        ): String = "${rtmpEndpoint.trimEnd('/')}/??vid=$videoGuid&accessKey=$accessKey&lib=$libraryId"
    }

    override suspend fun prepareRecording(libraryId: Long): BunnyResult<String> =
        withContext(coroutineDispatcher) {
            // One instance for the whole call: the key that signs the ingest URL has to belong to
            // the instance that created the video.
            val sdk = sdk()
            // The VOD ingest authenticates with the key itself, so a playback-only instance cannot
            // record. Say so before creating anything (the create would be refused anyway).
            val accessKey = sdk.config.accessKey ?: return@withContext BunnyResult.Err(
                BunnyError.InvalidState(
                    "Recording needs the library's access key, and this SDK instance was " +
                        "created without one (playback only). Pass the key to " +
                        "BunnyStreamApi.initialize(context, accessKey, libraryId).",
                ),
            )
            val created = sdk.videoRepository.createVideo(
                libraryId = libraryId,
                request = CreateVideoRequest(title = "recording-${System.currentTimeMillis()}"),
            )

            when (created) {
                is BunnyResult.Err -> created
                is BunnyResult.Ok -> {
                    // The repository already turns a 2xx without a guid into BunnyError.Decode,
                    // so an Ok here always carries a usable id.
                    val endpoint = buildVodIngestUrl(
                        rtmpEndpoint = BuildConfig.RTMP_ENDPOINT,
                        videoGuid = created.value.id,
                        accessKey = accessKey,
                        libraryId = libraryId,
                    )
                    Log.d(TAG, "endpoint=${endpoint.redactSecrets()}")
                    BunnyResult.Ok(endpoint)
                }
            }
        }

    override suspend fun startLiveStream(
        libraryId: Long,
        streamId: String,
    ): BunnyResult<Unit> = withContext(coroutineDispatcher) {
        sdk().liveStreamRepository
            .startLiveStream(libraryId, streamId)
            .map { stream ->
                Log.d(TAG, "startLiveStream ok — status=${stream.status}")
                Unit
            }
    }

    override suspend fun stopLiveStream(
        libraryId: Long,
        streamId: String,
    ): BunnyResult<Unit> = withContext(coroutineDispatcher) {
        sdk().liveStreamRepository
            .stopLiveStream(libraryId, streamId)
            .map { stream ->
                Log.d(TAG, "stopLiveStream ok — status=${stream.status}")
                Unit
            }
    }

    override suspend fun getIngestStatus(
        libraryId: Long,
        streamId: String,
    ): BunnyResult<LiveStreamIngestStatus> = withContext(coroutineDispatcher) {
        sdk().liveStreamRepository
            .getLiveStreamStatus(libraryId, streamId)
    }

    override suspend fun prepareLiveBroadcast(
        libraryId: Long,
        streamId: String,
        ingestEndpoint: String?,
        protocol: LiveIngestProtocol,
    ): BunnyResult<ResolvedIngest> = withContext(coroutineDispatcher) {
        when (val result = sdk().liveStreamRepository.getLiveStream(libraryId, streamId)) {
            is BunnyResult.Err -> result
            is BunnyResult.Ok -> {
                val stream = result.value
                val streamKey = stream.streamKey
                when {
                    // A terminal stream can't be re-published — Bunny rejects it at the RTMP layer
                    // with an opaque error ("stream ended, publishing not allowed"), and the
                    // failover would burn several retries before giving up. Fail fast with a clear
                    // message so the caller can guide the user to create a new stream.
                    stream.status == LiveStreamStatus.ENDED ||
                        stream.status == LiveStreamStatus.VOD_PROCESSING ->
                        BunnyResult.Err(
                            BunnyError.InvalidState(
                                "This live stream has ended and can't be restarted — create a new stream.",
                            ),
                        )

                    streamKey == null ->
                        BunnyResult.Err(
                            BunnyError.InvalidState(
                                message = "Live stream $streamId has no stream key yet, cannot publish",
                                // The key is issued moments after creation, so this one is worth
                                // retrying — unlike an ended stream.
                                isTerminal = false,
                            ),
                        )

                    // An empty key marks a stream auto-created by publishing with the library's
                    // stream key. It has no key of its own, so retrying can never help.
                    streamKey.isBlank() ->
                        BunnyResult.Err(
                            BunnyError.InvalidState(
                                "Live stream $streamId was created by publishing with the library's " +
                                    "stream key and has no key of its own: publish with the library's key.",
                            ),
                        )

                    protocol == LiveIngestProtocol.SRT -> stream.srtIngest(ingestEndpoint)

                    else -> {
                        // Publish to the real primary ingest host from the API (overridable via
                        // [ingestEndpoint]); keep the backup host for failover. Fall back to the SDK
                        // default host only when the API omits the primary.
                        val hosts = stream.rtmpIngestHosts(protocol)
                        if (ingestEndpoint != null && !ingestEndpoint.startsWith(protocol.scheme, ignoreCase = true)) {
                            Log.w(TAG, "the ingest override is not $protocol; publishing to it as given")
                        }
                        val primaryHost = (ingestEndpoint ?: hosts.primary).trimEnd('/')
                        val primaryUrl = "$primaryHost/$streamKey"
                        val backupUrl = hosts.backup
                            ?.takeIf { it.isNotBlank() }
                            ?.let { "${it.trimEnd('/')}/$streamKey" }
                        // Log hosts only — the stream key is a secret and must not leak to logcat.
                        Log.d(TAG, "live ingest $protocol primaryHost=$primaryHost hasBackup=${backupUrl != null}")
                        BunnyResult.Ok(ResolvedIngest(primaryUrl, backupUrl))
                    }
                }
            }
        }
    }

    /** A primary and an optional backup ingest host, without the stream key. */
    private data class IngestHosts(val primary: String, val backup: String?)

    /**
     * The stream's own RTMP or RTMPS ingest hosts, falling back to the SDK default primary when
     * the API leaves it out. Never falls back to the other protocol: a broadcast asked to be
     * encrypted is not sent in the clear.
     */
    private fun LiveStream.rtmpIngestHosts(protocol: LiveIngestProtocol): IngestHosts =
        if (protocol == LiveIngestProtocol.RTMPS) {
            IngestHosts(
                primary = ingestEndpoints?.rtmps?.primary?.takeIf { it.isNotBlank() }
                    ?: BuildConfig.LIVE_RTMPS_ENDPOINT,
                backup = ingestEndpoints?.rtmps?.backup,
            )
        } else {
            IngestHosts(
                primary = primaryIngestUrl?.takeIf { it.isNotBlank() } ?: BuildConfig.LIVE_RTMP_ENDPOINT,
                backup = backupIngestUrl,
            )
        }

    /**
     * The stream's SRT URLs, used as they are: they already carry the stream key and Bunny's
     * connection parameters, so there is no default to fall back to and no host to override.
     */
    private fun LiveStream.srtIngest(override: String?): BunnyResult<ResolvedIngest> {
        if (override != null) {
            Log.w(TAG, "the ingest override does not apply to SRT; publishing to the stream's SRT URL")
        }
        val srt = ingestEndpoints?.srt
        val primary = srt?.primary?.takeIf { it.isNotBlank() }
            ?: return BunnyResult.Err(
                BunnyError.InvalidState(
                    "Live stream $id has no SRT ingest URL: publish over RTMP or RTMPS instead.",
                ),
            )
        val backup = srt.backup?.takeIf { it.isNotBlank() }
        // Host and port only: the rest of the URL carries the stream key.
        Log.d(TAG, "live ingest SRT primaryHost=${primary.substringBefore('?')} hasBackup=${backup != null}")
        return BunnyResult.Ok(ResolvedIngest(primary, backup))
    }

    /** The URL scheme of this protocol, with its separator. */
    private val LiveIngestProtocol.scheme: String
        get() = when (this) {
            LiveIngestProtocol.RTMP -> "rtmp://"
            LiveIngestProtocol.RTMPS -> "rtmps://"
            LiveIngestProtocol.SRT -> "srt://"
        }
}
