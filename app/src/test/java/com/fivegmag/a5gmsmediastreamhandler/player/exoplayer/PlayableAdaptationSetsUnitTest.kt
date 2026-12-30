package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The error of attach() for a presentation that has no Adaptation Set that the platform can play (clause 13.2.3.3) is raised for the presentation that attach()
 * set: the Adaptation Sets of the Period that is selected to be played next. A Period that comes later during the playback is no attach.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class PlayableAdaptationSetsUnitTest {
    private var raised = 0
    private val listener = PlayableAdaptationSets { raised++ }

    private fun group(type: Int, supported: Boolean): Tracks.Group {
        val mime = if (type == C.TRACK_TYPE_VIDEO) MimeTypes.VIDEO_H264 else MimeTypes.APPLICATION_TTML
        val format = Format.Builder().setSampleMimeType(mime).build()
        return Tracks.Group(TrackGroup(format), false, intArrayOf(if (supported) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE), booleanArrayOf(false))
    }

    private fun tracks(vararg groups: Tracks.Group) = Tracks(groups.toList())

    @Test
    fun case_aPresentationWithNoPlayableAdaptationSetRaisesTheErrorOnce() {
        listener.onTracksChanged(tracks(group(C.TRACK_TYPE_VIDEO, false)))
        listener.onTracksChanged(tracks(group(C.TRACK_TYPE_VIDEO, false)))
        assertEquals(1, raised)
    }

    // the tracks are known only when the manifest has been read: until then there is nothing to judge
    @Test
    fun case_aPresentationWithNoTracksYetIsNotJudged() {
        listener.onTracksChanged(Tracks.EMPTY)
        assertEquals(0, raised)
        listener.onTracksChanged(tracks(group(C.TRACK_TYPE_VIDEO, false)))
        assertEquals(1, raised)
    }

    @Test
    fun case_theNextPresentationIsJudgedAgain() {
        listener.onTracksChanged(tracks(group(C.TRACK_TYPE_VIDEO, false)))
        listener.mediaReset()
        listener.onTracksChanged(tracks(group(C.TRACK_TYPE_VIDEO, false)))
        assertEquals(2, raised)
    }

    @Test
    fun case_aPresentationWithAPlayableAdaptationSetRaisesNoError() {
        listener.onTracksChanged(tracks(group(C.TRACK_TYPE_VIDEO, false), group(C.TRACK_TYPE_TEXT, true)))
        assertEquals(0, raised)
    }

    // a Period that follows the one that was playing and has nothing that the platform can play (an advertisement in a codec of the other devices) does not
    // end the playback of the presentation that was attached: the error is of attach()
    @Test
    fun case_aLaterPeriodWithNoPlayableAdaptationSetDoesNotRaiseTheErrorOfAttach() {
        listener.onTracksChanged(tracks(group(C.TRACK_TYPE_TEXT, true)))
        listener.onTracksChanged(tracks(group(C.TRACK_TYPE_VIDEO, false)))
        assertEquals(0, raised)
    }
}
