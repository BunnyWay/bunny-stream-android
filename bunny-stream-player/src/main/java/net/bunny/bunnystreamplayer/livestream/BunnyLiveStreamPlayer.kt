package net.bunny.bunnystreamplayer.livestream

import android.content.res.Configuration
import android.util.Log
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ImageView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
// Use the lifecycle-package LocalLifecycleOwner — the one in compose.ui.platform was deprecated
// and removed in newer Compose UI versions in favor of this.
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import net.bunny.api.StreamApi
import net.bunny.api.BunnyCdn
import net.bunny.api.BunnyStreamApi
import net.bunny.api.livestream.domain.model.LiveStreamPlayData
import net.bunny.player.R
import net.bunny.bunnystreamplayer.PlaybackFailureInfo
import net.bunny.bunnystreamplayer.model.PlayerWatermark
import net.bunny.bunnystreamplayer.ads.liveAdTagForLoad
import net.bunny.bunnystreamplayer.ui.BunnyStreamPlayer
import kotlinx.coroutines.delay
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Public Compose entry point for live-stream playback. Mirrors Bunny's web player behaviour for
 * every non-running state (offline overlays, countdown, pre-stream trailer) and auto-connects to
 * the live source when polling reports the stream is running — the viewer never needs to
 * refresh.
 *
 * UI customization is **server-driven**, mirroring the iOS SDK: the accent colour, font family,
 * UI language, control set and compact mode all come from the live `/play` endpoint (the Bunny
 * dashboard's player settings). There is no client-side configuration object; SDK defaults apply
 * until play-data arrives or for any field the endpoint doesn't provide.
 *
 * The behaviour mirrors Bunny's web player; the state resolver in [resolveLiveStreamPlayerState]
 * codifies it. This composable is intentionally
 * thin: it observes [BunnyLiveStreamPlayerViewModel.state] and renders one of a handful of
 * branches with no decision logic of its own.
 *
 * @param libraryId the Bunny library id the stream lives in.
 * @param streamId  GUID of the live stream to play.
 * @param token     optional embed-view token for token-authenticated libraries.
 * @param expires   embed-view token expiration timestamp (epoch seconds).
 * @param modifier          Compose modifier for the root container.
 * @param controlsEnabled   whether the built-in transport controls are shown. Defaults to `true`.
 * @param watermark         optional client-side watermark overlay drawn over the video.
 * @param bunny             the SDK instance to play from. Leave it null to use the default instance
 *                          registered by [net.bunny.api.BunnyStreamApi.initialize]; pass one from
 *                          `BunnyStreamApi.create` when the app addresses more than one library.
 * @param viewModel           injected for testability; defaults to a lifecycle-scoped instance bound
 *                          to [bunny].
 */
@OptIn(UnstableApi::class)
@Composable
public fun BunnyLiveStreamPlayer(
    libraryId: Long,
    streamId: String,
    token: String? = null,
    expires: Long? = null,
    modifier: Modifier = Modifier,
    controlsEnabled: Boolean = true,
    watermark: PlayerWatermark? = null,
    onVideoSizeChanged: ((width: Int, height: Int) -> Unit)? = null,
    bunny: StreamApi? = null,
    viewModel: BunnyLiveStreamPlayerViewModel = viewModel(
        factory = BunnyLiveStreamPlayerViewModel.factory(bunny),
    ),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val terminalError by viewModel.terminalError.collectAsStateWithLifecycle()
    // Dashboard-configured player customization from the live /play endpoint (colour, font,
    // language, controls, compact). Null until the first successful play-data fetch.
    val playData by viewModel.playData.collectAsStateWithLifecycle()
    // Media loads that bypass the main player (the pre-stream trailer builds its own data
    // source) still report the configured instance's User-Agent, integrator suffix included.
    val mediaUserAgent = bunny?.config?.userAgent
        ?: BunnyStreamApi.getInstanceOrNull()?.config?.userAgent
    // One CMCD session for as long as this screen shows the stream, as on iOS: waiting, the live
    // edge, rebuilds after a failure and the recording all report this `sid`.
    val cmcdSessionId = remember(streamId) { UUID.randomUUID().toString() }
    // CMCD v2 event mode: a stream that has not started yet is reported as waiting, in the session
    // the player continues once it plays.
    CmcdWaitingEffect(
        streamId = streamId,
        sessionId = cmcdSessionId,
        waiting = state.isWaitingForLive(),
        config = bunny?.config?.cmcd ?: BunnyStreamApi.getInstanceOrNull()?.config?.cmcd,
        userAgent = mediaUserAgent,
        pullZoneId = playData?.pullZoneId,
        libraryId = libraryId,
    )
    // Bumped after a mid-live playback failure once the VM confirmed the stream is still live —
    // forces the surface to rebuild the player from the live edge even on an unchanged URL.
    val rebuildToken by viewModel.playerRebuildToken.collectAsStateWithLifecycle()

    // The view model owns no Context, so hand it the viewer copy for a recording that never
    // becomes playable — it raises the same panel a blocked stream gets.
    val unavailableMessage = stringResource(R.string.error_video_not_available)

    LaunchedEffect(libraryId, streamId) {
        Log.d(TAG_UI, "BunnyLiveStreamPlayer entered — libraryId=$libraryId streamId=$streamId")
        viewModel.unavailableMessage = unavailableMessage
        viewModel.start(libraryId, streamId, token, expires)
    }

    // Bridge the host activity/fragment's lifecycle into the VM so polling pauses when
    // backgrounded and fires an immediate poll on return, per the web spec.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.onForeground()
                Lifecycle.Event.ON_STOP -> viewModel.onBackground()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onBackground()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            // Clip every state to the player box. RESIZE_MODE_ZOOM enlarges the trailer's surface to
            // crop-fill the box, and without this the excess would paint outside the player (behind
            // the host's surrounding content). TextureView surfaces honour this clip.
            .clipToBounds()
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        when (val s = state) {
            LiveStreamPlayerState.Loading -> {
                Log.v(TAG_UI, "render: Loading")
                CircularProgressIndicator(color = Color.White)
            }

            is LiveStreamPlayerState.Offline -> {
                Log.d(TAG_UI, "render: Offline(${s.reason})")
                OfflineOverlay(
                    reason = s.reason,
                    posterUrl = s.posterUrl,
                    uiLanguage = playData?.uiLanguage,
                )
            }

            is LiveStreamPlayerState.Countdown -> {
                Log.d(TAG_UI, "render: Countdown(target=${s.targetEpochMs})")
                CountdownOverlay(
                    targetEpochMs = s.targetEpochMs,
                    title = s.title,
                    posterUrl = s.posterUrl,
                    trailerUrl = s.trailerUrl,
                    primaryColor = playData?.keyColor,
                    uiLanguage = playData?.uiLanguage,
                    userAgent = mediaUserAgent,
                    onTick = { viewModel.tickCountdown() },
                )
            }

            is LiveStreamPlayerState.Trailer -> {
                Log.d(TAG_UI, "render: Trailer")
                // Pre-stream trailer plays as a muted, chrome-less loop with a floating
                // mute toggle and a status pill — matching the web player and the iOS SDK
                // (the previous full-chrome, sound-on, non-looping player surprised viewers).
                TrailerLoop(
                    hlsUrl = s.hlsUrl,
                    uiLanguage = playData?.uiLanguage,
                    userAgent = mediaUserAgent,
                )
            }

            is LiveStreamPlayerState.LivePlay -> {
                Log.d(TAG_UI, "render: LivePlay")
                // The badge would sit on top of a pre-roll, over the ad's own UI.
                var playingAd by remember { mutableStateOf(false) }
                // A blocked stream (CDN 403) goes terminal while the state stays LivePlay. Keeping
                // the surface out of composition takes the engine's own banner down with it, and
                // a recreated Activity never asks the CDN again — the panel below is the only UI.
                if (terminalError == null) {
                    BunnyPlayerSurface(
                        libraryId = libraryId,
                        cmcdSessionId = cmcdSessionId,
                        streamId = streamId,
                        title = "",
                        hlsUrl = s.hlsUrl,
                        playData = playData,
                        dvrEnabled = s.dvrEnabled,
                        controlsEnabled = controlsEnabled,
                        watermark = watermark,
                        bunny = bunny,
                        rebuildToken = rebuildToken,
                        onPlaybackFailureInfo = { info -> viewModel.onPlaybackFailure(info) },
                        onPlaybackStarted = { viewModel.onPlaybackStarted() },
                        onVideoSizeChanged = onVideoSizeChanged,
                        onAdPlayingChanged = { playingAd = it },
                    )
                    if (!playingAd) {
                        LiveBadge(
                            primaryColor = playData?.keyColor,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(16.dp),
                        )
                    }
                }
            }

            is LiveStreamPlayerState.VodPlay -> {
                Log.d(TAG_UI, "render: VodPlay")
                // Same contract as LivePlay: a recording that turns out to be blocked or missing
                // leaves composition so the engine's own banner goes with it and the panel below
                // is the only UI, and the failures on the way there feed the VM's recovery loop —
                // the recording stalls on the very network drops the live edge does.
                if (terminalError == null) {
                    BunnyPlayerSurface(
                        libraryId = libraryId,
                        cmcdSessionId = cmcdSessionId,
                        streamId = "vod-${streamId}",
                        title = "",
                        hlsUrl = s.hlsUrl,
                        // The recording is served under the stream's own id; "vod-" only keys the
                        // surface (ads, resume position) apart from the live edge.
                        contentId = streamId,
                        playData = playData,
                        // The ended stream's recording is a fully seekable VOD — keep the timeline
                        // (dvrEnabled only describes the live time-shift capability).
                        isVodRecording = true,
                        controlsEnabled = controlsEnabled,
                        watermark = watermark,
                        bunny = bunny,
                        rebuildToken = rebuildToken,
                        onPlaybackFailureInfo = { info -> viewModel.onPlaybackFailure(info) },
                        onPlaybackStarted = { viewModel.onPlaybackStarted() },
                        onVideoSizeChanged = onVideoSizeChanged,
                    )
                }
            }
        }

        terminalError?.let { msg ->
            TerminalErrorPanel(message = msg)
        }
    }
}

