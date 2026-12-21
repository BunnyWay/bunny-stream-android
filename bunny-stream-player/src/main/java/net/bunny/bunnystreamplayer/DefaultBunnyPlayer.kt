package net.bunny.bunnystreamplayer

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.AdOverlayInfo
import androidx.media3.common.AdViewProvider
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.ima.ImaAdsLoader
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.ui.PlayerView
import com.google.ads.interactivemedia.v3.api.AdErrorEvent
import com.google.ads.interactivemedia.v3.api.AdEvent
import com.google.ads.interactivemedia.v3.api.ImaSdkFactory
import net.bunny.bunnystreamplayer.ads.adTagUrlOrNull
import net.bunny.bunnystreamplayer.cmcd.CmcdBeacons
import net.bunny.bunnystreamplayer.cmcd.CmcdBeaconSender
import net.bunny.bunnystreamplayer.cmcd.CmcdEventContext
import net.bunny.bunnystreamplayer.cmcd.CmcdEventReporter
import net.bunny.bunnystreamplayer.cmcd.cmcdEventSink
import net.bunny.bunnystreamplayer.cmcd.CmcdPendingSessions
import net.bunny.bunnystreamplayer.cmcd.CmcdPlaybackObserver
import net.bunny.bunnystreamplayer.cmcd.CmcdPlayerSnapshot
import net.bunny.bunnystreamplayer.cmcd.CmcdPlayState
import net.bunny.bunnystreamplayer.cmcd.CmcdResolver
import net.bunny.bunnystreamplayer.cmcd.CmcdPlaylistDataSource
import net.bunny.bunnystreamplayer.cmcd.CmcdSegmentIndex
import net.bunny.bunnystreamplayer.cmcd.CmcdSession
import net.bunny.bunnystreamplayer.cmcd.CmcdStateTracker
import net.bunny.bunnystreamplayer.cmcd.CmcdStreamType
import net.bunny.bunnystreamplayer.cmcd.eventEndpointOrNull
import net.bunny.api.CmcdConfig
import java.util.UUID
import com.google.android.gms.cast.framework.CastState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.bunny.bunnystreamplayer.ui.widget.BunnyPlayerView
import net.bunny.player.R
import net.bunny.api.BunnyCdn
import net.bunny.api.BunnyStreamApi
import net.bunny.api.BunnyStreamConfig
import net.bunny.api.playback.DefaultPlaybackPositionManager
import net.bunny.api.playback.PlaybackPosition
import net.bunny.api.playback.PlaybackPositionManager
import net.bunny.api.playback.ResumeConfig
import net.bunny.api.playback.ResumePositionListener
import net.bunny.api.settings.PlaybackSpeedManager
import net.bunny.api.settings.domain.model.PlayerSettings
import net.bunny.bunnystreamplayer.cast.BunnyMediaItemConverter
import net.bunny.bunnystreamplayer.cast.CastCustomData
import net.bunny.bunnystreamplayer.cast.CastTrackBridge
import net.bunny.bunnystreamplayer.common.BunnyPlayer
import net.bunny.bunnystreamplayer.config.PlaybackSpeedConfig
import net.bunny.bunnystreamplayer.config.PlaybackSpeedPreferences
import net.bunny.bunnystreamplayer.context.AppCastContext
import net.bunny.bunnystreamplayer.model.AudioTrackInfo
import net.bunny.bunnystreamplayer.model.AudioTrackInfoOptions
import net.bunny.bunnystreamplayer.model.Chapter
import net.bunny.bunnystreamplayer.model.Moment
import net.bunny.bunnystreamplayer.model.RetentionGraphEntry
import net.bunny.bunnystreamplayer.model.SeekThumbnail
import net.bunny.bunnystreamplayer.model.SubtitleInfo
import net.bunny.bunnystreamplayer.model.Subtitles
import net.bunny.bunnystreamplayer.model.VideoQuality
import net.bunny.bunnystreamplayer.model.VideoQualityOptions
import net.bunny.api.video.domain.model.Video
import kotlin.math.ceil
import kotlin.math.round
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * The ExoPlayer-based implementation of [BunnyPlayer], obtained through [getInstance].
 *
 * The engine is a process-wide singleton: every
 * [net.bunny.bunnystreamplayer.ui.BunnyStreamPlayer] view in the app shares this one instance;
 * use one player view at a time. Apps that embed the
 * player view never create this class themselves; use the engine directly only when building
 * custom player chrome on top of the [BunnyPlayer] interface.
 */
@SuppressLint("UnsafeOptInUsageError")
class DefaultBunnyPlayer private constructor(private val appContext: Context) : BunnyPlayer {

    companion object {
        private const val TAG = "DefaultBunnyPlayer"

        private const val SEEK_SKIP_MILLIS = 10 * 1000
        private const val THUMBNAILS_PER_IMAGE = 36
        private const val BITS_PER_KILOBIT = 1_000L

        /** How far down an error's causes to look for the HTTP status behind it. */
        private const val MAX_CAUSE_DEPTH = 8

        @Volatile
        private var instance: BunnyPlayer? = null

        /** Returns the shared playback engine, creating it on first use. */
        fun getInstance(context: Context) =
            instance ?: synchronized(this) {
                instance ?: DefaultBunnyPlayer(context.applicationContext).also { instance = it }
            }
        fun isRunningOnTV(context: Context): Boolean {
            return context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        }
    }

    // Override the context property from BunnyPlayer interface
    override val context: Context get() = this.appContext

    // Speed Variables
    private var speedConfig = PlaybackSpeedConfig()
    private val speedPreferences = PlaybackSpeedPreferences(context)
    private val speedManager = PlaybackSpeedManager()

    // Player Position Variables
    private var currentLibraryId: Long? = null
    private var resumePosition: Long = 0L

    private var localPlayer: Player? = null
    private var castPlayer: Player? = null
    override var currentPlayer: Player? = null

    private var currentVideo: Video? = null
    private var currentVideoId: String? = null
    private var selectedSubtitle: SubtitleInfo? = null
    private var subtitlesEnabled = false

    override var autoPaused = false

    // Resume position functionality
    override var positionManager: PlaybackPositionManager? = null
    private var resumePositionListener: ResumePositionListener? = null
    private val coroutineScope = CoroutineScope(Dispatchers.Main)

    private var autoSaveJob: Job? = null
    private val autoSaveInterval = 10_000L // 10 seconds

    // CMCD (CTA-5004) telemetry: request mode, always attached as a v1 ?CMCD= query param (internal
    // SDK logic, no integrator toggle, mirroring iOS's fixed-transport design). Only the stream type
    // varies per playback (VOD -> st=v, live -> st=l/e), set by the caller. The player snapshot is
    // refreshed on the main thread by cmcdSnapshotJob and read (via @Volatile) from the ExoPlayer
    // loader threads.
    @Volatile
    private var cmcdStreamType: CmcdStreamType = CmcdStreamType.VOD

    /** The CMCD `cid` of the next playback when it is not the video id. See [setCmcdStreamType]. */
    @Volatile
    private var cmcdContentIdOverride: String? = null

    /** The CMCD `sid` of the next playback when its screen owns one. See [setCmcdStreamType]. */
    @Volatile
    private var cmcdScreenSessionId: String? = null
    @Volatile
    private var cmcdSnapshot: CmcdPlayerSnapshot = CmcdPlayerSnapshot()
    private var cmcdSnapshotJob: Job? = null

    /** The CMCD session of the current playback; its `sid` is shared by every CMCD transport. */
    internal var cmcdSession: CmcdSession? = null
        private set

    /** CMCD `sta`/`bc` source of the current playback: event mode's states, request mode's `bs`. */
    internal var cmcdStateTracker: CmcdStateTracker? = null
        private set

    /** CMCD v2 event-mode records of the current playback. */
    internal var cmcdEventReporter: CmcdEventReporter? = null
        private set
    private var cmcdPlaybackObserver: CmcdPlaybackObserver? = null
    private var cmcdIntervalJob: Job? = null

    /** What this player pointed [cmcdEventReporter] at, so it only detaches its own context. */
    private var cmcdReporterContext: (() -> CmcdEventContext)? = null

    /** CMCD settings of the current playback, from the instance the view plays from. */
    private var cmcdConfig: CmcdConfig = CmcdConfig()

    /** Beacon sender of the current playback; null while event mode is off. */
    private var cmcdSender: CmcdBeaconSender? = null

    /** User-Agent of the current playback's media requests, reused for beacons. */
    private var cmcdUserAgent: String? = null

    // Throughput estimate behind CMCD `mtp`. The same instance is handed to the ExoPlayer, so the
    // value is the one adaptive track selection works from.
    private val bandwidthMeter by lazy { DefaultBandwidthMeter.getSingletonInstance(appContext) }
    private val cmcdSnapshotInterval = 1_000L // 1 second
    private var chapters = listOf<Chapter>()
        set(value) {
            field = value
            playerStateListener?.onChaptersUpdated(chapters)
        }

