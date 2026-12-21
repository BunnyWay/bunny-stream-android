package net.bunny.api.livestream.data

import android.graphics.Color
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import net.bunny.api.api.ManageLiveStreamsApi
import net.bunny.api.error.BunnyError
import net.bunny.api.error.BunnyResult
import net.bunny.api.error.bunnyCatching
import net.bunny.api.error.map
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonPrimitive
import net.bunny.api.http.patchJson
import net.bunny.api.http.postExpectingSuccess
import net.bunny.api.livestream.domain.LiveStreamRepository
import net.bunny.api.livestream.domain.model.IngestUrls
import net.bunny.api.livestream.domain.model.LiveIngestEndpoints
import net.bunny.api.livestream.domain.model.LiveStream
import net.bunny.api.livestream.domain.model.LiveStreamCreateRequest
import net.bunny.api.livestream.domain.model.LiveStreamIngestStatus
import net.bunny.api.livestream.domain.model.LiveStreamList
import net.bunny.api.livestream.domain.model.LiveStreamPatch
import net.bunny.api.livestream.domain.model.LiveStreamPlayData
import net.bunny.api.livestream.domain.model.LiveStreamThumbnail
import net.bunny.api.livestream.domain.model.LiveStreamType
import net.bunny.api.livestream.domain.model.RtmpOutput
import net.bunny.api.livestream.domain.model.SrtIngestUrls
import net.bunny.api.model.LiveStreamStatus
import net.bunny.api.settings.PlaybackSpeedManager
import net.bunny.api.settings.toColorOrDefault
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.openapitools.client.infrastructure.ClientError
import org.openapitools.client.infrastructure.ClientException
import org.openapitools.client.infrastructure.ResponseType
import org.openapitools.client.infrastructure.Serializer
import org.openapitools.client.infrastructure.ServerError
import org.openapitools.client.infrastructure.ServerException
import org.openapitools.client.models.IngestEndpoints
import org.openapitools.client.models.LiveStreamModel
import org.openapitools.client.models.LiveStreamPlayDataModel
import org.openapitools.client.models.PaginationListOfLiveStreamModel
import org.openapitools.client.models.ThumbnailListResponseModel
import org.openapitools.client.models.RtmpOutput as GeneratedRtmpOutput
// Generated request wrappers — aliased to avoid clashing with the domain
// [LiveStreamCreateRequest] above.
import org.openapitools.client.models.CreateLiveStreamModel as GeneratedLiveStreamCreateRequest

/**
 * Default [LiveStreamRepository] backed by the generated [ManageLiveStreamsApi].
 *
 * Every call runs through [bunnyCatching], so anything the stack throws — generated
 * client exceptions, transport failures, malformed bodies — comes back as a typed
 * [net.bunny.api.error.BunnyError] inside the [BunnyResult] envelope.
 */