// region — Offline / countdown overlays

@Composable
private fun OfflineOverlay(
    reason: LiveStreamPlayerState.OfflineReason,
    posterUrl: String? = null,
    uiLanguage: String? = null,
) {
    val messageRes = when (reason) {
        LiveStreamPlayerState.OfflineReason.NotActive -> R.string.live_status_not_active
        LiveStreamPlayerState.OfflineReason.Ended -> R.string.live_status_ended
        LiveStreamPlayerState.OfflineReason.Error -> R.string.live_status_error
    }
    val message = localizedString(messageRes, uiLanguage)
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // Stream thumbnail (when set) stays visible behind the status — e.g. before a live stream
        // starts — matching the web player's poster. A dark scrim keeps the message legible.
        if (!posterUrl.isNullOrBlank()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    ImageView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        scaleType = ImageView.ScaleType.CENTER_CROP
                    }
                },
                update = { imageView ->
                    // Referer for the CDN's block-direct-url (hotlink) protection — see the main
                    // player's data source and PreviewLoader.
                    val glideUrl = GlideUrl(posterUrl) {
                        mapOf("Referer" to BunnyCdn.REFERER)
                    }
                    // A poster the CDN refuses to serve falls back to a neutral placeholder, silently.
                    Glide.with(imageView)
                        .load(glideUrl)
                        .error(R.drawable.bunny_thumbnail_placeholder)
                        .into(imageView)
                },
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f)),
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(24.dp),
        ) {
            Text(
                text = message,
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Countdown to [targetEpochMs]. Rendered to mirror Bunny's web player for a Scheduled stream: the
 * stream's [posterUrl] thumbnail blurred behind a dark scrim, with "{title} will start in" above a
 * large `D days HH:MM:SS` timer (matching the web copy and format exactly).
 *
 * Calls [onTick] every second so the ViewModel can re-resolve the display state when the target
 * time passes (the spec says transition to playback is driven by the poll, not the timer — but we
 * still want "Starting soon…" to render when the timer hits zero before the next poll).
 */
@Composable
private fun CountdownOverlay(
    targetEpochMs: Long,
    title: String,
    posterUrl: String?,
    trailerUrl: String?,
    primaryColor: Int? = null,
    uiLanguage: String? = null,
    userAgent: String? = null,
    onTick: () -> Unit,
) {
    // [mutableLongStateOf] returns a primitive-specialized state whose `by`-delegate operator
    // isn't available without an explicit setValue import that older Compose runtimes don't ship.
    // Holding the state directly and reading `.longValue` sidesteps the delegate entirely.
    val remainingState = remember(targetEpochMs) {
        mutableLongStateOf((targetEpochMs - System.currentTimeMillis()).coerceAtLeast(0L))
    }
    val remainingMs = remainingState.longValue
    LaunchedEffect(targetEpochMs) {
        while (true) {
            delay(1_000L)
            val r = (targetEpochMs - System.currentTimeMillis()).coerceAtLeast(0L)
            remainingState.longValue = r
            onTick()
            if (r == 0L) break
        }
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // Background, in web-player priority order:
        //   1. the pre-stream trailer, looped and muted, when one is configured + resolved;
        //   2. otherwise the stream's thumbnail, blurred (blur renders on API 31+; older devices
        //      show the un-blurred poster behind the scrim, which still reads well).
        when {
            !trailerUrl.isNullOrBlank() -> TrailerBackground(hlsUrl = trailerUrl, userAgent = userAgent)

            !posterUrl.isNullOrBlank() -> AndroidView(
                modifier = Modifier
                    .fillMaxSize()
                    .blur(24.dp),
                factory = { ctx ->
                    ImageView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        scaleType = ImageView.ScaleType.CENTER_CROP
                    }
                },
                update = { imageView ->
                    // Referer for the CDN's block-direct-url (hotlink) protection — see the main
                    // player's data source and PreviewLoader.
                    val glideUrl = GlideUrl(posterUrl) {
                        mapOf("Referer" to BunnyCdn.REFERER)
                    }
                    // A poster the CDN refuses to serve falls back to a neutral placeholder, silently.
                    Glide.with(imageView)
                        .load(glideUrl)
                        .error(R.drawable.bunny_thumbnail_placeholder)
                        .into(imageView)
                },
            )
        }

        // Dark scrim over the poster so the countdown text stays legible — matches the web player.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f)),
        )

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(24.dp),
        ) {
            val headline = if (title.isNotBlank()) {
                localizedString(R.string.live_label_will_start_in, uiLanguage, title)
            } else {
                localizedString(R.string.live_label_will_start_in_generic, uiLanguage)
            }
            // Tint the timer with the dashboard's primary colour (web-player parity); fall back to
            // white when no colour is set (a fully-transparent key colour means "unset").
            val timerColor = primaryColor
                ?.let { Color(it) }
                ?.takeIf { it.alpha > 0f }
                ?: Color.White
            Text(
                text = headline,
                color = Color.White,
                fontSize = 18.sp,
                textAlign = TextAlign.Center,
            )
            Text(
                text = if (remainingMs > 0) {
                    formatCountdown(
                        remainingMs,
                        localizedString(R.string.live_countdown_with_days, uiLanguage),
                    )
                } else {
                    localizedString(R.string.live_label_starting_soon, uiLanguage)
                },
                color = timerColor,
                fontWeight = FontWeight.Bold,
                fontSize = 40.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Formats remaining time the way the web player does: `D days HH:MM:SS` once there's a day or more
 * left (the word "days" stays plural to match the web copy verbatim), otherwise `HH:MM:SS`.
 */
private fun formatCountdown(ms: Long, withDaysPattern: String): String {
    val totalSeconds = TimeUnit.MILLISECONDS.toSeconds(ms)
    val days = totalSeconds / (24 * 3600)
    val hours = (totalSeconds % (24 * 3600)) / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (days > 0) {
        withDaysPattern.format(days, hours, minutes, seconds)
    } else {
        "%02d:%02d:%02d".format(hours, minutes, seconds)
    }
}

/**
 * Loops the pre-stream trailer [hlsUrl] as a silent, controlless background behind the countdown,
 * matching the web player. Uses a dedicated lightweight [ExoPlayer] (not the full
 * [BunnyStreamPlayer] chrome) so there are no playback controls competing with the timer; it's
 * muted (unless [muted] is flipped by the caller), set to repeat, and centre-cropped to fill. The
 * player is created/released with the composition and re-created when [hlsUrl] changes.
 *
 * The [PlayerView] is inflated from [R.layout.view_trailer_background] so it uses a **TextureView**
 * surface. RESIZE_MODE_ZOOM enlarges the surface to crop-fill the portrait trailer into the
 * landscape box; a SurfaceView's separate hardware layer would bleed past the box (showing behind
 * the metadata cards), whereas a TextureView composites in-hierarchy and clips to its bounds.
 * `surface_type` can only be set via the XML attribute, hence the layout.
 */
@OptIn(UnstableApi::class)
@Composable
private fun TrailerBackground(hlsUrl: String, muted: Boolean = true, userAgent: String? = null) {
    val context = LocalContext.current
    val exoPlayer = remember(hlsUrl) {
        // Send the CDN Referer so the trailer keeps loading when the library has "Block direct url
        // file access" on (referer-based hotlink protection) — mirrors the main player's data
        // source — and the configured instance's User-Agent so trailer media requests carry the
        // same integrator identification as every other player media request.
        val mediaSourceFactory = DefaultMediaSourceFactory(context).setDataSourceFactory(
            DefaultHttpDataSource.Factory()
                .setUserAgent(userAgent ?: Util.getUserAgent(context, "BunnyStreamPlayer"))
                .setDefaultRequestProperties(mapOf("Referer" to BunnyCdn.REFERER)),
        )
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .build().apply {
                setMediaItem(MediaItem.fromUri(hlsUrl))
                repeatMode = Player.REPEAT_MODE_ALL
                volume = 0f
                playWhenReady = true
                prepare()
            }
    }
    LaunchedEffect(exoPlayer, muted) {
        exoPlayer.volume = if (muted) 0f else 1f
    }
    DisposableEffect(hlsUrl) {
        onDispose { exoPlayer.release() }
    }
    AndroidView(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds(),
        factory = { ctx ->
            (LayoutInflater.from(ctx)
                .inflate(R.layout.view_trailer_background, null) as PlayerView).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                player = exoPlayer
            }
        },
    )
}

/**
 * The pre-stream trailer experience for the [LiveStreamPlayerState.Trailer] state: a muted,
 * chrome-less loop with a floating mute toggle (bottom-right) and a status pill explaining the
 * stream hasn't started (bottom-center) — mirroring the web player and the iOS SDK's
 * `LoopingTrailerView`. The countdown state renders its own trailer background instead.
 */
@Composable
private fun TrailerLoop(hlsUrl: String, uiLanguage: String?, userAgent: String? = null) {
    val mutedState = remember { mutableStateOf(true) }
    Box(modifier = Modifier.fillMaxSize()) {
        TrailerBackground(hlsUrl = hlsUrl, muted = mutedState.value, userAgent = userAgent)

        Text(
            text = localizedString(R.string.live_status_not_active, uiLanguage),
            color = Color.White,
            fontSize = 14.sp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 40.dp)
                .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(50))
                .padding(horizontal = 14.dp, vertical = 8.dp),
        )

        IconButton(
            onClick = { mutedState.value = !mutedState.value },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .background(Color.Black.copy(alpha = 0.45f), CircleShape),
        ) {
            Icon(
                painter = painterResource(
                    if (mutedState.value) R.drawable.ic_volume_off_24dp else R.drawable.ic_volume_on_24dp,
                ),
                contentDescription = stringResource(
                    if (mutedState.value) R.string.live_cd_trailer_unmute
                    else R.string.live_cd_trailer_mute,
                ),
                tint = Color.White,
            )
        }
    }
}

