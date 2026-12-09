package net.bunny.bunnystreamplayer.cmcd

import android.annotation.SuppressLint
import android.os.Handler
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener

/**
 * Feeds an [ExoPlayer]'s state into a [CmcdStateTracker]: collects the player facts after each batch
 * of player events, schedules the debounce flush on the player's thread, and reports the bitrate of
 * the video rendition the decoder switches to. All of it runs on the player's application thread,
 * which is what the tracker requires.
 *
 * Only the content is tracked: while an ad (an IMA pre-, mid- or post-roll) plays, the tracker keeps
 * the content's last state, the ad's renditions are not bitrate changes, and the content has not
 * started until its own playback advances.
 *
 * One observer per player: [attach] after building the player, [detach] before releasing it.
 */
@SuppressLint("UnsafeOptInUsageError")
internal class CmcdPlaybackObserver(
    private val player: ExoPlayer,
    private val tracker: CmcdStateTracker,
    private val clock: () -> Long = System::currentTimeMillis,
) : Player.Listener, AnalyticsListener {

    private val handler = Handler(player.applicationLooper)
    private val flush = Runnable { schedule(tracker.onTick(clock())) }

    /** Set by a seek, cleared once the player is no longer buffering for it. */
    private var seeking = false

    /** Whether the content's playhead has advanced once in this session; ads do not count. */
    private var hasStarted = false

    fun attach() {
        player.addListener(this)
        player.addAnalyticsListener(this)
        update()
    }

    fun detach() {
        handler.removeCallbacks(flush)
        player.removeListener(this)
        player.removeAnalyticsListener(this)
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) seeking = true
    }

    // Called after the individual callbacks of the same batch, so the flags above are current.
    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(*STATE_EVENTS)) update()
    }

    override fun onVideoInputFormatChanged(
        eventTime: AnalyticsListener.EventTime,
        format: Format,
        decoderReuseEvaluation: DecoderReuseEvaluation?,
    ) {
        if (eventTime.mediaPeriodId?.isAd == true) return
        val kbps = format.bitrate.takeIf { it != Format.NO_VALUE && it > 0 }?.let { it / BITS_PER_KILOBIT }
        tracker.onVideoBitrate(kbps, clock())
    }

    private fun update() {
        // A seek inside the buffer never leaves READY, so "seeking" only lasts while the player is
        // actually buffering for it.
        if (player.playbackState != Player.STATE_BUFFERING) seeking = false
        val facts = contentFacts(
            playWhenReady = player.playWhenReady,
            playbackState = player.playbackState,
            isPlaying = player.isPlaying,
            isPlayingAd = player.isPlayingAd,
            seeking = seeking,
            hasStarted = hasStarted,
            failed = player.playerError != null,
        ) ?: return
        hasStarted = facts.hasStarted
        schedule(tracker.onFacts(facts, clock()))
    }

    private fun schedule(delayMs: Long?) {
        handler.removeCallbacks(flush)
        if (delayMs != null) handler.postDelayed(flush, delayMs)
    }

    internal companion object {
        private const val BITS_PER_KILOBIT = 1_000L

        /**
         * The content's facts from the player's state, or null while an ad plays (unless the
         * player failed): the ad's playing, buffering and pausing are not the content's. The
         * content has started once it plays outside an ad; the returned [CmcdPlayerFacts.hasStarted]
         * carries that on. Checked here rather than on `onIsPlayingChanged`, which does not fire
         * again when a pre-roll hands over to the content without a pause.
         */
        fun contentFacts(
            playWhenReady: Boolean,
            playbackState: @Player.State Int,
            isPlaying: Boolean,
            isPlayingAd: Boolean,
            seeking: Boolean,
            hasStarted: Boolean,
            failed: Boolean,
        ): CmcdPlayerFacts? {
            if (isPlayingAd && !failed) return null
            return CmcdPlayerFacts(
                playWhenReady = playWhenReady,
                playbackState = when (playbackState) {
                    Player.STATE_BUFFERING -> CmcdPlayerFacts.Phase.BUFFERING
                    Player.STATE_READY -> CmcdPlayerFacts.Phase.READY
                    Player.STATE_ENDED -> CmcdPlayerFacts.Phase.ENDED
                    else -> CmcdPlayerFacts.Phase.IDLE
                },
                isPlaying = isPlaying,
                seeking = seeking,
                hasStarted = hasStarted || (isPlaying && !isPlayingAd),
                failed = failed,
            )
        }

        private val STATE_EVENTS = intArrayOf(
            Player.EVENT_PLAYBACK_STATE_CHANGED,
            Player.EVENT_PLAY_WHEN_READY_CHANGED,
            Player.EVENT_IS_PLAYING_CHANGED,
            Player.EVENT_POSITION_DISCONTINUITY,
            Player.EVENT_PLAYER_ERROR,
        )
    }
}
