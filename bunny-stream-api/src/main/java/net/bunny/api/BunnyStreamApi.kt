package net.bunny.api

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import net.bunny.api.api.ManageCollectionsApi
import net.bunny.api.api.ManageLiveStreamsApi
import net.bunny.api.api.ManageVideosApi
import net.bunny.api.collection.data.DefaultCollectionRepository
import net.bunny.api.collection.domain.CollectionRepository
import net.bunny.api.error.BunnyResult
import net.bunny.api.http.MissingAccessKeyException
import net.bunny.api.http.isPublicPlaybackPath
import net.bunny.api.ktor.initHttpClient
import net.bunny.api.livestream.data.DefaultLiveStreamRepository
import net.bunny.api.settings.data.DefaultSettingsRepository
import net.bunny.api.livestream.domain.LiveStreamRepository
import net.bunny.api.settings.domain.SettingsRepository
import net.bunny.api.settings.domain.model.PlayerSettings
import net.bunny.api.upload.DefaultVideoUploader
import net.bunny.api.upload.VideoUploader
import net.bunny.api.video.data.DefaultVideoRepository
import net.bunny.api.video.domain.VideoRepository
import net.bunny.api.upload.service.basic.BasicUploaderService
import net.bunny.api.upload.service.tus.TusUploaderService
import org.openapitools.client.infrastructure.ApiClient
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.Response
import okio.Buffer