// endregion

// region — Bunny player surface (matches VOD look)

/**
 * Hosts the SDK's [BunnyStreamPlayer] view (the FrameLayout the VOD path already uses), driven
 * by [BunnyStreamPlayer.playLiveUrl] with the pre-resolved HLS URL. Using the same view —
 * including its custom controller layout, time-bar widget, and auto-contrast progress text —
 * is what makes live look identical to VOD; we deliberately do not use a stock Media3
 * `PlayerView` here.
 *
 * The view is keyed by [hlsUrl] so a transition (Trailer → Live, Live → VOD recording, or a
 * URL refresh) tears down the previous player instance and rebuilds against the new URL,
 * matching what the engine expects.
 *
 * [onPlaybackFailureInfo] is the engine's structured failure report (it fires before
 * [onPlaybackError]); [onPlaybackStarted] is its counterpart for the happy path — it fires whenever
 * playback actually runs, which is what tells the view model a recovery worked.
 */
@OptIn(UnstableApi::class)
@Composable
private fun BunnyPlayerSurface(
    libraryId: Long,
    streamId: String,
    title: String,
    hlsUrl: String,
    contentId: String = streamId,
    playData: LiveStreamPlayData? = null,
    dvrEnabled: Boolean = false,
    isVodRecording: Boolean = false,
    controlsEnabled: Boolean = true,
    watermark: PlayerWatermark? = null,
    bunny: StreamApi? = null,
    rebuildToken: Int = 0,
    onPlaybackError: ((message: String) -> Unit)? = null,
    onPlaybackFailureInfo: ((PlaybackFailureInfo) -> Unit)? = null,
    onPlaybackStarted: (() -> Unit)? = null,
    onVideoSizeChanged: ((width: Int, height: Int) -> Unit)? = null,
    onAdPlayingChanged: ((isPlayingAd: Boolean) -> Unit)? = null,
    cmcdSessionId: String? = null,
) {
    // [AndroidView.update] runs on every recomposition, but `playLiveUrl` tears down the engine
    // and rebuilds — calling it on a no-op recompose would interrupt playback. Track the last
    // URL + play-data + rebuild token we asked the view to load and only re-issue when one of
    // them actually changes (LiveStreamPlayData is a data class, so an unchanged re-fetch
    // compares equal; the token forces a rebuild after a playback failure on the same URL).
    val lastUrlState = remember { mutableStateOf<String?>(null) }
    val lastPlayDataState = remember { mutableStateOf<LiveStreamPlayData?>(null) }
    val lastRebuildTokenState = remember { mutableStateOf(0) }
    // Whether the load already running is the ended stream's recording — the only case where the
    // engine's position means anything to the next load.
    val lastIsVodRecordingState = remember { mutableStateOf(false) }
    val lastControlsEnabledState = remember { mutableStateOf(controlsEnabled) }
    val lastWatermarkState = remember { mutableStateOf(watermark) }
    // Ads go out once per content: the live edge and the recording are separate surfaces with
    // their own stream ids. A load only counts once playback actually starts with the tag on it:
    // until the view is attached a load is queued, and a quicker follow-up (the play data landing
    // a moment later) replaces it before it ever ran.
    val adsLoadedForState = remember { mutableStateOf<String?>(null) }
    val adsPendingForState = remember { mutableStateOf<String?>(null) }
    fun adTagForLoad(): String? =
        liveAdTagForLoad(streamId, playData?.vastTagUrl, adsLoadedForState.value)
            .also { adsPendingForState.value = if (it != null) streamId else null }
    // Only the `true` edge counts as "playback started". Attaching a state listener replays the
    // engine's current isPlaying(), which is false on an idle or errored player, so a rebuild
    // after a failure can't fake a success the VM would act on.
    val onPlayingChanged: (Boolean) -> Unit = { playing ->
        if (playing) {
            adsPendingForState.value?.let { adsLoadedForState.value = it }
            adsPendingForState.value = null
            onPlaybackStarted?.invoke()
        }
    }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            Log.i(TAG_PLAYER, "factory: building BunnyStreamPlayer for ${hlsUrl.take(60)}")
            BunnyStreamPlayer(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                this.controlsEnabled = controlsEnabled
                this.watermark = watermark
                // Bind the view to the same instance the ViewModel polls through, so the play
                // path (license host, media-request User-Agent) reports against the configured
                // instance rather than always the process-default one.
                this.bunny = bunny
                this.onVideoSizeChanged = onVideoSizeChanged
                this.onAdPlayingChanged = onAdPlayingChanged
                this.onPlaybackError = onPlaybackError?.let { cb -> { message -> cb(message) } }
                this.onPlaybackFailureInfo = onPlaybackFailureInfo?.let { cb -> { info -> cb(info) } }
                // Only the `true` edge counts as "playback started". Attaching a state listener
                // replays the engine's current isPlaying(), which is false on an idle or errored
                // player — so a rebuild after a failure can't fake a success the VM would act on.
                this.onPlayingChanged = onPlayingChanged
                this.cmcdSessionId = cmcdSessionId
                // BunnyStreamPlayer queues the play call until it's attached to the window; safe
                // to invoke from factory.
                playLiveUrl(
                    libraryId = libraryId,
                    streamId = streamId,
                    videoTitle = title,
                    hlsUrl = hlsUrl,
                    playData = playData,
                    dvrEnabled = dvrEnabled,
                    isVodRecording = isVodRecording,
                    vastTagUrl = adTagForLoad(),
                    contentId = contentId,
                )
                lastUrlState.value = hlsUrl
                lastPlayDataState.value = playData
                lastRebuildTokenState.value = rebuildToken
                lastIsVodRecordingState.value = isVodRecording
                lastControlsEnabledState.value = controlsEnabled
                lastWatermarkState.value = watermark
            }
        },
        update = { view ->
            view.bunny = bunny
            view.onVideoSizeChanged = onVideoSizeChanged
            view.onAdPlayingChanged = onAdPlayingChanged
            view.onPlaybackError = onPlaybackError?.let { cb -> { message -> cb(message) } }
            view.onPlaybackFailureInfo = onPlaybackFailureInfo?.let { cb -> { info -> cb(info) } }
            view.onPlayingChanged = onPlayingChanged
            view.cmcdSessionId = cmcdSessionId

            if (lastControlsEnabledState.value != controlsEnabled) {
                view.controlsEnabled = controlsEnabled
                lastControlsEnabledState.value = controlsEnabled
            }
            if (lastWatermarkState.value != watermark) {
                view.watermark = watermark
                lastWatermarkState.value = watermark
            }

            if (lastUrlState.value == hlsUrl &&
                lastPlayDataState.value == playData &&
                lastRebuildTokenState.value == rebuildToken
            ) {
                return@AndroidView
            }
            // URL flipped (Trailer → Live, Live → VOD recording, or a URL refresh from play-data
            // because the stream's status changed), the server customization changed, or a
            // playback-failure recovery requested a rebuild. Re-issue so the new source /
            // customization takes effect.
            // Read the engine before the rebuild tears it down: after a playback failure it sits
            // idle but still reports the position of the frame the viewer is looking at, and a
            // rebuild that ignored it would drop them back at 00:00 of the recording. Only when
            // both loads are that recording — the live edge has no position worth restoring, and
            // in the LivePlay → VOD hand-off the position belongs to the live window, not to the
            // recording's timeline.
            val startPositionMs = if (isVodRecording && lastIsVodRecordingState.value) {
                resumePositionAfterRebuild(view.getCurrentPosition(), view.getDuration())
            } else {
                null
            }
            Log.d(
                TAG_PLAYER,
                "update: switching BunnyStreamPlayer to ${hlsUrl.take(60)} " +
                    "startPositionMs=$startPositionMs",
            )
            view.playLiveUrl(
                libraryId = libraryId,
                streamId = streamId,
                videoTitle = title,
                hlsUrl = hlsUrl,
                playData = playData,
                dvrEnabled = dvrEnabled,
                isVodRecording = isVodRecording,
                startPositionMs = startPositionMs,
                vastTagUrl = adTagForLoad(),
                contentId = contentId,
            )
            lastUrlState.value = hlsUrl
            lastPlayDataState.value = playData
            lastRebuildTokenState.value = rebuildToken
            lastIsVodRecordingState.value = isVodRecording
            lastControlsEnabledState.value = controlsEnabled
            lastWatermarkState.value = watermark
        },
    )
}

