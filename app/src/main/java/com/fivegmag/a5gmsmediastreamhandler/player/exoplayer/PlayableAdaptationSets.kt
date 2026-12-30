package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks

/**
 * The error of attach() when no Adaptation Set can be played (TS 26.512 clause 13.2.3.3: an error is returned and the process is terminated), which is also
 * the capability discovery by the playback initialization (TS 26.511 clause 5.2.8.1: a media profile is supported when the player does not throw an error
 * response for its CMAF header). Media3 selects no track that the platform cannot play and raises no error for that, so the presentation would be ready and
 * silent. [onNoneCanBePlayed] is called once for each media item, when the tracks of the presentation are known and not
 * one Adaptation Set of video, audio, subtitle or image media is supported by the platform. A track that exceeds the capabilities of the platform counts as
 * supported, because Media3 plays it when there is nothing better (a decoder that cannot cope is an error of the playback itself).
 */
class PlayableAdaptationSets(private val onNoneCanBePlayed: () -> Unit) : Player.Listener {
    private var raised = false

    /** The media is replaced or removed: the next presentation is checked again */
    fun mediaReset() {
        raised = false
    }

    override fun onTracksChanged(tracks: Tracks) {
        if (raised || !noneCanBePlayed(tracks)) return
        raised = true
        onNoneCanBePlayed()
    }

    companion object {
        private val MEDIA_TYPES = setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT, C.TRACK_TYPE_IMAGE)

        /** The presentation has Adaptation Sets of media and the platform supports none of them (one with no Adaptation Set yet is not judged) */
        fun noneCanBePlayed(tracks: Tracks): Boolean {
            val adaptationSets = tracks.groups.filter { it.type in MEDIA_TYPES }
            return adaptationSets.isNotEmpty() && adaptationSets.none { it.isSupported(true) }
        }
    }
}