class BunnyStreamApi private constructor(
    context: Context,
    override val config: BunnyStreamConfig,
) : StreamApi {

    companion object {
        private const val TUS_PREFS_PREFIX = "tusPrefs"
        private const val HTTP_LOG_TAG = "BunnyLive/HTTP"

        @Volatile
        private var defaultInstance: BunnyStreamApi? = null

        /**
         * Creates an SDK instance for one library and hands it back to you.
         *
         * The instance owns its own credentials, uploads and HTTP client, so several can be live
         * at once — one per library. Nothing is registered globally: keep the returned handle for
         * as long as you need it and call [StreamApi.release] when you are done.
         *
         * Use [initialize] instead if your app talks to a single library and you would rather the
         * SDK hold the instance for you.
         */
        fun create(context: Context, config: BunnyStreamConfig): StreamApi =
            BunnyStreamApi(context.applicationContext, config)

        /**
         * Creates an instance from the two values most callers configure. A `null` [accessKey]
         * makes a playback-only instance. @see create
         */
        fun create(context: Context, accessKey: String?, libraryId: Long): StreamApi =
            create(context, BunnyStreamConfig(accessKey, libraryId))

        /**
         * Creates a playback-only instance: no access key, so it plays the library's videos and
         * live streams through the public `/play` endpoints and refuses every management call.
         * @see create
         */
        fun create(context: Context, libraryId: Long): StreamApi =
            create(context, BunnyStreamConfig(libraryId = libraryId))

        /**
         * Creates an instance and keeps it as the default one, reachable from [getInstance].
         *
         * The SDK's own views ([net.bunny.api.StreamApi] consumers in `:player` and `:recording`)
         * fall back to this instance when they are not given one, so a single-library app can call
         * this once and never pass a handle around.
         *
         * Calling it again replaces the default instance and releases the previous one, which
         * stops its in-flight uploads. Instances made with [create] are untouched.
         */
        @Synchronized
        fun initialize(context: Context, config: BunnyStreamConfig) {
            // Synchronized with [release] so two concurrent calls cannot interleave — unsynchronized,
            // both could tear down the same previous instance and one registration would lose,
            // leaving a live instance (HTTP engine, upload scopes) with no handle pointing at it.
            // Reads stay lock-free: [getInstance] is a volatile read.
            val replaced = defaultInstance

            // Register first, release after: a concurrent reader gets the old instance or the new
            // one, never one that is still registered but already torn down.
            defaultInstance = BunnyStreamApi(context.applicationContext, config)

            // Uploads run on a scope owned by the instance. Replacing the instance without
            // stopping them would leave transfers running against the previous library and key,
            // with no handle left to reach them.
            replaced?.release()
        }

        /**
         * Initialises the default instance.
         *
         * [accessKey] is the library API key. The management calls (listing, creating, editing,
         * uploading, broadcasting) authenticate with it. Pass `null` for an app that only plays:
         * playback goes through Bunny's public `/play` endpoints, which need the library id and
         * the video or stream id, never the key. See [initialize] with a library id only.
         */
        fun initialize(context: Context, accessKey: String?, libraryId: Long) {
            initialize(context, BunnyStreamConfig(accessKey, libraryId))
        }

        /**
         * Initialises a playback-only default instance: no access key.
         *
         * Everything a player needs works: VOD and live playback with their player settings, the
         * live status poll, the heatmap, DRM, the pre-stream trailer and the ended stream's
         * recording. On a library with token authentication, pass the signed token to the player
         * as before. Every management call fails with a terminal [net.bunny.api.error.BunnyError.InvalidState]
         * before reaching the network. This is the setup for apps that ship to viewers, which
         * should not carry the library's key at all.
         */
        fun initialize(context: Context, libraryId: Long) {
            initialize(context, BunnyStreamConfig(libraryId = libraryId))
        }

        /**
         * The default instance.
         *
         * @throws IllegalStateException when [initialize] has not been called. Guard with
         *   [isInitialized] if you cannot be sure, or hold an instance from [create] instead.
         */
        fun getInstance(): StreamApi = defaultInstance ?: error(
            "BunnyStreamApi has no default instance. Call BunnyStreamApi.initialize(context, " +
                "libraryId) for playback, or BunnyStreamApi.initialize(context, accessKey, " +
                "libraryId) to manage the library, before using the SDK, or create an instance " +
                "with BunnyStreamApi.create(...) and pass it in.",
        )

        /** Returns the default instance if one exists, or `null` without throwing. */
        fun getInstanceOrNull(): StreamApi? = defaultInstance

        /**
         * True while a default instance is registered: from [initialize] until
         * [BunnyStreamApi.release] drops it or another [initialize] replaces it.
         *
         * It reports registration, not health — releasing the default instance through its own
         * [StreamApi.release] leaves it registered, so this stays true while every call on it
         * fails. Drop the default with [BunnyStreamApi.release] instead.
         */
        fun isInitialized(): Boolean = defaultInstance != null

        /** Releases the default instance, stopping its in-flight uploads. */
        @Synchronized
        fun release() {
            // Unregister first for the same reason [initialize] registers first: no reader may be
            // handed an instance that is registered but already torn down.
            val dropped = defaultInstance
            defaultInstance = null
            dropped?.release()
        }
    }

    // OkHttp client that authenticates this instance and injects Referer for the /play endpoint
    private val okHttpClientWithReferer: OkHttpClient = ApiClient.defaultClient
        .newBuilder()
        // Authenticates every call this instance makes.
        //
        // The generated client keeps its key in a static map shared by every ApiClient in the
        // process, so filling it in would mean the most recently created instance authenticating
        // for all of them. We leave that map empty: the generated `updateAuthParams` only sets the
        // header when it isn't already there, so setting it here wins and each instance carries
        // its own key.
        //
        // A playback-only instance has no key to send. The public /play endpoints go out as they
        // are; anything else is the management API, which would only answer 401, so it is refused
        // here before it reaches the network and surfaces as a terminal InvalidState.
        .addInterceptor(Interceptor { chain ->
            val request = chain.request()
            val accessKey = config.accessKey
            when {
                accessKey != null -> chain.proceed(
                    request.newBuilder().header("AccessKey", accessKey).build(),
                )
                isPublicPlaybackPath(request.url.encodedPath) -> chain.proceed(request)
                else -> {
                    // This runs before the logging interceptor, so say it here: a refused call
                    // would otherwise leave no line in logcat at all.
                    Log.w(
                        HTTP_LOG_TAG,
                        "refused ${request.method} ${request.url.encodedPath}: " +
                            "no access key (playback-only instance)",
                    )
                    throw MissingAccessKeyException("${request.method} ${request.url.encodedPath}")
                }
            }
        })
        // Identifies the device and the SDK on every request, e.g. "Dalvik/2.1.0 (Linux; U;
        // Android 15; Pixel 8 Build/AP4A.250105.002) bunny-stream-android/4.2.1 (mobile)".
        // Includes the optional wrapper/integrator suffix configured on this instance.
        .addInterceptor(Interceptor { chain ->
            chain.proceed(
                chain.request().newBuilder()
                    .header("User-Agent", config.userAgent)
                    .build(),
            )
        })
        .addInterceptor(Interceptor { chain ->
            val originalRequest = chain.request()
            val path = originalRequest.url.encodedPath

            val isPlayEndpoint = isPublicPlaybackPath(path)
            val requestBuilder = originalRequest.newBuilder()

            if (isPlayEndpoint) {
                requestBuilder.header("Referer", BunnyCdn.REFERER)
            }

            chain.proceed(requestBuilder.build())
        })
        // Logs full request/response headers and bodies for every API call so behavior is
        // inspectable from logcat (tag: BunnyLive/HTTP). Bodies are logged only when they're small
        // and textual (JSON/text/form/xml); large or binary payloads — image/video uploads — are
        // summarized as "<N bytes type>" instead of being buffered into a String, which would OOM
        // the app. Secret header values (AccessKey, AuthorizationSignature) are redacted, and so are
        // stream keys inside bodies (see [redactBodySecrets]).
        .addInterceptor(Interceptor { chain ->
            val request = chain.request()

            Log.d(
                HTTP_LOG_TAG,
                "--> ${request.method} ${request.url}" +
                    formatHeaders(request.headers) +
                    describeRequestBody(request.body)?.let { "\nbody: $it" }.orEmpty()
            )

            val response = chain.proceed(request)

            val responseBody = if (response.isTextBody() &&
                (response.body?.contentLength() ?: 0L) <= HTTP_LOG_MAX_BODY_BYTES
            ) {
                redactBodySecrets(response.peekBody(HTTP_LOG_MAX_BODY_BYTES).string())
            } else {
                response.body?.let { "<${it.contentLength()} bytes ${it.contentType() ?: "binary"}>" }
                    .orEmpty()
            }
            Log.d(
                HTTP_LOG_TAG,
                "<-- ${response.code} ${request.method} ${request.url}" +
                    formatHeaders(response.headers) +
                    if (responseBody.isNotEmpty()) "\nbody: $responseBody" else ""
            )

            response
        })
        .build()

    // The generated clients are implementation detail now — repositories below are the public
    // surface. They share the User-Agent-carrying OkHttp client so every call is identified.
    private val collectionsApi = ManageCollectionsApi(config.baseApi, okHttpClientWithReferer)

    private val videosApi = ManageVideosApi(config.baseApi, okHttpClientWithReferer)

    private val liveStreamsApi = ManageLiveStreamsApi(config.baseApi, okHttpClientWithReferer)

    // One resume store per library. TUS keys its store by a fingerprint of the file being
    // uploaded, so a single shared store would hand instance B the upload URL that instance A
    // created — resuming a transfer into the wrong library.
    private val prefs = context.getSharedPreferences(
        "$TUS_PREFS_PREFIX-${config.libraryId}",
        Context.MODE_PRIVATE,
    )

    private val ktorClient = initHttpClient(
        accessKey = config.accessKey,
        userAgent = config.userAgent,
    )

    private val basicUploaderService = BasicUploaderService(
        ktorClient,
        Dispatchers.IO,
    )
    private val tusVideoUploaderService = TusUploaderService(
        preferences = prefs,
        chunkSize = 1024,
        userAgent = config.userAgent,
        accessKey = config.accessKey,
        dispatcher = Dispatchers.IO
    )

    @Volatile
    private var released = false

    /**
     * Stops every in-flight upload and frees what this instance holds: the uploader scopes and the
     * HTTP client behind player settings and plain uploads, which owns a thread pool and a
     * connection pool of its own.
     *
     * **Do not use the instance afterwards.** Calls made through a released instance fail; hold a
     * new one from [create] instead. Calling this twice is harmless.
     *
     * Releasing one instance leaves every other one running. The default instance is released for
     * you when [initialize] replaces it or [BunnyStreamApi.release] drops it.
     */
    override fun release() {
        if (released) return
        released = true
        // The private fields, not the guarded accessors — those refuse once `released` is set.
        videoUploaderImpl.shutdown()
        tusVideoUploaderImpl.shutdown()
        // The OkHttp client is a view onto the shared default one and has nothing of its own to
        // free, but Ktor built its own engine — leaving it open leaks a thread pool per instance.
        ktorClient.close()
    }

    private val videoRepositoryImpl = DefaultVideoRepository(
        videosApi = videosApi,
        coroutineDispatcher = Dispatchers.IO,
    )

    private val videoUploaderImpl = DefaultVideoUploader(
        context = context,
        videoUploadService = basicUploaderService,
        ioDispatcher = Dispatchers.IO,
        videoRepository = videoRepositoryImpl,
    )

    private val tusVideoUploaderImpl = DefaultVideoUploader(
        context = context,
        videoUploadService = tusVideoUploaderService,
        ioDispatcher = Dispatchers.IO,
        videoRepository = videoRepositoryImpl,
    )

    private val collectionRepositoryImpl = DefaultCollectionRepository(
        collectionsApi = collectionsApi,
        coroutineDispatcher = Dispatchers.IO
    )

    private val settingsRepositoryImpl = DefaultSettingsRepository(
        httpClient = ktorClient,
        baseApi = config.baseApi,
        coroutineDispatcher = Dispatchers.IO
    )

    private val liveStreamRepositoryImpl = DefaultLiveStreamRepository(
        liveStreamsApi = liveStreamsApi,
        coroutineDispatcher = Dispatchers.IO
    )

    override val videoRepository: VideoRepository get() = usable(videoRepositoryImpl)

    override val videoUploader: VideoUploader get() = usable(videoUploaderImpl)

    override val tusVideoUploader: VideoUploader get() = usable(tusVideoUploaderImpl)

    override val collectionRepository: CollectionRepository get() = usable(collectionRepositoryImpl)

    override val settingsRepository: SettingsRepository get() = usable(settingsRepositoryImpl)

    override val liveStreamRepository: LiveStreamRepository get() = usable(liveStreamRepositoryImpl)

    /**
     * Guards every way into this instance against use after [release].
     *
     * Releasing closes the HTTP client, and a request issued through a closed one fails with a
     * cancellation that propagates into the *caller's* coroutine scope — cancelling work that has
     * nothing to do with the SDK. Saying so plainly is better than that.
     */
    private fun <T> usable(value: T): T {
        check(!released) {
            "This BunnyStreamApi instance has been released. Create another one with " +
                "BunnyStreamApi.create(...), or call BunnyStreamApi.initialize(...) again."
        }
        return value
    }

    override suspend fun fetchPlayerSettings(
        libraryId: Long,
        videoId: String,
        token: String?,
        expires: Long?,
    ): BunnyResult<PlayerSettings> {
        return settingsRepository.fetchSettings(libraryId, videoId, token, expires)
    }
}

