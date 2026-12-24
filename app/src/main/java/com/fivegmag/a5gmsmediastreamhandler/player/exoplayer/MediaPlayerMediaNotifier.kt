package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.dash.manifest.DashManifest
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMediaTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents

/** The media setting of one media type (table 13.2.6-1, mediaSetting): the Adaptation Set that is selected and the Format of the track that plays */
data class MediaSetting(
    val mediaType: String,
    /** The id of the Adaptation Set, or what Media3 makes of an Adaptation Set that has none */
    val adaptationSetId: String,
    val representationId: String?,
    val mimeType: String?,
    val codecs: String?,
    val language: String?,
    val bitrate: Int?,
    val width: Int?,
    val height: Int?,
    val frameRate: Float?,
    val channelCount: Int?,
    val sampleRate: Int?
)

/** The media types of table 13.2.6-1 of the tracks that a player has: video, audio and subtitle (text) */
@UnstableApi
object MediaTypes {
    val ORDER = listOf(MediaPlayerMediaTypes.VIDEO, MediaPlayerMediaTypes.AUDIO, MediaPlayerMediaTypes.SUBTITLE)

    fun of(trackType: Int): String? = when (trackType) {
        C.TRACK_TYPE_VIDEO -> MediaPlayerMediaTypes.VIDEO
        C.TRACK_TYPE_AUDIO -> MediaPlayerMediaTypes.AUDIO
        C.TRACK_TYPE_TEXT -> MediaPlayerMediaTypes.SUBTITLE
        else -> null
    }

    /** The groups of the tracks that the application can select (the Adaptation Sets that the player can play), by media type, with their ids */
    fun available(tracks: Tracks): Map<String, List<String>> {
        val result = LinkedHashMap<String, MutableList<String>>()
        for (type in ORDER) result[type] = ArrayList()
        for (group in tracks.groups) {
            val type = of(group.type) ?: continue
            if (group.isSupported) result.getValue(type).add(group.mediaTrackGroup.id)
        }
        return result.filterValues { it.isNotEmpty() }
    }

    /** The media types that have a selected track: those that the player plays */
    fun played(tracks: Tracks): List<String> =
        ORDER.filter { type -> tracks.groups.any { of(it.type) == type && it.isSelected } }

    fun settings(tracks: Tracks): List<MediaSetting> = ORDER.flatMap { type ->
        tracks.groups.filter { of(it.type) == type && it.isSelected }.mapNotNull { group ->
            val index = (0 until group.length).firstOrNull { group.isTrackSelected(it) } ?: return@mapNotNull null
            val format = group.getTrackFormat(index)
            MediaSetting(
                type, group.mediaTrackGroup.id, format.id, format.sampleMimeType ?: format.containerMimeType, format.codecs, format.language,
                format.bitrate.takeIf { it != androidx.media3.common.Format.NO_VALUE }, format.width.takeIf { it != androidx.media3.common.Format.NO_VALUE },
                format.height.takeIf { it != androidx.media3.common.Format.NO_VALUE }, format.frameRate.takeIf { it != androidx.media3.common.Format.NO_VALUE.toFloat() },
                format.channelCount.takeIf { it != androidx.media3.common.Format.NO_VALUE }, format.sampleRate.takeIf { it != androidx.media3.common.Format.NO_VALUE }
            )
        }
    }
}