// endregion

// region — Localization helper

/**
 * Resolves [resId] in the [lang] locale (ISO-639) so the overlay copy honours the dashboard's
 * `uiLanguage` from the live `/play` customization, mirroring the transport bar's `I18n`. When
 * [lang] is null/blank we use the device locale; an unsupported language gracefully falls back to
 * the default resource.
 */
@Composable
private fun localizedString(resId: Int, lang: String?, vararg formatArgs: Any): String {
    val context = LocalContext.current
    return remember(resId, lang, formatArgs.toList()) {
        val base = if (lang.isNullOrBlank()) {
            context
        } else {
            val cfg = Configuration(context.resources.configuration).apply { setLocale(Locale(lang)) }
            context.createConfigurationContext(cfg)
        }
        if (formatArgs.isEmpty()) base.getString(resId) else base.getString(resId, *formatArgs)
    }
}

// endregion

// region — Badges + terminal error panel

@Composable
private fun LiveBadge(
    modifier: Modifier = Modifier,
    primaryColor: Int? = null,
) {
    val pulse = rememberInfiniteTransition(label = "live-badge-pulse")
    val dotAlpha by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "live-badge-pulse-alpha",
    )
    // Default to the live red; honour the configured primary colour when provided.
    val dotColor = primaryColor
        ?.let { Color(it) }
        ?.takeIf { it.alpha > 0f }
        ?: Color(0xFFE53935)

    val liveBadgeDescription = stringResource(R.string.live_cd_badge)
    Row(
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .semantics { contentDescription = liveBadgeDescription },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(dotColor.copy(alpha = dotAlpha), CircleShape),
        )
        Text(
            text = stringResource(R.string.label_live_badge),
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.sp),
        )
    }
}

@Composable
private fun TerminalErrorPanel(message: String) {
    Surface(
        modifier = Modifier.padding(24.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.live_error_load_failed),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(message, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

// endregion

private const val TAG_UI = "BunnyLive/UI"
private const val TAG_PLAYER = "BunnyLive/Player"
