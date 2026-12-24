package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi

/** An entry of mediaSettings[] (TS 26.512 V19.3.0 table 13.2.4-1): the Adaptation Set that is selected for a media type (video, audio or subtitle) */
data class MediaSettingSelection(val mediaType: String, val adaptationSetId: String)

/**
 * mediaSettings[] of the configuration and settings API (TS 26.512 V19.3.0 table 13.2.4-1): "Sets the selected Adaptation Set based on the available
 * Adaptation Sets for each media type." The Adaptation Set is that of the id in the list of availableMediaOptions (table 13.2.6-1), which is the id of
 * the track group of the player. All its Representations stay selectable, the player adapts between them. A selection that names an Adaptation Set
 * that is not available (yet), or one of another media type, selects nothing: the player keeps its own choice, and the selection is tried again
 * when the tracks change, so a selection made before the media is attached takes effect when its tracks are known. The last selection of a media
 * type in the list counts; a media type that is not in the list is left to the player, also when it was selected before.
 */
@UnstableApi
class MediaSettingsSelector(private val player: Player) : Player.Listener {
    private var selections: List<MediaSettingSelection> = emptyList()
    private val typesSelected = HashSet<Int>()

    fun selected(): List<MediaSettingSelection> = selections

    fun select(settings: List<MediaSettingSelection>) {
        selections = settings.toList()
        apply(player.currentTracks)
    }

    override fun onTracksChanged(tracks: Tracks) = apply(tracks)

    private fun apply(tracks: Tracks) {
        var parameters = player.trackSelectionParameters
        var changed = false
        for (mediaType in MediaTypes.ORDER) {
            val trackType = TRACK_TYPES.getValue(mediaType)
            val selection = selections.lastOrNull { it.mediaType == mediaType }
            if (selection == null) {
                if (typesSelected.remove(trackType)) {
                    parameters = parameters.buildUpon().clearOverridesOfType(trackType).build()
                    changed = true
                }
                continue
            }
            val group = tracks.groups.firstOrNull { it.type == trackType && it.isSupported && it.mediaTrackGroup.id == selection.adaptationSetId } ?: continue
            val indices = (0 until group.length).filter { group.isTrackSupported(it) }
            val ofType = parameters.overrides.filterKeys { it.type == trackType }
            typesSelected.add(trackType)
            if (ofType.size == 1 && ofType[group.mediaTrackGroup]?.trackIndices == indices) continue
            parameters = parameters.buildUpon().setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, indices)).build()
            changed = true
        }
        if (changed) player.trackSelectionParameters = parameters
    }

    private companion object {
        val TRACK_TYPES = mapOf(
            com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMediaTypes.VIDEO to C.TRACK_TYPE_VIDEO,
            com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMediaTypes.AUDIO to C.TRACK_TYPE_AUDIO,
            com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMediaTypes.SUBTITLE to C.TRACK_TYPE_TEXT
        )
    }
}