    private var moments = listOf<Moment>()
        set(value) {
            field = value
            playerStateListener?.onMomentsUpdated(moments)
        }

    private var retentionData = listOf<RetentionGraphEntry>()
        set(value) {
            field = value
            playerStateListener?.onRetentionGraphUpdated(retentionData)
        }

    override var playerStateListener: PlayerStateListener? = null
        set(value) {
            field = value
            playerStateListener?.onPlayingChanged(isPlaying())
            playerStateListener?.onMutedChanged(isMuted())
            playerStateListener?.onChaptersUpdated(chapters)
            playerStateListener?.onMomentsUpdated(moments)
            playerStateListener?.onRetentionGraphUpdated(retentionData)
        }

    /**
     * SDK-internal companion to [playerStateListener] for the structured failure report. Fires
     * before [PlayerStateListener.onPlayerError] so the SDK's own surfaces can settle their state
     * first. Not part of [BunnyPlayer]: the public interface only speaks in messages, and a
     * Kotlin interface cannot carry an internal member.
     */
    internal var playbackFailureInfoListener: ((PlaybackFailureInfo) -> Unit)? = null

    /**
     * SDK-internal: fires `true` when an ad break starts and `false` when content takes over again,
     * so the view can take its own overlays out of the ad's way. Same reasoning as
     * [playbackFailureInfoListener] for keeping it off [BunnyPlayer].
     */
    internal var adPlaybackListener: ((Boolean) -> Unit)? = null

    /**
     * Client-side ads (VAST / VMAP through the Google IMA SDK). One loader per [playVideo] that has an
     * ad tag, released when the next video loads or the engine is released. Keeping it for the whole
     * video is what stops a pre-roll from playing twice when the player moves to Chromecast and back:
     * the loader remembers which ad breaks were already played.
     */
    private var adsLoader: ImaAdsLoader? = null

    /**
     * Where IMA draws the ad UI (countdown, skip button, "learn more"). IMA takes its container once,
     * when the ads are requested, and keeps it for the whole video. Handing it a player view's own
     * ad overlay would leave the UI behind in the inline view when the viewer goes fullscreen: the
     * mid-roll then plays with no skip button, and IMA, measuring an invisible container, reports
     * the impression late. So IMA gets this container instead, and [attachAdUi] moves it into
     * whichever view shows the video.
     */
    private var adUiContainer: FrameLayout? = null

    /** The view [adUiContainer] currently sits in. Its controls are what IMA has to look past. */
    private var adUiHost: PlayerView? = null

    /**
     * Last ad state passed to [adPlaybackListener]. Written on the main thread, read from the
     * position auto-save as well, which runs off it and must not touch the player there.
     */
    @Volatile
    private var playingAd = false

    /**
     * A content seek asked for while an ad was playing. media3 ignores seeks during ads ("seekTo
     * ignored because an ad is playing"), and the resume prompt is answered exactly then, while the
     * pre-roll runs, so the position is held here and applied when the ad break ends.
     * [C.TIME_UNSET] stands for the default position: the live edge after a pre-roll on live.
     */
    private var pendingContentSeekMs: Long? = null

    /** The ad group last seen playing, so [syncAdPlayback] can tell when IMA has closed it. */
    private var lastAdGroupIndex = C.INDEX_UNSET

    private var mediaItem: MediaItem? = null
    private var mediaItemBuilder: MediaItem.Builder? = null

    private var trackSelector: DefaultTrackSelector? = null

    // Max video size the current video's DRM license allows on this device (width to height), or
    // null when it allows every rendition. Set per video in playVideo; see WidevinePolicy.
    private var drmMaxVideoSize: Pair<Int, Int>? = null
    private var drmMaxResolution: Int? = null