/** True when [this] media type is textual (JSON/text/xml/form) and safe to log inline. */
private fun MediaType?.isTextual(): Boolean {
    if (this == null) return false
    if (type == "text") return true
    return subtype.contains("json", ignoreCase = true) ||
        subtype.contains("xml", ignoreCase = true) ||
        subtype.contains("urlencoded", ignoreCase = true)
}

private fun Response.isTextBody(): Boolean = body?.contentType().isTextual()

/** Header names whose values are secret and must never be written to logs. */
private val REDACTED_HEADERS = setOf("AccessKey", "AuthorizationSignature")

/**
 * Renders HTTP [headers] for logging, one `name: value` per line. Values of [REDACTED_HEADERS]
 * (API key / upload signature) are masked so secrets don't leak into logcat. Returns "" when empty.
 */
private fun formatHeaders(headers: Headers): String {
    if (headers.size == 0) return ""
    return "\nheaders:\n" + (0 until headers.size).joinToString("\n") { i ->
        val name = headers.name(i)
        val value = if (REDACTED_HEADERS.any { it.equals(name, ignoreCase = true) }) {
            "██ (redacted)"
        } else {
            headers.value(i)
        }
        "  $name: $value"
    }
}

/**
 * A JSON `streamKey` member (any case) with a non-empty string value; group 1 keeps the name and
 * colon. The value may also run to the end of the text: a logged body is cut at
 * [HTTP_LOG_MAX_BODY_BYTES], and the cut can fall inside a key.
 */