internal class DefaultLiveStreamRepository(
    private val liveStreamsApi: ManageLiveStreamsApi,
    private val coroutineDispatcher: CoroutineDispatcher,
) : LiveStreamRepository {

    /**
     * CDN base (`scheme://host`) learned best-effort from a stream's `playbackUrlHls` in the DTO
     * mappers. Used to turn the Get-Thumbnails endpoint's *relative* paths into absolute, loadable
     * URLs; falls back to the relative path when still unknown.
     */
    @Volatile
    private var cdnBaseUrl: String? = null

    override suspend fun listLiveStreams(
        libraryId: Long,
        page: Int?,
        itemsPerPage: Int?,
        search: String?,
        orderBy: String?,
        collectionId: String?,
    ): BunnyResult<LiveStreamList> = withContext(coroutineDispatcher) {
        bunnyCatching {
            try {
                liveStreamsApi.liveStreamList(
                    libraryId = libraryId,
                    page = page,
                    itemsPerPage = itemsPerPage,
                    search = search,
                    orderBy = orderBy,
                    collectionId = collectionId,
                ).toDomain()
            } catch (e: ClientException) {
                // Bunny returns 404 for a library that has no live streams yet. That's an empty
                // list, not an error — surfacing it as "Not Found" made apps show an error state
                // on a fresh library (the iOS demo maps this the same way).
                if (e.statusCode == HTTP_NOT_FOUND) {
                    LiveStreamList(
                        totalItems = 0L,
                        currentPage = page?.toLong() ?: 1L,
                        itemsPerPage = itemsPerPage ?: 0,
                        items = emptyList(),
                    )
                } else {
                    throw e
                }
            }
        }
    }

    override suspend fun getLiveStream(
        libraryId: Long,
        streamId: String,
    ): BunnyResult<LiveStream> = withContext(coroutineDispatcher) {
        bunnyCatching {
            liveStreamsApi.liveStreamGetByStreamId(libraryId, streamId).toDomain()
        }
    }

    override suspend fun pollLiveStream(
        libraryId: Long,
        streamId: String,
        token: String?,
        expires: Long?,
    ): BunnyResult<LiveStream> = withContext(coroutineDispatcher) {
        // The public /play endpoint, not GET /live/{id}: that one is the management API and needs
        // the access key, which a viewer-facing app must not ship. /play carries the same stream
        // object minus the publisher's secrets (stream key, ingest endpoints, outputs), and it is
        // what Bunny asks every playback path to use.
        val playData = when (
            val result = bunnyCatching {
                liveStreamsApi.liveStreamGetStreamPlayData(
                    libraryId = libraryId,
                    streamId = streamId,
                    token = token,
                    expires = expires,
                )
            }
        ) {
            is BunnyResult.Err -> return@withContext result
            is BunnyResult.Ok -> result.value
        }
        val stream = playData.liveStream
            // A 200 without the stream object is a malformed answer, not a missing stream (that
            // is a 404). Transient, like any undecodable body: the next poll may be whole again.
            ?: return@withContext BunnyResult.Err(
                BunnyError.Decode("Live play data for stream $streamId carried no stream object"),
            )
        bunnyCatching { stream.toDomain() }
    }

    override suspend fun fetchLiveStreamPlayData(
        libraryId: Long,
        streamId: String,
        token: String?,
        expires: Long?,
    ): BunnyResult<LiveStreamPlayData> = withContext(coroutineDispatcher) {
        bunnyCatching {
            liveStreamsApi.liveStreamGetStreamPlayData(
                libraryId = libraryId,
                streamId = streamId,
                token = token,
                expires = expires,
            ).toDomain()
        }
    }

    override suspend fun createLiveStream(
        libraryId: Long,
        request: LiveStreamCreateRequest,
    ): BunnyResult<LiveStream> = withContext(coroutineDispatcher) {
        bunnyCatching {
            liveStreamsApi.liveStreamCreate(
                libraryId = libraryId,
                createLiveStreamModel = request.toCreateDto(),
            ).toDomain()
        }
    }

    override suspend fun updateLiveStream(
        libraryId: Long,
        streamId: String,
        patch: LiveStreamPatch,
    ): BunnyResult<LiveStream> = withContext(coroutineDispatcher) {
        bunnyCatching {
            // A direct call, not the generated client: its Gson drops nulls, so it cannot send
            // the null that removes a field, and it has no PATCH operation for live streams.
            val body = liveStreamsApi.patchJson(
                url = "${liveStreamsApi.baseUrl}/library/$libraryId/live/$streamId",
                json = patch.toJson(),
                failureMessage = "Failed to update live stream",
            )
            Serializer.gson.fromJson(body, LiveStreamModel::class.java)?.toDomain()
                ?: throw JsonParseException("Empty live stream update response")
        }
    }

    @Deprecated(
        "Use updateLiveStream(libraryId, streamId, LiveStreamPatch), which can also remove values " +
            "and returns the updated stream.",
    )
    override suspend fun updateLiveStream(
        libraryId: Long,
        streamId: String,
        request: LiveStreamCreateRequest,
    ): BunnyResult<Unit> =
        // PUT is deprecated in the Stream API. The same non-null fields sent as a merge patch
        // change exactly what the PUT did.
        updateLiveStream(libraryId, streamId, LiveStreamPatch.from(request)).map { }

    override suspend fun startLiveStream(
        libraryId: Long,
        streamId: String,
    ): BunnyResult<LiveStream> = withContext(coroutineDispatcher) {
        bunnyCatching {
            liveStreamsApi.liveStreamStartStream(libraryId, streamId).toDomain()
        }
    }

    override suspend fun stopLiveStream(
        libraryId: Long,
        streamId: String,
    ): BunnyResult<LiveStream> = withContext(coroutineDispatcher) {
        bunnyCatching {
            liveStreamsApi.liveStreamStopStream(libraryId, streamId).toDomain()
        }
    }

    override suspend fun regenerateStreamKey(
        libraryId: Long,
        streamId: String,
    ): BunnyResult<LiveStream> = withContext(coroutineDispatcher) {
        bunnyCatching {
            liveStreamsApi.liveStreamRegenerateStreamKey(libraryId, streamId).toDomain()
        }
    }

    override suspend fun getLiveIngestEndpoints(
        libraryId: Long,
        liveStreamId: String?,
    ): BunnyResult<LiveIngestEndpoints> = withContext(coroutineDispatcher) {
        bunnyCatching {
            liveStreamsApi.liveStreamGetIngestEndpoints(libraryId, liveStreamId).toDomain()
        }
    }

    override suspend fun setLiveStreamThumbnail(
        libraryId: Long,
        streamId: String,
        thumbnailUrl: String,
    ): BunnyResult<Unit> = withContext(coroutineDispatcher) {
        bunnyCatching {
            // The generated liveStreamSetThumbnail models the endpoint's optional octet-stream body
            // and throws ("requestBody currently only supports JSON body, byte body and File body")
            // when called with just the thumbnailUrl query and no body — see
            // [net.bunny.api.http.postExpectingSuccess], which the video layer needs for the same
            // reason.
            liveStreamsApi.postExpectingSuccess(
                url = setThumbnailRequestUrl(
                    liveStreamsApi.baseUrl,
                    libraryId,
                    streamId,
                    thumbnailUrl,
                ),
                failureMessage = "Failed to set thumbnail",
            )
        }
    }

    override suspend fun uploadLiveStreamThumbnail(
        libraryId: Long,
        streamId: String,
        imageBytes: ByteArray,
        contentType: String,
    ): BunnyResult<Unit> = withContext(coroutineDispatcher) {
        bunnyCatching {
            // The generated client only models the `thumbnailUrl` query variant, so issue the
            // binary upload directly — reusing the same OkHttp client, base URL and AccessKey the
            // generated [ManageLiveStreamsApi] is configured with.
            liveStreamsApi.postExpectingSuccess(
                url = "${liveStreamsApi.baseUrl}/library/$libraryId/live/$streamId/thumbnail",
                body = imageBytes.toRequestBody(contentType.toMediaTypeOrNull()),
                failureMessage = "Failed to upload thumbnail",
            )
        }
    }

    override suspend fun listLiveStreamThumbnails(
        libraryId: Long,
        streamId: String,
        limit: Int?,
        from: String?,
        to: String?,
    ): BunnyResult<List<LiveStreamThumbnail>> = withContext(coroutineDispatcher) {
        bunnyCatching {
            liveStreamsApi.liveStreamGetThumbnails(
                libraryId = libraryId,
                streamId = streamId,
                limit = limit,
                from = from,
                to = to,
            ).map { it.toDomain() }
        }
    }

    override suspend fun deleteLiveStreamThumbnail(
        libraryId: Long,
        streamId: String,
        restoreLibraryDefault: Boolean,
    ): BunnyResult<Unit> = withContext(coroutineDispatcher) {
        bunnyCatching {
            // The generated liveStreamDeleteThumbnail returns Unit on 2xx (no body cast), so unlike
            // liveStreamDelete it's safe to call directly.
            liveStreamsApi.liveStreamDeleteThumbnail(
                libraryId = libraryId,
                streamId = streamId,
                restoreLibraryDefault = restoreLibraryDefault,
            )
            Unit
        }
    }

    override suspend fun deleteLiveStream(
        libraryId: Long,
        streamId: String,
    ): BunnyResult<Unit> = withContext(coroutineDispatcher) {
        bunnyCatching {
            // The delete endpoint returns 2xx with an empty body, but the generated
            // liveStreamDelete() blindly casts that null body to a non-null LiveStreamModel and
            // throws NPE. Use the *WithHttpInfo variant and treat any 2xx as success without
            // touching the (absent) body.
            val response = liveStreamsApi.liveStreamDeleteWithHttpInfo(
                libraryId = libraryId,
                streamId = streamId,
            )
            when (response.responseType) {
                ResponseType.Success -> Unit
                ResponseType.ClientError -> {
                    val err = response as ClientError<*>
                    throw ClientException(
                        "Client error : ${err.statusCode} ${err.message.orEmpty()}",
                        err.statusCode,
                        response,
                    )
                }

                ResponseType.ServerError -> {
                    val err = response as ServerError<*>
                    throw ServerException(
                        "Server error : ${err.statusCode} ${err.message.orEmpty()}",
                        err.statusCode,
                        response,
                    )
                }

                else -> throw ClientException(
                    "Unexpected response deleting live stream: ${response.responseType}",
                    statusCode = 0,
                )
            }
        }
    }

    private fun LiveStreamCreateRequest.toCreateDto(): GeneratedLiveStreamCreateRequest =
        GeneratedLiveStreamCreateRequest(
            title = title,
            description = description,
            collectionId = collectionId,
            `public` = isPublic,
            scheduledStartTime = scheduledStartTime,
            scheduledEndTime = scheduledEndTime,
            dvrEnabled = dvrEnabled,
            dvrWindowSeconds = dvrWindowSeconds,
            recordVod = recordVod,
            enableCountdown = enableCountdown,
            preStreamTrailerVideoId = preStreamTrailerVideoId,
            // `outputs` replaced the deprecated `rtmpOutputs` on create.
            outputs = rtmpOutputs?.map { it.toGeneratedDto() },
            streamType = streamType?.value,
            autoStartOnIngestDetected = autoStartOnIngestDetected,
        )

    /**
     * The merge-patch body: every set field, with `null` written out so the server removes it.
     * Nulls inside an output are left out, as the generated client does for the create call.
     */
    private fun LiveStreamPatch.toJson(): String {
        val json = JsonObject()
        fields.forEach { (name, value) -> json.add(name, value.toJsonElement()) }
        return patchGson.toJson(json)
    }

    private fun Any?.toJsonElement(): JsonElement = when (this) {
        null -> JsonNull.INSTANCE
        is String -> JsonPrimitive(this)
        is Boolean -> JsonPrimitive(this)
        is Number -> JsonPrimitive(this)
        is LiveStreamType -> JsonPrimitive(value)
        is RtmpOutput -> JsonObject().apply {
            endpoint?.let { addProperty("endpoint", it) }
            streamKey?.let { addProperty("streamKey", it) }
        }
        is List<*> -> JsonArray().apply { this@toJsonElement.forEach { add(it.toJsonElement()) } }
        else -> error("Unsupported live stream patch value: ${this::class.simpleName}")
    }

    /**
     * Domain [RtmpOutput] -> generated DTO. The generated `endpoint` is a [java.net.URI]
     * (`format: uri`); a blank or malformed endpoint is sent as null rather than crashing.
     */
    private fun RtmpOutput.toGeneratedDto(): GeneratedRtmpOutput = GeneratedRtmpOutput(
        endpoint = endpoint?.takeIf { it.isNotBlank() }
            ?.let { runCatching { java.net.URI(it) }.getOrNull() },
        streamKey = streamKey?.takeIf { it.isNotBlank() },
    )

    override suspend fun getLiveStreamStatus(
        libraryId: Long,
        streamId: String,
    ): BunnyResult<LiveStreamIngestStatus> = withContext(coroutineDispatcher) {
        bunnyCatching {
            val model = liveStreamsApi.liveStreamGetStreamStatus(libraryId, streamId)
            LiveStreamIngestStatus(
                readyToStart = model.readyToStart ?: false,
                primaryLive = model.primaryLive ?: false,
                backupLive = model.backupLive ?: false,
                lastPingAgoMs = model.lastPingAgo,
                durationSeconds = model.duration,
            )
        }
    }

    // region — DTO -> domain mapping

    private fun PaginationListOfLiveStreamModel.toDomain(): LiveStreamList = LiveStreamList(
        totalItems = totalItems ?: 0L,
        currentPage = currentPage ?: 0L,
        itemsPerPage = itemsPerPage ?: 0,
        items = items.orEmpty().map { it.toDomain() },
    )

    /** Best-effort capture of the CDN base from a stream's playback URL (see [cdnBaseUrl]). */
    private fun captureCdnBase(playbackUrlHls: String?) {
        cdnBaseFromPlaybackUrl(playbackUrlHls)?.let { cdnBaseUrl = it }
    }

    private fun LiveStreamModel.toDomain(): LiveStream = LiveStream(
        id = guid.orEmpty(),
        videoLibraryId = videoLibraryId ?: 0L,
        title = title.orEmpty(),
        description = description,
        category = category,
        collectionId = collectionId,
        isPublic = `public` ?: false,
        status = status ?: LiveStreamStatus.UNKNOWN,
        dateCreated = dateCreated.orEmpty(),
        scheduledStartTime = scheduledStartTime,
        scheduledEndTime = scheduledEndTime,
        startedAt = startedAt,
        endedAt = endedAt,
        durationSeconds = durationSeconds,
        streamKey = streamKey,
        playbackUrlHls = playbackUrlHls,
        dvrEnabled = dvrEnabled ?: false,
        dvrWindowSeconds = dvrWindowSeconds,
        recordVod = recordVod ?: false,
        availableResolutions = availableResolutions,
        width = width,
        height = height,
        framerate = framerate,
        ingestRegion = ingestRegion,
        peakConcurrentViewers = peakConcurrentViewers,
        totalViewerSeconds = totalViewerSeconds,
        thumbnailFileName = thumbnailFileName,
        thumbnailUpdatedAt = thumbnailUpdatedAt,
        enableCountdown = enableCountdown,
        // `outputs` replaced `rtmpOutputs`; older responses only carry the latter.
        rtmpOutputs = (outputs ?: rtmpOutputs).orEmpty().map { it.toDomain() },
        preStreamTrailerVideoId = preStreamTrailerVideoId,
        primaryIngestUrl = ingestEndpoints?.rtmp?.primaryIngestUrl,
        backupIngestUrl = ingestEndpoints?.rtmp?.backupIngestUrl,
        streamType = LiveStreamType.fromValue(streamType),
        autoStartOnIngestDetected = autoStartOnIngestDetected,
        ingestEndpoints = ingestEndpoints?.toDomain(),
    ).also { captureCdnBase(it.playbackUrlHls) }

    private fun IngestEndpoints.toDomain(): LiveIngestEndpoints = LiveIngestEndpoints(
        rtmp = rtmp?.let { IngestUrls(it.primaryIngestUrl, it.backupIngestUrl) },
        rtmps = rtmps?.let { IngestUrls(it.primaryIngestUrl, it.backupIngestUrl) },
        srt = srt?.let { SrtIngestUrls(it.primaryIngestUrl, it.backupIngestUrl) },
    )


    private fun ThumbnailListResponseModel.toDomain(): LiveStreamThumbnail = LiveStreamThumbnail(
        // The endpoint returns paths relative to the library CDN host; make them absolute so they're
        // directly loadable (see [cdnBaseUrl]). Falls back to the raw path when the base is unknown.
        url = resolveThumbnailUrl(cdnBaseUrl, url),
        timestamp = timestamp,
    )

    private fun GeneratedRtmpOutput.toDomain(): RtmpOutput = RtmpOutput(
        // The OpenAPI generator emits `java.net.URI` for `format: uri` — flatten back to String
        // so the domain model stays Android-friendly and Java-net-agnostic.
        endpoint = endpoint?.toString(),
        streamKey = streamKey,
    )

    private fun LiveStreamPlayDataModel.toDomain(): LiveStreamPlayData = LiveStreamPlayData(
        liveStream = liveStream?.toDomain(),
        libraryName = libraryName,
        captionsPath = captionsPath,
        seekPath = seekPath,
        thumbnailUrl = thumbnailUrl,
        fallbackUrl = fallbackUrl,
        videoPlaylistUrl = videoPlaylistUrl,
        originalUrl = originalUrl,
        previewUrl = previewUrl,
        controls = controls.orEmpty(),
        enableDRM = enableDRM ?: false,
        drmVersion = drmVersion ?: 0,
        keyColor = playerKeyColor?.toColorOrDefault(Color.WHITE) ?: Color.WHITE,
        vastTagUrl = vastTagUrl,
        captionsFontSize = captionsFontSize ?: 0,
        captionsFontColor = captionsFontColor?.toColorOrDefault(null),
        captionsBackgroundColor = captionsBackground?.toColorOrDefault(null),
        uiLanguage = uiLanguage,
        allowEarlyPlay = allowEarlyPlay ?: false,
        tokenAuthEnabled = tokenAuthEnabled ?: false,
        enableMP4Fallback = enableMP4Fallback ?: false,
        showHeatmap = showHeatmap ?: false,
        fontFamily = fontFamily,
        playbackSpeeds = PlaybackSpeedManager().parsePlaybackSpeeds(playbackSpeeds),
        widevineMinClientSecurityLevel = widevineMinClientSecurityLevel,
        zoneTier = zoneTier,
        rememberPlayerPosition = rememberPlayerPosition ?: false,
        enableCompactControls = enableCompactControls ?: false,
        pullZoneId = pullZoneId,
    )

    // endregion

    companion object {
        private const val HTTP_NOT_FOUND = 404

        /** Writes the nulls of a patch; the generated client's Gson drops them. */
        private val patchGson = GsonBuilder().serializeNulls().create()
    }
}