    private val httpDataSourceFactory: HttpDataSource.Factory =
        DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)

    private val dataSourceFactory: DataSource.Factory = DataSource.Factory {
        val dataSource: HttpDataSource = httpDataSourceFactory.createDataSource()
        // Needed if "Block Direct Url File Access" is enabled on Dashboard
        dataSource.setRequestProperty("Referer", BunnyCdn.REFERER)
        dataSource
    }

    private val drmConfig = MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID)

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (player === currentPlayer) syncAdPlayback(player)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            Log.d(TAG, "onIsPlayingChanged: $isPlaying")
            playerStateListener?.onPlayingChanged(isPlaying)
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            Log.d(TAG, "onPlaybackParametersChanged speed: ${playbackParameters.speed}")
            playerStateListener?.onPlaybackSpeedChanged(playbackParameters.speed)
        }

        override fun onIsLoadingChanged(isLoading: Boolean) {
            Log.d(TAG, "onIsLoadingChanged isLoading: $isLoading")
            playerStateListener?.onLoadingChanged(isLoading)
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            Log.d(TAG, "onVideoSizeChanged: ${videoSize.width}x${videoSize.height}")
            playerStateListener?.onVideoSizeChanged(videoSize.width, videoSize.height)
        }

        override fun onTracksChanged(tracks: Tracks) {
            super.onTracksChanged(tracks)
            Log.d(TAG, "onTracksChanged tracks: $tracks")
            // The receiver's track list arrives asynchronously after the
            // cast load, so selections made before (or while) casting can't
            // be applied in one shot — reconcile whenever the receiver
            // reports tracks. Both bridge calls no-op once in sync.
            if (isCasting()) {
                reconcileCastSelections()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            super.onPlayerError(error)
            Log.e(TAG, "❌ Player error (${error.errorCodeName}): ${error.message}", error)

            error.errorCode.let {
                when (error.errorCode) {
                    PlaybackException.ERROR_CODE_DRM_UNSPECIFIED ->
                        Log.e(TAG, "DRM unspecified error – possibly malformed license or unknown cause")

                    PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED ->
                        Log.e(TAG, "DRM scheme unsupported – device or ExoPlayer doesn't support Widevine")

                    PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED ->
                        Log.e(TAG, "DRM provisioning failed – check internet connection or device provisioning")

                    PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR ->
                        Log.e(TAG, "DRM content error – possibly corrupted or tampered content keys")

                    PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED ->
                        Log.e(TAG, "DRM license acquisition failed – invalid license URL or headers")

                    PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION ->
                        Log.e(TAG, "DRM disallowed operation – action not permitted by DRM policy (e.g. seeking)")

                    PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR ->
                        Log.e(TAG, "DRM system error – device DRM stack failure (e.g. MediaDrm crash)")

                    PlaybackException.ERROR_CODE_DRM_DEVICE_REVOKED ->
                        Log.e(TAG, "DRM device revoked – device has been blacklisted for content protection")

                    PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED ->
                        Log.e(TAG, "DRM license expired – request a new license or check expiration settings")

                    else -> Log.w(TAG, "Unhandled DRM error code: ${error.errorCodeName}")
                }
            }

            val info = PlaybackFailureInfo.from(
                error = error,
                blockedMessage = { context.getString(R.string.error_video_not_available) },
                noInternetMessage = { context.getString(R.string.error_no_internet_connection) },
            )
            // The real reason always lands in logcat for the integrator. Viewers of a blocked
            // stream (HTTP 403: geo-blocking, hotlink protection, expired token — not told apart)
            // only ever get the generic copy, and a device that lost its connection is told that
            // rather than an engine code.
            Log.w(
                TAG,
                "playback failure http=${info.httpStatus} sinkhole=${info.sinkholeAddress} ${info.rawMessage}",
            )
            // SDK surfaces get the structured report first so they can settle their own state
            // before the public callback paints the built-in error banner.
            playbackFailureInfoListener?.invoke(info)
            playerStateListener?.onPlayerError(info.userMessage)
        }
    }

    override var seekThumbnail: SeekThumbnail? = null

    override var playerSettings: PlayerSettings? = null

    // Carries the Bunny receiver's LoadRequest shape (metadata, sideloaded
    // captions, DRM + theming customData); refreshed on every playVideo.
    private val castMediaItemConverter = BunnyMediaItemConverter()

    // Mirrors the SessionAvailabilityListener callbacks: true while a cast
    // session is connected, regardless of which player is current.
    private var castSessionAvailable = false

    private fun isCasting(): Boolean =
        castPlayer != null && currentPlayer === castPlayer

    private var preferredAudioTrack: AudioTrackInfo? = null

    /**
     * Mirror the locally selected audio/caption tracks to the receiver.
     * Safe to call repeatedly — the bridge skips tracks that are already
     * active.
     */
    private fun reconcileCastSelections() {
        preferredAudioTrack?.let {
            CastTrackBridge.selectAudioTrack(it.languageCode, it.label)
        }
        if (subtitlesEnabled) {
            selectedSubtitle?.let { CastTrackBridge.selectTextTrack(it.language) }
        }
        // The LoadRequest always starts the receiver at 1x — carry a
        // pre-cast local speed over. CastPlayer mirrors the receiver's
        // rate into its playbackParameters, so this converges.
        val localSpeed = localPlayer?.playbackParameters?.speed ?: 1f
        val remoteSpeed = castPlayer?.playbackParameters?.speed ?: 1f
        if (localSpeed > 0f && localSpeed != remoteSpeed) {
            castPlayer?.setPlaybackSpeed(localSpeed)
        }
    }

    init {
        // Only initialize Cast if it's available
        if (AppCastContext.isAvailable()) {
            try {
                castPlayer = CastPlayer(AppCastContext.get(), castMediaItemConverter).also {
                    it.addListener(playerListener)
                    it.setSessionAvailabilityListener(object : SessionAvailabilityListener {
                        override fun onCastSessionAvailable() {
                            Log.d(TAG, "onCastSessionAvailable")
                            castSessionAvailable = true
                            switchCurrentPlayer(it)
                        }

                        override fun onCastSessionUnavailable() {
                            Log.d(TAG, "onCastSessionUnavailable")
                            castSessionAvailable = false
                            // The phone takes the video back, so its own Widevine level counts
                            // again: a video only the receiver could license must not be loaded.
                            val settings = playerSettings?.takeIf { it.drmEnabled }
                            val deviceLevel = settings?.let { WidevinePolicy.deviceSecurityLevel }
                            val refused = settings != null &&
                                !WidevinePolicy.isSecurityLevelSupported(settings, deviceLevel)
                            if (refused) mediaItem = null
                            localPlayer?.let { local -> switchCurrentPlayer(local) }
                            if (refused && settings != null) failUnsupportedSecurityLevel(settings, deviceLevel)
                        }
                    })
                }

                AppCastContext.get().addCastStateListener {
                    Log.d(TAG, "onCastStateChanged: $it")
                    when(it) {
                        CastState.CONNECTED -> {}
                        CastState.CONNECTING -> {}
                        CastState.NOT_CONNECTED -> {}
                        CastState.NO_DEVICES_AVAILABLE -> {}
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to initialize Cast player: ${e.message}")
                castPlayer = null
            }
        } else {
            Log.d(TAG, "Cast framework not available, continuing without Cast support")
            castPlayer = null
        }
    }

    // Resume position methods
    override fun enableResumePosition(config: ResumeConfig) {
        positionManager = DefaultPlaybackPositionManager(context, config)

        // Start auto-save if enabled
        if (config.enableAutoSave) {
            startAutoSavePosition(config.saveInterval)
        }
    }
    override fun disableResumePosition() {
        positionManager = null
        resumePositionListener = null
        stopAutoSavePosition()
    }

    override fun clearSavedPosition(videoId: String) {
        positionManager?.let { manager ->
            coroutineScope.launch {
                manager.clearPosition(videoId)
            }
        }
    }
    override fun setResumePositionListener(listener: ResumePositionListener) {
        resumePositionListener = listener
    }
    override fun clearAllSavedPositions() {
        positionManager?.let { manager ->
            coroutineScope.launch {
                manager.clearAllPositions()
            }
        }
    }

    override fun getAllSavedPositions(callback: (List<PlaybackPosition>) -> Unit) {
        positionManager?.let { manager ->
            coroutineScope.launch {
                val positions = manager.getAllPositions()
                withContext(Dispatchers.Main) {
                    callback(positions)
                }
            }
        } ?: callback(emptyList())
    }

    override fun exportPositions(callback: (String) -> Unit) {
        positionManager?.let { manager ->
            coroutineScope.launch {
                val jsonData = manager.exportPositions()
                withContext(Dispatchers.Main) {
                    callback(jsonData)
                }
            }
        } ?: callback("[]")
    }

    override fun importPositions(jsonData: String, callback: (Boolean) -> Unit) {
        positionManager?.let { manager ->
            coroutineScope.launch {
                val success = manager.importPositions(jsonData)
                withContext(Dispatchers.Main) {
                    callback(success)
                }
            }
        } ?: callback(false)
    }

    override fun cleanupExpiredPositions() {
        positionManager?.let { manager ->
            coroutineScope.launch {
                manager.cleanupExpiredPositions()
            }
        }
    }

    private fun startAutoSavePosition(interval: Long = autoSaveInterval) {
        stopAutoSavePosition()

        autoSaveJob = coroutineScope.launch(Dispatchers.Main) { // <- Use Main dispatcher
            while (isActive) {
                delay(interval)
                // An ad's progress is not the video's: nothing is saved until content is back.
                if (isPlaying() && !isPlayingAd()) { // Now safely on main thread
                    // Move save operation to background
                    launch(Dispatchers.IO) {
                        saveCurrentPosition()
                    }
                }
            }
        }
        Log.d(TAG, "Auto-save position started with interval: ${interval}ms")
        startCmcdSnapshotUpdates()
    }

    private fun stopAutoSavePosition() {
        autoSaveJob?.cancel()
        autoSaveJob = null
        stopCmcdSnapshotUpdates()
        Log.d(TAG, "Auto-save position stopped")
    }

    /**
     * Sets the CMCD `st` for subsequent playback (VOD -> v, live with or without DVR -> l), the `cid` to
     * report instead when the engine's video id is not the content's own id, and the `sid` when
     * the screen owns the session: the live screen keeps one for waiting, the live edge and the
     * recording (see [CmcdPendingSessions]). Internal.
     */
    internal fun setCmcdStreamType(
        streamType: CmcdStreamType,
        contentId: String? = null,
        sessionId: String? = null,
    ) {
        cmcdStreamType = streamType
        cmcdContentIdOverride = contentId
        cmcdScreenSessionId = sessionId
        // The cast receiver needs the same live/VOD distinction: a live
        // LoadRequest must carry STREAM_TYPE_LIVE for live UI on the TV.
        castMediaItemConverter.isLiveStream = streamType != CmcdStreamType.VOD
        Log.d(TAG, "CMCD streamType=$streamType (query)")
    }

    /** Refreshes the CMCD player snapshot on the main thread so loader threads can read it safely. */
    private fun startCmcdSnapshotUpdates() {
        stopCmcdSnapshotUpdates()
        cmcdSnapshotJob = coroutineScope.launch(Dispatchers.Main) {
            while (isActive) {
                currentPlayer?.let { player ->
                    val exo = localPlayer as? ExoPlayer
                    // An ad's renditions are not the content's: keep the content's while one plays.
                    val ad = player.isPlayingAd
                    cmcdSnapshot = CmcdPlayerSnapshot(
                        bufferLengthMs = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0L),
                        buffering = player.playbackState == Player.STATE_BUFFERING,
                        videoBitrateKbps = if (ad) cmcdSnapshot.videoBitrateKbps else exo?.videoFormat.bitrateKbps(),
                        audioBitrateKbps = if (ad) cmcdSnapshot.audioBitrateKbps else exo?.audioFormat.bitrateKbps(),
                        measuredThroughputKbps = bandwidthMeter.bitrateEstimate / BITS_PER_KILOBIT,
                    )
                }
                delay(cmcdSnapshotInterval)
            }
        }
    }

    /** CMCD `br` in kbps; null when the rendition does not declare its bitrate. */
    private fun Format?.bitrateKbps(): Long? =
        this?.bitrate?.takeIf { it != Format.NO_VALUE && it > 0 }?.let { it / BITS_PER_KILOBIT }

    private fun stopCmcdSnapshotUpdates() {
        cmcdSnapshotJob?.cancel()
        cmcdSnapshotJob = null
    }

    /**
     * Tracks the CMCD player state of the playback [player] was built for: request mode's `bs`
     * (one per stall) and, when the instance turned event mode on, event records with the
     * playback's CMCD session, so records and segment requests share one `sid`.
     */
    private fun startCmcdStateTracking(player: ExoPlayer) {
        stopCmcdStateTracking()
        val session = cmcdSession ?: return
        val reporter = startCmcdEventReporter(player, session)
        if (reporter == null && !cmcdConfig.requestMode) return
        // Recovering in place takes a parked session off the parking again; a live screen's
        // session is held by the screen either way.
        val parksOnFailure = reporter != null && session.sessionId != cmcdScreenSessionId
        val tracker = CmcdStateTracker(
            onStateChange = { _, to, at ->
                // A stall after the content started: the next media request says so, once.
                if (to == CmcdPlayState.REBUFFERING) session.onRebuffer()
                if (reporter != null) {
                    val error = if (to == CmcdPlayState.FATAL) player.playerError else null
                    reporter.onStateChange(to, at, error?.errorCodeName, error?.httpResponseCode())
                }
                // A failed playback is often retried; parking the session lets the retry continue
                // it instead of opening a new one.
                if (parksOnFailure && reporter != null) {
                    if (to == CmcdPlayState.FATAL) {
                        CmcdPendingSessions.park(session.contentId, reporter)
                    } else {
                        CmcdPendingSessions.remove(session.contentId, reporter)
                    }
                }
            },
            onBitrateChange = { _, to, at -> reporter?.onBitrateChange(to, at) },
        )
        cmcdStateTracker = tracker
        cmcdPlaybackObserver = CmcdPlaybackObserver(player, tracker).also { it.attach() }
    }

    /**
     * The event-mode reporter of [session], or null while event mode is off or has no endpoint. A
     * live screen's session continues the reporter the screen holds (waiting, the live edge, the
     * recording), and a retry of a playback that just failed continues the failed one.
     */
    private fun startCmcdEventReporter(player: ExoPlayer, session: CmcdSession): CmcdEventReporter? {
        val endpoint = cmcdConfig.eventEndpointOrNull(playerSettings?.pullZoneId, currentLibraryId)
        if (endpoint == null) {
            if (cmcdConfig.eventMode) Log.w(TAG, "CMCD event mode skipped: no pull zone for this playback")
            return null
        }
        val sender = CmcdBeacons.sender(endpoint, cmcdUserAgent)
        cmcdSender = sender
        val newReporter = {
            CmcdEventReporter(
                sessionId = session.sessionId,
                contentId = session.contentId,
                streamType = session.streamType,
                context = { CmcdEventContext() },
                sink = cmcdEventSink(sender),
            )
        }
        val reporter = if (session.sessionId == cmcdScreenSessionId) {
            CmcdPendingSessions.hold(session.contentId, session.sessionId, newReporter)
        } else {
            CmcdPendingSessions.take(session.contentId)?.takeIf { it.sessionId == session.sessionId }
                ?: newReporter()
        }
        val context = { CmcdEventContext(playheadMs = player.currentPosition, snapshot = cmcdSnapshot) }
        reporter.streamType = session.streamType
        reporter.context = context
        reporter.sink = cmcdEventSink(sender)
        cmcdEventReporter = reporter
        cmcdReporterContext = context
        cmcdIntervalJob = coroutineScope.launch(Dispatchers.Main) {
            while (isActive) {
                delay(CmcdEventReporter.INTERVAL_MS)
                reporter.onInterval(System.currentTimeMillis())
                cmcdSender?.flush()
            }
        }
        return reporter
    }

    /** The HTTP status of the request behind this error, when a bad status caused it. */
    private fun Throwable.httpResponseCode(): Int? =
        generateSequence(this) { it.cause }.take(MAX_CAUSE_DEPTH)
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()?.responseCode

    /** Ends event tracking of the current playback and sends what it left in the buffer. */
    private fun stopCmcdStateTracking() {
        cmcdIntervalJob?.cancel()
        cmcdIntervalJob = null
        cmcdPlaybackObserver?.detach()
        cmcdPlaybackObserver = null
        // The reporter may stay parked for a retry, or held by the live screen for its next player;
        // it must not keep this player alive meanwhile. The next player may already have pointed
        // it at itself, so only this player's own context is detached.
        cmcdEventReporter?.let { reporter ->
            if (reporter.context === cmcdReporterContext) reporter.context = { CmcdEventContext() }
        }
        cmcdEventReporter = null
        cmcdReporterContext = null
        cmcdStateTracker = null
        cmcdSender?.flush()
        cmcdSender = null
    }

    /**
     * Opens the CMCD session of a new playback and, with request mode on, wraps [http] so every
     * media request gets a CMCD v1 `?CMCD=` query param. A live screen's playback keeps the
     * screen's `sid`, and the retry of a playback that just failed keeps the failed one's.
     */
    @SuppressLint("UnsafeOptInUsageError")
    private fun buildCmcdDataSourceFactory(
        http: DataSource.Factory,
        contentId: String,
        streamingFormat: String,
        contentHost: String?,
    ): DataSource.Factory {
        // A new playback starts from a clean snapshot: the previous video's buffer and bitrate
        // must not leak into this one's first requests.
        cmcdSnapshot = CmcdPlayerSnapshot()
        val segments = CmcdSegmentIndex()
        // The live screen's session (waiting, live edge, recording), else a failed playback's
        // session waiting for this retry, else a new one.
        val sessionId = cmcdScreenSessionId
            ?: CmcdPendingSessions.peek(contentId)?.sessionId
            ?: UUID.randomUUID().toString()
        val session = CmcdSession(
            contentId = contentId,
            streamType = cmcdStreamType,
            streamingFormat = streamingFormat,
            sessionId = sessionId,
            snapshotProvider = { cmcdSnapshot },
            segmentDurationMs = segments::durationMs,
            segmentBitrateKbps = segments::bitrateKbps,
        )
        cmcdSession = session
        if (!cmcdConfig.requestMode) return http
        // The playlist tap sits outside the resolver, so it sees each request's own URL: the same
        // one segment URLs are resolved against, and the one `d` and `br` are looked up by.
        return CmcdPlaylistDataSource.Factory(
            ResolvingDataSource.Factory(http, CmcdResolver(session, contentHost)),
            segments,
        )
    }

    private fun checkForSavedPosition(videoId: String) {
        positionManager?.let { manager ->
            coroutineScope.launch {
                val savedPosition = manager.getPosition(videoId)
                if (savedPosition != null) {
                    resumePositionListener?.onResumePositionAvailable(videoId, savedPosition)
                }
            }
        }
    }
    private fun saveCurrentPosition() {
        if (isPlayingAd()) return
        currentVideoId?.let { videoId ->
            positionManager?.let { manager ->
                coroutineScope.launch {
                    // Get position on main thread
                    val position = withContext(Dispatchers.Main) {
                        getCurrentPosition()
                    }
                    val duration = withContext(Dispatchers.Main) {
                        getDuration()
                    }

                    // Save on background thread
                    withContext(Dispatchers.IO) {
                        if (position > 0 && duration > 0) {
                            manager.savePosition(videoId, position, duration)
                            val savedPosition = PlaybackPosition(
                                videoId = videoId,
                                position = position,
                                duration = duration,
                                timestamp = System.currentTimeMillis(),
                                watchPercentage = position.toFloat() / duration.toFloat()
                            )

                            // Notify listener on main thread
                            withContext(Dispatchers.Main) {
                                resumePositionListener?.onResumePositionSaved(videoId, savedPosition)
                            }
                        }
                    }
                }
            }
        }
    }

    // Add configuration method
    override fun setPlaybackSpeedConfig(config: PlaybackSpeedConfig) {
        this.speedConfig = config
        if (config.rememberLastSpeed) {
            loadSavedSpeed()
        }
    }

    override fun loadSavedSpeed() {
        if (speedConfig.rememberLastSpeed && currentPlayer != null) {
            val savedSpeed = speedPreferences.getLastSpeed(speedConfig.defaultSpeed)
            Log.d(TAG, "Loading saved speed: $savedSpeed")
            if (savedSpeed != speedConfig.defaultSpeed) {
                currentPlayer?.setPlaybackSpeed(savedSpeed)
            }
        }
    }

    @SuppressLint("UnsafeOptInUsageError")
    override fun playVideo(
        playerView: PlayerView,
        video: Video,
        retentionData: Map<Int, Int>,
        playerSettings: PlayerSettings,
        licenseBaseApi: String,
        userAgent: String?,
        token: String?,
        expires: Long?,
        cmcd: CmcdConfig?,
    ) {
        Log.d(TAG, "playVideo(video=$video, retentionData=$retentionData, playerSettings=$playerSettings)")
        // Same selection rule as the User-Agent: the instance the view plays from, else the
        // process-default instance, else the defaults (request mode on, event mode off).
        cmcdConfig = cmcd ?: BunnyStreamApi.getInstanceOrNull()?.config?.cmcd ?: CmcdConfig()

        // Save position of previous video before switching
        saveCurrentPosition()

        this.playerSettings = playerSettings
        currentVideo = video
        currentVideoId = video.id
        // Per-video state: the local preference dies with the fresh track
        // selector below, so the cast-side preference must not outlive it
        // (it would re-apply video A's language on whatever plays next).
        preferredAudioTrack = null

        currentLibraryId = video.videoLibraryId
        resumePosition = playerSettings.resumePosition

        // Enterprise DRM restrictions concern this device's own decoder. While a cast session is
        // up the receiver plays the video and licenses it with its own Widevine level, so only the
        // refusal waits for the handback (onCastSessionUnavailable). The cap is set either way: it
        // lives on the local track selector, which is the one that takes over when casting ends.
        val deviceDrmLevel = if (playerSettings.drmEnabled) WidevinePolicy.deviceSecurityLevel else null
        if (!castSessionAvailable && !WidevinePolicy.isSecurityLevelSupported(playerSettings, deviceDrmLevel)) {
            failUnsupportedSecurityLevel(playerSettings, deviceDrmLevel)
            return
        }
        drmMaxResolution = WidevinePolicy.maxResolution(playerSettings, deviceDrmLevel)
        drmMaxVideoSize = drmMaxResolution?.let {
            WidevinePolicy.maxVideoSize(it, video.width, video.height)
        }
        drmMaxResolution?.let {
            Log.i(TAG, "Widevine L$deviceDrmLevel: the library licenses up to ${it}p here, capping video")
        }

        // Set up TransferListener for debugging
        val transferListener = object : TransferListener {
            override fun onTransferInitializing(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean
            ) {

            }

            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                Log.d(TAG, "HTTP ▶️ ${dataSpec.uri}")
            }

            override fun onBytesTransferred(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
                bytesTransferred: Int
            ) {

            }

            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                Log.d(TAG, "HTTP ✅ ${dataSpec.uri}")
            }
        }

        // Create HTTP data source factory with headers
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(mapOf("Referer" to BunnyCdn.REFERER))
            .setUserAgent(
                // The view passes the User-Agent of the instance it plays from, so media requests
                // carry the same integrator identification as that instance's API/upload calls.
                // Fall back to the process-default instance, then to the SDK's own agent, so even
                // a player used without an instance reports the OS, the device and the SDK version.
                (
                    userAgent
                        ?: BunnyStreamApi.getInstanceOrNull()?.config?.userAgent
                        ?: BunnyStreamConfig.defaultUserAgent()
                    ).also { cmcdUserAgent = it },
            )
            .setTransferListener(transferListener)

        // Create media source factory without setDrmSessionManagerProvider.
        // CMCD (Common Media Client Data, CTA-5004) request mode attaches client playback telemetry
        // (session id, buffer length, bitrate, throughput, stream/object type, startup and
        // buffer-starvation flags) to every media request so the CDN receives it. Request mode stays
        // on CMCD v1, as agreed with bunny.net; v2 is for event mode. We inject it ourselves rather
        // than through media3's CmcdConfiguration, so the session (sid) is ours and can be shared
        // with event mode: buildCmcdDataSourceFactory wraps the HTTP data source with a
        // ResolvingDataSource that appends a `?CMCD=` query parameter per request.
        // Manifest container resolved from the URL: HLS (.m3u8 / Bunny's extension-less URLs) or
        // DASH (.mpd). ExoPlayer plays both from the same engine (the media3-exoplayer-dash module
        // supplies the DashMediaSource); DefaultMediaSourceFactory picks HLS vs DASH from the
        // MediaItem MIME below. Drives the CMCD `sf` too.
        val manifestFormat = ManifestFormat.fromUrl(playerSettings.videoUrl)
        val cmcdContentId = cmcdContentIdOverride ?: video.id
        val cmcdDataSourceFactory = buildCmcdDataSourceFactory(
            httpFactory,
            cmcdContentId,
            manifestFormat.cmcdSf,
            contentHost = Uri.parse(playerSettings.videoUrl).host,
        )
        val mediaSourceFactory = DefaultMediaSourceFactory(context)
            .setDataSourceFactory(cmcdDataSourceFactory)

        // Set up subtitle tracks if available. They used to be flagged DEFAULT, which made media3
        // show the first one at start while getSubtitles() and areSubtitlesEnabled() said captions
        // were off. The caption state below decides what shows.
        val subtitleConfigs = video.captions.map { cap ->
            val subUri = Uri.parse("${playerSettings.captionsPath}${cap.languageCode}.vtt?ver=1")
            sideloadedCaption(subUri, cap.languageCode)
        }
        // The caption state carries over to this video (see initialCaption) and is applied to the
        // track selector below, so the first frame already matches what the menus report.
        selectedSubtitle = initialCaption(
            enabled = subtitlesEnabled,
            selected = selectedSubtitle,
            captions = video.captions.map { SubtitleInfo(it.label.orEmpty(), it.languageCode.orEmpty()) },
        )

        // The Widevine license URL, built from the host the caller passed in — never from a
        // process-wide default, which is what used to crash create()-only apps. Needed even when
        // local playback skips DRM: the cast receiver fetches the license itself, so the URL
        // rides to the TV in the LoadRequest customData. The token/expires pair rides along
        // because the receiver has no Referer header to authenticate with.
        val drmLicenseUri = buildString {
            append("$licenseBaseApi/WidevineLicense/")
            append("${video.videoLibraryId}/${video.id}?contentId=${video.id}")
            // Both or neither: expires is part of the token signature, so a
            // URL with only one of them can never validate.
            if (token != null && expires != null) {
                append("&token=$token&expires=$expires")
            }
        }

        // Title + artwork shown by the Chromecast receiver and the cast/notification UI (the
        // Cast MediaItemConverter reads MediaMetadata). Applies to both VOD and live.
        val mediaMetadata = MediaMetadata.Builder()
            .setTitle(video.title?.takeIf { it.isNotBlank() })
            .apply {
                playerSettings.thumbnailUrl
                    .takeIf { it.isNotBlank() }
                    ?.let { setArtworkUri(Uri.parse(it)) }
            }
            .build()

        // Explicit MIME so DefaultMediaSourceFactory builds the right source (HLS vs DASH) even when
        // the URL has no clean extension — Bunny's live/fallback URLs default to HLS.
        val manifestMimeType = when (manifestFormat) {
            ManifestFormat.DASH -> MimeTypes.APPLICATION_MPD
            ManifestFormat.HLS -> MimeTypes.APPLICATION_M3U8
        }
        val mediaItemBuilder = MediaItem.Builder()
            .setUri(playerSettings.videoUrl)
            .setMimeType(manifestMimeType)
            .setMediaMetadata(mediaMetadata)
            .setSubtitleConfigurations(subtitleConfigs)

        // Refresh the cast LoadRequest customData for this video (theming +
        // DRM); the converter sends it with every cast load.
        castMediaItemConverter.castCustomData = CastCustomData.toJson(
            CastCustomData.build(
                playerSettings,
                drmLicenseUri.takeIf { playerSettings.drmEnabled },
            )
        )

        // MediaItem id (used by Cast/analytics). The CMCD content id (`cid`) is set separately by
        // buildCmcdDataSourceFactory from the same guid.
        video.id.takeIf { it.isNotBlank() }?.let { mediaItemBuilder.setMediaId(it) }

        if (playerSettings.drmEnabled) {
            mediaItemBuilder.setDrmConfiguration(
                MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID)
                    .setLicenseUri(drmLicenseUri)
                    .setLicenseRequestHeaders(mapOf("Referer" to BunnyCdn.REFERER))
                    .setMultiSession(true)
                    .setForceDefaultLicenseUri(true)
                    .build()
            )
        }

        // The library's VAST / VMAP tag. The ads configuration only names the tag: the IMA loader
        // that actually requests and plays the ads is wired into the media source factory below.
        // Without that loader media3 logs "Playing media without ads" and skips them silently,
        // which is how ads went missing for a long time.
        val adTagUrl = adTagUrlOrNull(playerSettings.vastTagUrl)
        adTagUrl?.let {
            mediaItemBuilder.setAdsConfiguration(
                MediaItem.AdsConfiguration.Builder(Uri.parse(it)).build()
            )
        }

        // Create new ExoPlayer and assign to PlayerView
        trackSelector = DefaultTrackSelector(context)
        trackSelector?.parameters = trackSelector!!.buildUponParameters()
            .setPreferredVideoMimeType(MimeTypes.VIDEO_H264)
            .apply {
                val maxSize = drmMaxVideoSize
                if (maxSize != null) {
                    setMaxVideoSize(maxSize.first, maxSize.second)
                } else {
                    clearVideoSizeConstraints()
                }
            }
            .selectCaptionLanguage(selectedSubtitle?.language?.takeIf { subtitlesEnabled })
            .build()

        playerView.setShutterBackgroundColor(Color.TRANSPARENT)
        // Honour the host's choice of chrome. This used to be pinned to `true`, which quietly
        // re-enabled the controls on every source change for an app driving its own UI.
        playerView.useController = (playerView as? BunnyPlayerView)?.controlsEnabled ?: true
        playerView.keepScreenOn = true
        Log.d(TAG, "PlayerView attached: ${playerView.isAttachedToWindow}, size: ${playerView.width}x${playerView.height}")

        // Release the previous player before building its replacement. Every ExoPlayer holds a
        // hardware decoder until released, and orphaned players are not collected out of the
        // codec — the live surface re-issues playback on every URL flip (trailer -> live ->
        // recording), which used to leak one player per flip and could end a long session with
        // playback failing on "no codec available".
        // Detach before releasing. A released player left attached takes the view's surface down
        // with it, and the replacement then decodes into nothing: playback runs to completion with
        // the picture black and no error, because nothing actually failed. Only the second and
        // later playback in a session hit it, which is why every single-play test passed.
        playerView.player = null
        stopCmcdStateTracking()
        localPlayer?.release()
        // After the player: releasing it is what detaches the previous video's ads from the loader.
        releaseAdsLoader()

        val adsLoader = adTagUrl?.let { buildAdsLoader(playerSettings.uiLanguage) }
        this.adsLoader = adsLoader
        if (adsLoader != null) {
            val container = FrameLayout(playerView.context)
            adUiContainer = container
            attachAdUi(playerView)
            mediaSourceFactory.setLocalAdInsertionComponents(
                { adsLoader },
                object : AdViewProvider {
                    override fun getAdViewGroup(): ViewGroup = container

                    // Our controls sit above the ad UI; IMA's viewability measurement is told
                    // they are part of the player, not something hiding the ad.
                    override fun getAdOverlayInfos(): List<AdOverlayInfo> =
                        adUiHost?.adOverlayInfos.orEmpty()
                },
            )
        }

        localPlayer = ExoPlayer.Builder(context)
            .setTrackSelector(trackSelector!!)
            .setMediaSourceFactory(mediaSourceFactory)
            .setBandwidthMeter(bandwidthMeter)
            .build().also {
                startCmcdStateTracking(it)
                it.addListener(playerListener)
                it.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY && speedConfig.rememberLastSpeed) {
                            loadSavedSpeed()
                        }
                    }
                })
                it.addAnalyticsListener(object : AnalyticsListener {
                    override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                        Log.d(TAG, "✅ First frame rendered after ${renderTimeMs}ms")
                    }

                    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                        Log.d(TAG, "🎥 Video decoder initialized: $decoderName, took ${initializationDurationMs}ms")
                    }

                    override fun onDrmSessionAcquired(eventTime: AnalyticsListener.EventTime) {
                        Log.d(TAG, "🔐 DRM session acquired")
                    }

                    override fun onDrmKeysLoaded(eventTime: AnalyticsListener.EventTime) {
                        Log.d(TAG, "✅ DRM keys loaded successfully")
                    }

                    override fun onDrmSessionManagerError(eventTime: AnalyticsListener.EventTime, error: Exception) {
                        Log.e(TAG, "❌ DRM session manager error", error)
                        // A failed DRM session does not always surface as a PlaybackException, so
                        // without this the picture simply stops after the frames decoded before
                        // the licence was needed: a black view, no error, nothing to report. Say
                        // it out loud on the same channel every other playback failure uses.
                        playerStateListener?.onPlayerError(
                            "DRM licence failed: ${error.message ?: error::class.java.simpleName}"
                        )
                    }

                    override fun onTracksChanged(eventTime: AnalyticsListener.EventTime, tracks: Tracks) {
                        Log.d(TAG, "🎚 Tracks changed:")
                        for (group in tracks.groups) {
                            for (i in 0 until group.length) {
                                val format = group.getTrackFormat(i)
                                Log.d(TAG, "  - Track: ${format.sampleMimeType}, id=${format.id}, lang=${format.language}, selected=${group.isTrackSelected(i)}")
                            }
                        }
                    }
                })
            }
        // Always the local player, even when this video starts on Chromecast: the receiver gets no
        // client-side ads, and the loader has to know the local player before it is prepared (on a
        // cast handback) or media3 throws instead of playing.
        adsLoader?.setPlayer(localPlayer)

        // While a cast session is connected, new playback must go to the
        // receiver: assigning the local player here would silently drop out
        // of cast (the session stays up, so SessionAvailabilityListener
        // never re-fires) — the phone would play the new video while the TV
        // keeps the old one. The live surface re-issues playback on every
        // URL flip (trailer -> live -> recording), which made this fatal
        // for live casting. The fresh local player stays idle as the
        // handback target for when the session ends.
        currentPlayer = if (castSessionAvailable && castPlayer != null) {
            castPlayer
        } else {
            localPlayer
        }
        playerView.player = currentPlayer
        playerView.keepScreenOn = true
        updateAdUiVisibility()
        playerStateListener?.onPlayerTypeChanged(
            currentPlayer!!,
            if (currentPlayer === castPlayer) PlayerType.CAST_PLAYER else PlayerType.DEFAULT_PLAYER,
        )

        // Prepare and play
        val mediaItem = mediaItemBuilder.build()
        this.mediaItem = mediaItem
        currentPlayer!!.setMediaItem(mediaItem)
        currentPlayer!!.prepare()

        // Check for saved position before starting playback
        checkForSavedPosition(video.id)
        currentVideoId?.let { videoId ->
            checkForSavedPosition(videoId)
        }

        // Start playback
        currentPlayer!!.playWhenReady = true

        if (speedConfig.rememberLastSpeed) {
            loadSavedSpeed()
        }

        if (resumePosition > 0) {
            currentPlayer!!.seekTo(resumePosition)
        }


        startAutoSavePosition()
        // Init seek thumbnails and metadata
        initSeekThumbnailPreview(video, playerSettings.seekPath)

        moments = video.moments.map {
            Moment(it.label, it.timestampSeconds?.seconds?.inWholeMilliseconds ?: 0)
        }

        chapters = video.chapters.map {
            Chapter(
                it.startSeconds?.seconds?.inWholeMilliseconds ?: 0,
                it.endSeconds?.seconds?.inWholeMilliseconds ?: 0,
                it.title
            )
        }

        if (playerSettings.showHeatmap) {
            this.retentionData = retentionData.map { (ms, pct) ->
                RetentionGraphEntry(ms, pct)
            }
        }
    }

    /**
     * Ends a load the library's DRM policy rules out on this device: the license server refuses
     * Widevine levels below `widevineMinClientSecurityLevel`, so starting playback would only end
     * in a raw DRM error. The previous video stops too, since the viewer asked for a new one.
     */
    private fun failUnsupportedSecurityLevel(playerSettings: PlayerSettings, deviceLevel: Int?) {
        stopAutoSavePosition()
        currentPlayer?.stop()
        stopCmcdStateTracking()
        currentPlayer?.clearMediaItems()
        mediaItem = null
        // Nothing of the previous video may linger on the time bar behind the error.
        seekThumbnail = null
        moments = emptyList()
        chapters = emptyList()
        retentionData = emptyList()

        val rawMessage = "Widevine L$deviceLevel is below the L${playerSettings.widevineMinClientSecurityLevel} " +
            "this library requires; the license server will not issue a license to this device"
        Log.w(TAG, rawMessage)
        val info = PlaybackFailureInfo(
            errorCode = PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
            errorCodeName = PlaybackException.getErrorCodeName(PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR),
            httpStatus = null,
            rawMessage = rawMessage,
            userMessage = context.getString(R.string.error_drm_security_level_unsupported),
        )
        playbackFailureInfoListener?.invoke(info)
        playerStateListener?.onPlayerError(info.userMessage)
    }

    override fun setResumePosition(position: Long) {
        resumePosition = position
    }

    override fun skipForward() {
        // An ad cannot be scrubbed; the skip button IMA draws is the only way past it.
        if (isPlayingAd()) return
        currentPlayer?.let {
            it.seekTo(it.currentPosition + SEEK_SKIP_MILLIS)
        }
    }

    override fun replay() {
        if (isPlayingAd()) return
        currentPlayer?.let {
            val current = it.currentPosition
            val target = if(current > SEEK_SKIP_MILLIS) {
                current - SEEK_SKIP_MILLIS
            } else {
                0
            }
            it.seekTo(target)
        }
    }

    private fun initSeekThumbnailPreview(video: Video, seekPath: String) {
        val thumbnailPreviewsList: MutableList<String> = mutableListOf()
        val numberOfPreviews = round(video.thumbnailCount.toFloat() / THUMBNAILS_PER_IMAGE).toInt()
        var i = 0
        do {
            thumbnailPreviewsList.add("$seekPath/_${i}.jpg")
            i++
        } while (i < numberOfPreviews)

        seekThumbnail = SeekThumbnail(
            seekThumbnailUrls = thumbnailPreviewsList,
            frameDurationPerThumbnail = ceil((video.lengthSeconds.toFloat() * 1000) / video.thumbnailCount.coerceAtLeast(1)).toInt(),
            totalThumbnailCount = video.thumbnailCount,
            thumbnailsPerImage = THUMBNAILS_PER_IMAGE,
        )
    }

    override fun setSpeed(speed: Float) {
        Log.d(TAG, "Setting speed to: $speed")
        // One call covers local and cast: media3's CastPlayer supports
        // COMMAND_SET_SPEED_AND_PITCH natively (it sends the standard
        // SET_PLAYBACK_RATE, clamped to the receiver's 0.5–2 range, and
        // mirrors the applied rate back into playbackParameters).
        currentPlayer?.setPlaybackSpeed(speed)
        // Keep the idle local player in sync while casting so playback
        // resumes at the same speed when the session ends.
        if (isCasting()) {
            localPlayer?.setPlaybackSpeed(speed)
        }

        if (speedConfig.rememberLastSpeed) {
            speedPreferences.saveLastSpeed(speed)
            Log.d(TAG, "Saved speed: $speed")
        }

        // Notify listener for UI updates
        playerStateListener?.onPlaybackSpeedChanged(speed)
    }

    override fun getSpeed(): Float {
        return currentPlayer?.playbackParameters?.speed ?: 1F
    }

    override fun getSubtitles(): Subtitles {
        return Subtitles(
            currentVideo?.captions?.map {
                SubtitleInfo(it.label.orEmpty(), it.languageCode.orEmpty())
            } ?: listOf(),
            if(subtitlesEnabled) {
                selectedSubtitle
            } else {
                null
            }
        )
    }

    override fun selectSubtitle(subtitleInfo: SubtitleInfo) {
        Log.d(TAG, "selectSubtitle: $subtitleInfo")
        subtitlesEnabled = subtitleInfo.language != ""

        val lang: String?
        if(subtitlesEnabled){
            selectedSubtitle = subtitleInfo
            lang = subtitleInfo.language
        } else {
            selectedSubtitle = null
            lang = null
        }

        selectSubtitleTrack(lang)
    }

    override fun setSubtitlesEnabled(enabled: Boolean) {
        subtitlesEnabled = enabled

        if(enabled) {
            if(selectedSubtitle != null) {
                selectSubtitle(selectedSubtitle!!)
            } else {
                val caption = currentVideo?.captions?.getOrNull(0)
                if (caption != null) {
                    selectedSubtitle = SubtitleInfo(caption.label.orEmpty(), caption.languageCode.orEmpty())
                    selectSubtitle(selectedSubtitle!!)
                }
            }
        } else {
            selectSubtitleTrack(null)
        }
    }

    override fun areSubtitlesEnabled(): Boolean {
        return subtitlesEnabled
    }

    override fun getVideoQualityOptions(): VideoQualityOptions? {
        // While casting, quality (ABR) is decided by the receiver — the
        // local track selector would silently do nothing, so don't offer
        // the menu at all.
        if (isCasting()) return null
        return getAvailableVideoQualityOptions()
    }

    override fun getAudioTrackOptions(): AudioTrackInfoOptions? {
        return getAvailableAudioTrackOptions()
    }

    override fun selectQuality(quality: VideoQuality) {
        Log.d(TAG, "selectQuality: $quality")
        // "Auto" is MAX x MAX, and any pick is bounded by what the DRM license allows here.
        val maxSize = drmMaxVideoSize
        val width = maxSize?.let { minOf(quality.width, it.first) } ?: quality.width
        val height = maxSize?.let { minOf(quality.height, it.second) } ?: quality.height
        trackSelector?.let {
            val params = it.buildUponParameters().setMaxVideoSize(width, height)
            it.setParameters(params)
        }
    }

    override fun selectAudioTrack(audioTrackInfo: AudioTrackInfo) {
        Log.d(TAG, "selectAudioTrack: $audioTrackInfo")
        preferredAudioTrack = audioTrackInfo

        // Always record the preference locally so playback continues in the
        // chosen language when a cast session ends.
        trackSelector?.let {
            val params = it.buildUponParameters().setPreferredAudioLanguage(audioTrackInfo.languageCode)
            it.setParameters(params)
        }

        if (isCasting()) {
            // The local track selector has no effect on the receiver; switch
            // the receiver track via the standard media command.
            CastTrackBridge.selectAudioTrack(audioTrackInfo.languageCode, audioTrackInfo.label)
        }
    }

    override fun getPlaybackSpeeds(): List<Float> {
        return speedConfig.allowedSpeeds
            ?: playerSettings?.playbackSpeeds
            ?: PlaybackSpeedManager.DEFAULT_SPEEDS
    }

    override fun release() {
        saveCurrentPosition()
        stopAutoSavePosition()
        currentPlayer?.stop()

        stopCmcdStateTracking()
        localPlayer?.release()
        localPlayer = null
        releaseAdsLoader()

        castPlayer?.release()
        castPlayer = null

        instance = null
    }

    override fun play() {
        val current = currentPlayer?.currentPosition ?: 0
        val duration = currentPlayer?.duration ?: 0
        // Only replay from the top when we actually know where the top is. An idle player reports
        // C.TIME_UNSET (a large negative), which any position compares "past" — that used to seek a
        // freshly errored player to 0 for no reason.
        //
        // Live playback reports C.TIME_UNSET too, so this deliberately changes it as well: pressing
        // play after a pause used to jump back to the start of the live window instead of resuming
        // where the viewer left off. Replaying a live edge from "the top" was never meaningful.
        if (!isPlayingAd() && duration != C.TIME_UNSET && current >= duration) {
            currentPlayer?.seekTo(0)
        }
        // An error leaves media3 in STATE_IDLE, where playWhenReady is remembered but never acted
        // on — play() alone is a silent no-op and the viewer's tap does nothing. Re-preparing is
        // what actually retries the source, so the network coming back (or the recording finally
        // being published) turns into playback again.
        currentPlayer?.let { player ->
            if (player.playbackState == Player.STATE_IDLE && player.playerError != null) {
                player.prepare()
            }
        }
        currentPlayer?.play()

        // Start auto-save when playing starts
        positionManager?.let {
            startAutoSavePosition()
        }
    }

    override fun pause(autoPaused: Boolean) {
        this.autoPaused = autoPaused

        // Save position on background thread, but get current position on main thread
        if (!isPlayingAd()) coroutineScope.launch {
            val position = getCurrentPosition() // Already on main thread
            val duration = getDuration() // Already on main thread

            // Save on background thread
            launch(Dispatchers.IO) {
                currentVideoId?.let { videoId ->
                    positionManager?.savePosition(videoId, position, duration)
                }
            }
        }

        stopAutoSavePosition()
        currentPlayer?.pause()
    }

    override fun stop() {
        saveCurrentPosition()
        stopAutoSavePosition()
        currentPlayer?.stop()
        // A stopped engine only plays again through playVideo, which opens a new session. Without
        // this, a view that went away left its session sending heartbeats until the next video.
        stopCmcdStateTracking()
    }

    override fun seekTo(positionMs: Long) {
        // The player itself, not the cached flag: this is exactly the check media3 makes.
        if (currentPlayer?.isPlayingAd == true) {
            Log.d(TAG, "seekTo($positionMs) held until the ad break ends")
            pendingContentSeekMs = positionMs
            return
        }
        currentPlayer?.seekTo(positionMs)
        // Save new position after seek
        coroutineScope.launch {
            delay(1000) // Wait a bit for seek to complete
            saveCurrentPosition()
        }
    }
    override fun setVolume(volume: Float) {
        currentPlayer?.volume = volume
    }

    override fun getVolume(): Float = currentPlayer?.volume ?: 0f

    override fun isMuted(): Boolean {
        return currentPlayer?.volume == 0F
    }

    override fun mute() {
        currentPlayer?.volume = 0F
        playerStateListener?.onMutedChanged(true)
    }

    override fun unmute() {
        currentPlayer?.volume = 1F
        playerStateListener?.onMutedChanged(false)
    }

    override fun isPlaying(): Boolean = currentPlayer?.isPlaying ?: false

    // Both report the video, never the ad playing over it: during an ad break media3's plain
    // position and duration describe the ad, and every caller here (resume saving, progress
    // listeners, the live surface's recovery) means the video.
    override fun getDuration(): Long =
        currentPlayer?.let { if (it.isPlayingAd) it.contentDuration else it.duration } ?: 0L

    override fun getCurrentPosition(): Long = currentPlayer?.contentPosition ?: 0L

    /** Whether an ad is on screen right now. Safe from any thread. */
    internal fun isPlayingAd(): Boolean = playingAd

    private fun buildAdsLoader(uiLanguage: String): ImaAdsLoader {
        val builder = ImaAdsLoader.Builder(context)
            .setAdEventListener { event ->
                when (event.type) {
                    // Fires several times a second and says nothing new.
                    AdEvent.AdEventType.AD_PROGRESS -> Unit
                    // IMA reports non-fatal problems (an ad in a pod that failed to load, say)
                    // as LOG events; the details are in the ad data.
                    AdEvent.AdEventType.LOG -> Log.w(TAG, "IMA ad log: ${event.adData}")
                    else -> Log.d(TAG, "IMA ad event: ${event.type}")
                }
            }
            .setAdErrorListener { event: AdErrorEvent ->
                // Content plays on without the failed ad; this is the only trace of why.
                Log.w(TAG, "IMA ad error: ${event.error.errorCode} ${event.error.message}")
            }
        // The ad UI ("Ad", "Skip ad") follows the player language set on the dashboard.
        if (uiLanguage.isNotBlank()) {
            builder.setImaSdkSettings(
                ImaSdkFactory.getInstance().createImaSdkSettings().apply { setLanguage(uiLanguage) }
            )
        }
        return builder.build()
    }

    /**
     * Moves the ad UI into [playerView]. Called whenever a view takes the engine (the fullscreen
     * view on the way in, the inline view on the way back) so the skip button follows the video.
     */
    internal fun attachAdUi(playerView: PlayerView) {
        val container = adUiContainer ?: return
        val overlay = playerView.adViewGroup
        if (container.parent === overlay) return
        (container.parent as? ViewGroup)?.removeView(container)
        overlay.addView(
            container,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        adUiHost = playerView
    }

    /**
     * Takes the ad UI out of [playerView] when that view lets go of the engine or leaves the
     * window, so a screen the viewer closed does not keep IMA's views. A no-op when the UI has
     * already moved on to another view.
     */
    internal fun detachAdUi(playerView: PlayerView) {
        val container = adUiContainer ?: return
        if (container.parent !== playerView.adViewGroup) return
        playerView.adViewGroup.removeView(container)
        adUiHost = null
    }

    /**
     * The receiver plays no client-side ads. Casting in the middle of one leaves IMA's UI paused on
     * the phone, with buttons that still take taps, so it is hidden until playback comes back.
     */
    private fun updateAdUiVisibility() {
        adUiContainer?.visibility = if (isCasting()) View.GONE else View.VISIBLE
    }

    private fun releaseAdsLoader() {
        adsLoader?.let {
            it.setPlayer(null)
            it.release()
        }
        adsLoader = null
        adUiContainer?.let { (it.parent as? ViewGroup)?.removeView(it) }
        adUiContainer = null
        adUiHost = null
        pendingContentSeekMs = null
        lastAdGroupIndex = C.INDEX_UNSET
        updatePlayingAd(false)
    }

    /** Follows [player] in and out of ad breaks. Runs after every batch of player events. */
    private fun syncAdPlayback(player: Player) {
        val nowPlayingAd = player.isPlayingAd
        if (nowPlayingAd) lastAdGroupIndex = player.currentAdGroupIndex
        val adBreakEnded = playingAd && !nowPlayingAd
        updatePlayingAd(nowPlayingAd)
        if (nowPlayingAd) return

        // A pre-roll on a live stream holds the content back by the length of the ad, which can
        // be more than the whole live window. Join the live edge, as the ad promised.
        if (adBreakEnded && pendingContentSeekMs == null && player.isCurrentMediaItemLive) {
            pendingContentSeekMs = C.TIME_UNSET
        }
        val target = pendingContentSeekMs ?: return
        // The ad break ends a moment before IMA marks it played. A seek in between finds the
        // break still due and media3 starts it over, so wait for the timeline update that closes
        // it; it arrives as another batch of events.
        if (isAdGroupStillDue(player, lastAdGroupIndex)) return
        pendingContentSeekMs = null
        if (target == C.TIME_UNSET) {
            Log.d(TAG, "Ad break over, joining the live edge")
            player.seekToDefaultPosition()
        } else {
            Log.d(TAG, "Ad break over, applying the held seek to ${target}ms")
            player.seekTo(target)
        }
    }

    private fun isAdGroupStillDue(player: Player, adGroupIndex: Int): Boolean {
        if (adGroupIndex == C.INDEX_UNSET) return false
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return false
        val period = timeline.getPeriod(player.currentPeriodIndex, Timeline.Period())
        return adGroupIndex < period.adGroupCount && !period.hasPlayedAdGroup(adGroupIndex)
    }

    private fun updatePlayingAd(nowPlayingAd: Boolean) {
        if (nowPlayingAd == playingAd) return
        playingAd = nowPlayingAd
        Log.d(TAG, if (nowPlayingAd) "Ad break started" else "Ad break ended")
        adPlaybackListener?.invoke(nowPlayingAd)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun switchCurrentPlayer(newPlayer: Player) {
        if (this.currentPlayer === newPlayer) {
            return
        }

        if(newPlayer === castPlayer) {
            playerStateListener?.onPlayerTypeChanged(newPlayer, PlayerType.CAST_PLAYER)
        } else {
            playerStateListener?.onPlayerTypeChanged(newPlayer, PlayerType.DEFAULT_PLAYER)
        }

        currentPlayer?.removeListener(playerListener)

        var newPlaybackPositionMs = C.TIME_UNSET
        var newPlayWhenReady = false
        val previousPlayer: Player? = currentPlayer

        if (previousPlayer != null) {
            val playbackState = previousPlayer.playbackState

            if (playbackState != Player.STATE_ENDED) {
                // Mid-ad, currentPosition is the ad's. The receiver plays no ads, so hand it the
                // spot in the video instead.
                newPlaybackPositionMs = previousPlayer.contentPosition
                newPlayWhenReady = previousPlayer.playWhenReady
            }

            previousPlayer.removeListener(playerListener)
            previousPlayer.stop()
            previousPlayer.clearMediaItems()
        }

        currentPlayer = newPlayer
        currentPlayer?.addListener(playerListener)
        updateAdUiVisibility()

        mediaItem?.let {
            newPlayer.setMediaItem(it, newPlaybackPositionMs)
        }

        newPlayer.playWhenReady = newPlayWhenReady
        newPlayer.prepare()
    }

    private fun getAvailableVideoQualityOptions(): VideoQualityOptions? {
        val trackGroups = currentPlayer?.currentTracks?.groups ?: return null

        val options = mutableSetOf<VideoQuality>() // Use Set to avoid duplicates

        trackGroups.forEach {
            for (trackIndex in 0 until it.length) {
                if (it.isTrackSupported(trackIndex)) {
                    val format = it.getTrackFormat(trackIndex)
                    // Renditions the DRM license won't cover on this device would only fail in
                    // the decoder, so they are not offered.
                    val allowed = drmMaxResolution
                        ?.let { max -> WidevinePolicy.fits(format.width, format.height, max) }
                        ?: true
                    if (allowed && (format.width != Format.NO_VALUE || format.height != Format.NO_VALUE)) {
                        options.add(VideoQuality(format.width, format.height))
                    }
                }
            }
        }

        // Default option (resolution selected automatically by player)
        var selectedOption = VideoQuality(Int.MAX_VALUE, Int.MAX_VALUE)

        val optionsList = options.sortedByDescending { it.width + it.height }.toMutableList()
        optionsList.add(0, selectedOption)

        trackSelector?.parameters?.let {
            if (it.maxVideoWidth != Int.MAX_VALUE && it.maxVideoHeight != Int.MAX_VALUE) {
                selectedOption = VideoQuality(it.maxVideoWidth, it.maxVideoHeight)
            }
        }

        return VideoQualityOptions(optionsList, selectedOption)
    }

    private fun getAvailableAudioTrackOptions(): AudioTrackInfoOptions? {
        val audioTracks: MutableList<AudioTrackInfo> = mutableListOf()
        var selectedTrack: AudioTrackInfo? = null
        val tracks: Tracks = currentPlayer?.currentTracks ?: return null
        for (trackGroup in tracks.groups) {
            if (trackGroup.type == C.TRACK_TYPE_AUDIO) {
                for (i in 0 until trackGroup.length) {
                    val format = trackGroup.getTrackFormat(i)
                    val isSelected = trackGroup.isTrackSelected(i)

                    val track = AudioTrackInfo(
                        index = i,
                        trackId = format.id,
                        label = format.label,
                        languageCode = format.language,
                    )

                    audioTracks.add(track)
                    if(isSelected) {
                        selectedTrack = track
                    }
                }
            }
        }

        return AudioTrackInfoOptions(audioTracks, selectedTrack)
    }

    private fun selectSubtitleTrack(lang: String?) {
        if (isCasting()) {
            // Track selection parameters don't reach the receiver; switch
            // (or clear) the receiver caption track directly.
            CastTrackBridge.selectTextTrack(lang)
        }
        // Apply to the local player too (even while casting) so the
        // selection carries over when the cast session ends.
        val targets = listOfNotNull(currentPlayer, localPlayer.takeIf { isCasting() })
        for (player in targets.distinct()) {
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .selectCaptionLanguage(lang)
                .build()
        }
    }
}