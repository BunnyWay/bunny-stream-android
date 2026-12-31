package net.bunny.bunnystreamplayer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionParameters
import net.bunny.bunnystreamplayer.model.SubtitleInfo

/**
 * Points media3's text-track selection at [language], or turns captions off when it is null.
 *
 * Every selection flag but FORCED is ignored, so a track flagged DEFAULT never switches captions on
 * by itself while the SDK reports them off. Forced tracks, the ones that translate foreign dialogue,
 * still play with captions off. A null [language] also drops the preferred language media3 takes
 * from the system caption settings, so captions stay off until the viewer picks a track.
 *
 * Used for the first selection of every video and for each change the viewer makes afterwards, so
 * what plays and what [DefaultBunnyPlayer.getSubtitles] reports always come from the same state.
 */
internal fun <B : TrackSelectionParameters.Builder> B.selectCaptionLanguage(language: String?): B = apply {
    clearOverridesOfType(C.TRACK_TYPE_TEXT)
    setIgnoredTextSelectionFlags(C.SELECTION_FLAG_FORCED.inv())
    setPreferredTextLanguage(language)
}

/**
 * The caption track a newly loaded video starts with, from the caption state the player holds.
 *
 * Captions turned off stay off. Captions turned on stay on: in the language already chosen when the
 * new video has it, else in the video's first caption track, as [DefaultBunnyPlayer.setSubtitlesEnabled]
 * does when nothing is chosen. Null when captions are off or the video has none.
 */
internal fun initialCaption(
    enabled: Boolean,
    selected: SubtitleInfo?,
    captions: List<SubtitleInfo>,
): SubtitleInfo? {
    if (!enabled) return null
    return captions.firstOrNull { it.language == selected?.language } ?: captions.firstOrNull()
}

/**
 * A sideloaded caption track. It carries no selection flags: whether captions show is the SDK's
 * caption state alone, applied through [selectCaptionLanguage].
 */
internal fun sideloadedCaption(uri: Uri, languageCode: String?): MediaItem.SubtitleConfiguration =
    MediaItem.SubtitleConfiguration.Builder(uri)
        .setMimeType(MimeTypes.TEXT_VTT)
        .setLanguage(languageCode)
        .build()
