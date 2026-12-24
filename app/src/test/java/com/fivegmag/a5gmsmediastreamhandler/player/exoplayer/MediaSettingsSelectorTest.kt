package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMediaTypes
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * mediaSettings[] of the configuration and settings API (TS 26.512 V19.3.0 table 13.2.4-1): "Sets the selected Adaptation Set based on the available
 * Adaptation Sets for each media type."
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class MediaSettingsSelectorTest {
    private val player = mockk<ExoPlayer>(relaxed = true)
    private var parameters = TrackSelectionParameters.Builder(RuntimeEnvironment.getApplication()).build()
    private var tracks = Tracks.EMPTY
    private val selector = MediaSettingsSelector(player)

    init {
        every { player.currentTracks } answers { tracks }
        every { player.trackSelectionParameters } answers { parameters }
        every { player.setTrackSelectionParameters(any()) } answers { parameters = firstArg() }
    }

    private fun group(id: String, mimeType: String, language: String? = null) = Tracks.Group(
        TrackGroup(id, Format.Builder().setSampleMimeType(mimeType).setLanguage(language).setAverageBitrate(100_000).build(), Format.Builder().setSampleMimeType(mimeType).setLanguage(language).setAverageBitrate(200_000).build()),
        false, intArrayOf(C.FORMAT_HANDLED, C.FORMAT_HANDLED), booleanArrayOf(true, false)
    )

    private fun overriddenIds() = parameters.overrides.keys.map { it.id }.sorted()

    // The application selects the Adaptation Set of a media type among the available ones
    @Test
    fun case_1e5a7abb6cd1_theAdaptationSetOfAMediaTypeThatTheApplicationSelectsIsPlayed() {
        tracks = Tracks(listOf(group("1", MimeTypes.AUDIO_AAC, "en"), group("2", MimeTypes.AUDIO_AAC, "fr"), group("3", MimeTypes.VIDEO_H264)))
        selector.select(listOf(MediaSettingSelection(MediaPlayerMediaTypes.AUDIO, "2")))
        assertEquals(listOf("2"), overriddenIds())
        // all the Representations of the Adaptation Set stay selectable, the player adapts between them
        assertEquals(listOf(0, 1), parameters.overrides.values.single().trackIndices)
        selector.select(listOf(MediaSettingSelection(MediaPlayerMediaTypes.AUDIO, "1"), MediaSettingSelection(MediaPlayerMediaTypes.VIDEO, "3")))
        assertEquals(listOf("1", "3"), overriddenIds())
    }

    // An Adaptation Set that is not available is not selected; the player keeps its own selection
    @Test
    fun case_1e5a7abb6cd1_anAdaptationSetThatIsNotAvailableOrOfAnotherMediaTypeIsNotSelected() {
        tracks = Tracks(listOf(group("1", MimeTypes.AUDIO_AAC), group("3", MimeTypes.VIDEO_H264)))
        selector.select(listOf(MediaSettingSelection(MediaPlayerMediaTypes.AUDIO, "9"), MediaSettingSelection(MediaPlayerMediaTypes.AUDIO, "3")))
        assertTrue(overriddenIds().isEmpty())
    }

    // The tracks are known after the media is attached: the selection waits for them, and holds for the next media that has the Adaptation Set
    @Test
    fun case_1e5a7abb6cd1_aSelectionBeforeTheMediaIsKnownIsAppliedWhenItsTracksAre() {
        selector.select(listOf(MediaSettingSelection(MediaPlayerMediaTypes.AUDIO, "2")))
        assertTrue(overriddenIds().isEmpty())
        tracks = Tracks(listOf(group("1", MimeTypes.AUDIO_AAC), group("2", MimeTypes.AUDIO_AAC)))
        selector.onTracksChanged(tracks)
        assertEquals(listOf("2"), overriddenIds())
        verify(exactly = 1) { player.setTrackSelectionParameters(any()) }
        selector.onTracksChanged(tracks)
        verify(exactly = 1) { player.setTrackSelectionParameters(any()) }
    }

    // An empty list gives the selection back to the player
    @Test
    fun case_1e5a7abb6cd1_anEmptySelectionRemovesWhatWasSelected() {
        tracks = Tracks(listOf(group("1", MimeTypes.AUDIO_AAC), group("2", MimeTypes.AUDIO_AAC)))
        selector.select(listOf(MediaSettingSelection(MediaPlayerMediaTypes.AUDIO, "2")))
        selector.select(emptyList())
        assertTrue(overriddenIds().isEmpty())
    }

    // The application reaches it through the Media Session Handler adapter of the Media Stream Handler
    @Test
    fun case_0d5ff4da6c71_theAdapterOfTheMediaPlayerHasTheMediaSettings() {
        val adapter = ExoPlayerAdapter()
        adapter.initialize(mockk<androidx.media3.ui.PlayerView>(relaxed = true), RuntimeEnvironment.getApplication())
        try {
            adapter.setMediaSettings(listOf(MediaSettingSelection(MediaPlayerMediaTypes.AUDIO, "2")))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            val selector = adapter.javaClass.getDeclaredField("mediaSettingsSelector").also { it.isAccessible = true }.get(adapter) as MediaSettingsSelector
            assertEquals(listOf(MediaSettingSelection(MediaPlayerMediaTypes.AUDIO, "2")), selector.selected())
        } finally {
            adapter.destroy()
        }
    }
}