/**
 * The notifications of the Media Player (TS 26.512 V19.3.0 table 13.2.5-1) that concern the media and the buffer, from the events of Media3:
 * - SOURCE_INITIALIZED: "the source is set up and ready": the tracks of the presentation are known (the first time after the media is set);
 * - AVAILABLE_MEDIA_CHANGED: the list of the Adaptation Sets that the player can play changed, for a media type (video, audio, subtitle), or for
 *   several at once ("all"); the first list is a change from none;
 * - BUFFER_EMPTY and BUFFER_LOADED: "the media playback platform's buffer state changes to stalled" and back to loaded. Media3 has one buffer
 *   state for the player, not one for each media type: it is notified for each media type that the player plays. Implementation choice, text
 *   silent on the mapping;
 * - PLAYBACK_STALLED: "the media playback platform reports stalled": the player has waited for data for [stalledAfterMs] (three seconds, as the
 *   stalled event of an HTML media element is raised after about three seconds without data) after it was ready to play, once for each wait.
 *   Media3 reports no stall of its own and the text gives no time; implementation choice. A shorter wait is PLAYBACK_WAITING (see MediaPlayerNotifier);
 * - AST_IN_FUTURE: playback will not start yet because the availabilityStartTime of the MPD is in the future, with the time before it starts.
 */
@UnstableApi
class MediaPlayerMediaNotifier(
    private val player: Player,
    private val mediaDeliverySessionId: () -> String?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val handler: android.os.Handler? = null,
    private val stalledAfterMs: Long = 3000L,
    private val emit: (MediaPlayerNotification) -> Unit
) : Player.Listener {
    private var sourceInitialized = false
    private var available: Map<String, List<String>> = emptyMap()
    private var bufferEmpty = false
    private var astNotified = false
    private var wasReady = false
    private val stalled = Runnable {
        if (player.playbackState == Player.STATE_BUFFERING) notify(MediaPlayerNotificationEvents.PLAYBACK_STALLED)
    }

    /** The media is replaced or removed: what was known of it is gone */
    fun mediaReset() {
        handler?.removeCallbacks(stalled)
        wasReady = false
        sourceInitialized = false
        available = emptyMap()
        bufferEmpty = false
        astNotified = false
    }

    private fun notify(event: String, mediaType: String? = null, timeBeforePlaybackMs: Long? = null) =
        emit(MediaPlayerNotification(event, mediaDeliverySessionId(), mediaType = mediaType, timeBeforePlaybackMs = timeBeforePlaybackMs))

    override fun onTracksChanged(tracks: Tracks) {
        val now = MediaTypes.available(tracks)
        if (!sourceInitialized && !tracks.isEmpty) {
            sourceInitialized = true
            notify(MediaPlayerNotificationEvents.SOURCE_INITIALIZED)
        }
        if (now == available) return
        val changed = MediaTypes.ORDER.filter { now[it] != available[it] }
        available = now
        if (changed.size > 1) notify(MediaPlayerNotificationEvents.AVAILABLE_MEDIA_CHANGED, MediaPlayerMediaTypes.ALL)
        else changed.forEach { notify(MediaPlayerNotificationEvents.AVAILABLE_MEDIA_CHANGED, it) }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        when (playbackState) {
            Player.STATE_BUFFERING -> {
                if (!bufferEmpty) {
                    bufferEmpty = true
                    MediaTypes.played(player.currentTracks).forEach { notify(MediaPlayerNotificationEvents.BUFFER_EMPTY, it) }
                }
                if (wasReady) {
                    handler?.removeCallbacks(stalled)
                    handler?.postDelayed(stalled, stalledAfterMs)
                }
            }
            Player.STATE_READY -> {
                wasReady = true
                handler?.removeCallbacks(stalled)
                if (bufferEmpty) {
                    bufferEmpty = false
                    MediaTypes.played(player.currentTracks).forEach { notify(MediaPlayerNotificationEvents.BUFFER_LOADED, it) }
                }
            }
            Player.STATE_ENDED, Player.STATE_IDLE -> {
                bufferEmpty = false
                handler?.removeCallbacks(stalled)
            }
        }
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        val manifest = player.currentManifest as? DashManifest ?: return
        if (astNotified || !manifest.dynamic || manifest.availabilityStartTimeMs == C.TIME_UNSET) return
        val before = manifest.availabilityStartTimeMs - clock()
        if (before > 0) {
            astNotified = true
            notify(MediaPlayerNotificationEvents.AST_IN_FUTURE, timeBeforePlaybackMs = before)
        }
    }
}
