package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmscommonlibrary.helpers.StatusInformation
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The status information bufferLength of the Media Player for one media type (TS 26.512 V19.3.0 table 13.2.6-1): the buffer length of the media type
 * in seconds; with no type the minimum of the buffer lengths of video, audio and subtitle; NaN for an invalid type or a type that the presentation
 * does not contain
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class MediaBufferLengthsTest {
    private val player = mockk<ExoPlayer>(relaxed = true)
    private val adapter = ExoPlayerAdapter().also {
        it.javaClass.getDeclaredField("playerInstance").apply { isAccessible = true }.set(it, player)
    }

    private fun group(id: String, mimeType: String, selected: Boolean = true): Tracks.Group {
        val format = Format.Builder().setId("r-$id").setSampleMimeType(mimeType).build()
        return Tracks.Group(TrackGroup(id, format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(selected))
    }

    private fun present(vararg groups: Tracks.Group, totalBufferedMs: Long) {
        every { player.currentTracks } returns Tracks(groups.toList())
        every { player.totalBufferedDuration } returns totalBufferedMs
    }

    private fun loaded(type: Int, endMs: Long) = adapter.mediaBufferLengths.record(C.DATA_TYPE_MEDIA, type, endMs)

    private fun bufferLength(type: String?) = adapter.getStatusInformation(StatusInformation.BUFFER_LENGTH, type) as Double

    // "Current length of the buffer for a given media type, in seconds.": the media type that has loaded further than the one that limits the player
    // has a longer buffer by the difference of the ends of what they loaded
    @Test
    fun case_458dd4e5cc8e_theBufferLengthOfAMediaTypeIsItsOwn() {
        present(group("1", MimeTypes.VIDEO_H264), group("2", MimeTypes.AUDIO_AAC), totalBufferedMs = 10_000L)
        loaded(C.TRACK_TYPE_VIDEO, 40_000L)
        loaded(C.TRACK_TYPE_AUDIO, 30_000L)
        assertEquals(20.0, bufferLength("video"), 0.0)
        assertEquals(10.0, bufferLength("audio"), 0.0)
    }

    // "If no type is passed in, then the minimum of video, audio and subtitle buffer length is returned."
    @Test
    fun case_458dd4e5cc8e_withoutATypeTheMinimumIsGiven() {
        present(group("1", MimeTypes.VIDEO_H264), group("2", MimeTypes.AUDIO_AAC), totalBufferedMs = 10_000L)
        loaded(C.TRACK_TYPE_VIDEO, 40_000L)
        loaded(C.TRACK_TYPE_AUDIO, 30_000L)
        assertEquals(10.0, bufferLength(null), 0.0)
        assertEquals(10.0, adapter.getStatusInformation(StatusInformation.BUFFER_LENGTH) as Double, 0.0)
    }

    // "NaN is returned if an invalid type is requested, the presentation does not contain that type, ..."
    @Test
    fun case_458dd4e5cc8e_anInvalidTypeOrATypeTheMediaDoesNotHaveIsNaN() {
        present(group("1", MimeTypes.VIDEO_H264), group("2", MimeTypes.AUDIO_AAC), totalBufferedMs = 10_000L)
        loaded(C.TRACK_TYPE_VIDEO, 40_000L)
        assertTrue(bufferLength("subtitle").isNaN())
        assertTrue(bufferLength("image").isNaN())
        assertTrue(bufferLength("all").isNaN())
        assertEquals(10.0, bufferLength("audio"), 0.0)
    }

    // a presentation with a text track: the subtitles are loaded as a whole, so their buffer is long
    @Test
    fun case_458dd4e5cc8e_theSubtitleOfAWholePresentationIsLoadedAtOnce() {
        present(group("1", MimeTypes.VIDEO_H264), group("2", MimeTypes.TEXT_VTT), totalBufferedMs = 6_000L)
        loaded(C.TRACK_TYPE_VIDEO, 16_000L)
        loaded(C.TRACK_TYPE_TEXT, 600_000L)
        assertEquals(6.0, bufferLength("video"), 0.0)
        assertEquals(590.0, bufferLength("subtitle"), 0.0)
    }

    // nothing is loaded for the type yet, or the player cannot tell: no more than what the player buffers can be said
    @Test
    fun case_458dd4e5cc8e_aTypeThatHasLoadedNothingHasTheBufferLengthOfThePlayer() {
        present(group("1", MimeTypes.VIDEO_H264), group("2", MimeTypes.AUDIO_AAC), totalBufferedMs = 3_000L)
        assertEquals(3.0, bufferLength("video"), 0.0)
        loaded(C.TRACK_TYPE_VIDEO, 9_000L)
        assertEquals(3.0, bufferLength("video"), 0.0)
        assertEquals(3.0, bufferLength("audio"), 0.0)
    }

    // initialisation segments and the manifest are not media; a chunk of a type that has no media type (muxed or unknown) is not counted
    @Test
    fun case_458dd4e5cc8e_onlyMediaChunksOfAMediaTypeAreCounted() {
        present(group("1", MimeTypes.VIDEO_H264), group("2", MimeTypes.AUDIO_AAC), totalBufferedMs = 10_000L)
        adapter.mediaBufferLengths.record(C.DATA_TYPE_MEDIA_INITIALIZATION, C.TRACK_TYPE_VIDEO, 99_000L)
        adapter.mediaBufferLengths.record(C.DATA_TYPE_MANIFEST, C.TRACK_TYPE_UNKNOWN, 99_000L)
        adapter.mediaBufferLengths.record(C.DATA_TYPE_MEDIA, C.TRACK_TYPE_DEFAULT, 99_000L)
        adapter.mediaBufferLengths.record(C.DATA_TYPE_MEDIA, C.TRACK_TYPE_VIDEO, C.TIME_UNSET)
        assertEquals(10.0, bufferLength("video"), 0.0)
    }

    // after a seek what was loaded may be gone from the buffer, and so is what is known about it; so it is for the next media
    @Test
    fun case_458dd4e5cc8e_aSeekAndANewMediaForgetWhatWasLoaded() {
        present(group("1", MimeTypes.VIDEO_H264), group("2", MimeTypes.AUDIO_AAC), totalBufferedMs = 10_000L)
        loaded(C.TRACK_TYPE_VIDEO, 40_000L)
        loaded(C.TRACK_TYPE_AUDIO, 30_000L)
        adapter.mediaBufferLengths.onSeek()
        assertEquals(10.0, bufferLength("video"), 0.0)
        loaded(C.TRACK_TYPE_VIDEO, 40_000L)
        loaded(C.TRACK_TYPE_AUDIO, 30_000L)
        assertEquals(20.0, bufferLength("video"), 0.0)
        adapter.mediaBufferLengths.clear()
        assertEquals(10.0, bufferLength("video"), 0.0)
    }
}