private val STREAM_KEY_MEMBER =
    Regex("""("streamKey"\s*:\s*)"(?:[^"\\]|\\.)+(?:"|\\?$)""", RegexOption.IGNORE_CASE)

/**
 * An SRT URL's query, which carries the stream key; group 1 keeps the scheme, host and port.
 * Also matches the JSON-escaped form, `srt:\/\/`.
 */
private val SRT_URL_QUERY = Regex("""(srt:(?:\\?/){2}[^"?\s]*)\?[^"\s]*""", RegexOption.IGNORE_CASE)

/**
 * Hides the secrets a logged body can hold: every non-empty `streamKey` value (a stream's, an
 * output's, the library's auto-create key) becomes `***`, and an SRT URL keeps only
 * `srt://host:port?***`. An empty key stays empty, so a stream created with the library's key is
 * still recognisable.
 */
internal fun redactBodySecrets(body: String): String = body
    .replace(STREAM_KEY_MEMBER) { "${it.groupValues[1]}\"***\"" }
    .replace(SRT_URL_QUERY) { "${it.groupValues[1]}?***" }

/** Bodies larger than this are summarized rather than buffered into a String for the log. */
private const val HTTP_LOG_MAX_BODY_BYTES = 64L * 1024L

/**
 * Renders a request body for logging. Small textual bodies are returned verbatim; large or binary
 * bodies (image/video uploads) are summarized as `<N bytes type>` so we never buffer a whole file
 * into a String. Returns null when there's no body.
 */
private fun describeRequestBody(body: RequestBody?): String? {
    if (body == null) return null
    val contentLength = body.contentLength()
    return if (body.contentType().isTextual() && contentLength in 1..HTTP_LOG_MAX_BODY_BYTES) {
        val buffer = Buffer()
        body.writeTo(buffer)
        redactBodySecrets(buffer.readUtf8())
    } else {
        "<$contentLength bytes ${body.contentType() ?: "binary"}>"
    }
}
