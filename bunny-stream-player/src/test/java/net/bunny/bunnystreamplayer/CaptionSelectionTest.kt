package net.bunny.bunnystreamplayer

import android.net.StubUri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import net.bunny.bunnystreamplayer.model.SubtitleInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionSelectionTest {

    private val english = SubtitleInfo("English", "en")
    private val polish = SubtitleInfo("Polski", "pl")
    private val german = SubtitleInfo("Deutsch", "de")

    // --- selectCaptionLanguage ---

    @Test
    fun `captions off ignores the DEFAULT flag so no caption shows by itself`() {
        val params = TrackSelectionParameters.Builder()
            .selectCaptionLanguage(null)
            .build()

        assertTrue(
            "DEFAULT must be ignored, or a DEFAULT-flagged caption turns on at start",
            params.ignoredTextSelectionFlags and C.SELECTION_FLAG_DEFAULT != 0,
        )
        assertTrue(params.preferredTextLanguages.isEmpty())
    }

    @Test
    fun `captions off keeps forced tracks playable`() {
        val params = TrackSelectionParameters.Builder()
            .selectCaptionLanguage(null)
            .build()

        assertEquals(0, params.ignoredTextSelectionFlags and C.SELECTION_FLAG_FORCED)
    }

    @Test
    fun `captions off drops a preferred language taken from the system caption settings`() {
        // DefaultTrackSelector(context) prefers the system caption language when captions are on
        // in the device's accessibility settings, which would turn that track on at start.
        val params = TrackSelectionParameters.Builder()
            .setPreferredTextLanguage("pl")
            .selectCaptionLanguage(null)
            .build()

        assertTrue(params.preferredTextLanguages.isEmpty())
    }

    @Test
    fun `a chosen language becomes the preferred text language`() {
        val params = TrackSelectionParameters.Builder()
            .selectCaptionLanguage("pl")
            .build()

        assertEquals(listOf("pl"), params.preferredTextLanguages)
        assertTrue(params.ignoredTextSelectionFlags and C.SELECTION_FLAG_DEFAULT != 0)
    }

    @Test
    fun `text overrides are cleared and other overrides kept`() {
        val text = TrackGroup(Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).build())
        val video = TrackGroup(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build())

        val params = TrackSelectionParameters.Builder()
            .addOverride(TrackSelectionOverride(text, 0))
            .addOverride(TrackSelectionOverride(video, 0))
            .selectCaptionLanguage("en")
            .build()

        assertEquals(setOf(video), params.overrides.keys)
    }

    @Test
    fun `the track selector's own settings survive`() {
        val params: DefaultTrackSelector.Parameters = DefaultTrackSelector.Parameters.DEFAULT.buildUpon()
            .setPreferredVideoMimeType(MimeTypes.VIDEO_H264)
            .selectCaptionLanguage(null)
            .build()

        assertEquals(listOf(MimeTypes.VIDEO_H264), params.preferredVideoMimeTypes)
        assertTrue(params.ignoredTextSelectionFlags and C.SELECTION_FLAG_DEFAULT != 0)
    }

    // --- initialCaption ---

    @Test
    fun `captions start off when they are off`() {
        assertNull(initialCaption(enabled = false, selected = null, captions = listOf(english, polish)))
    }

    @Test
    fun `a selection made while captions are off does not turn them on`() {
        assertNull(initialCaption(enabled = false, selected = polish, captions = listOf(english, polish)))
    }

    @Test
    fun `captions that are on keep their language in the next video`() {
        val nextPolish = SubtitleInfo("Polish", "pl")

        assertEquals(
            nextPolish,
            initialCaption(enabled = true, selected = polish, captions = listOf(english, nextPolish)),
        )
    }

    @Test
    fun `captions that are on fall back to the first track when the language is missing`() {
        assertEquals(english, initialCaption(enabled = true, selected = german, captions = listOf(english, polish)))
    }

    @Test
    fun `captions turned on with nothing chosen start with the first track`() {
        assertEquals(english, initialCaption(enabled = true, selected = null, captions = listOf(english, polish)))
    }

    @Test
    fun `a video without captions has none selected`() {
        assertNull(initialCaption(enabled = true, selected = polish, captions = emptyList()))
    }

    // --- sideloadedCaption ---

    @Test
    fun `sideloaded captions carry no selection flags`() {
        val caption = sideloadedCaption(StubUri("https://vz.example/v/captions/pl.vtt?ver=1"), "pl")

        assertEquals(0, caption.selectionFlags)
        assertEquals(MimeTypes.TEXT_VTT, caption.mimeType)
        assertEquals("pl", caption.language)
    }
}
