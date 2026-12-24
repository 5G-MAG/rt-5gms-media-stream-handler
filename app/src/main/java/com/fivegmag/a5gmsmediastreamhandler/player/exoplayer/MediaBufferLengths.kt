package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData

/**
 * The buffer length of one media type (TS 26.512 V19.3.0 table 13.2.6-1, bufferLength: "Current length of the buffer for a given media type, in
 * seconds"). Media3 gives one buffered duration for the player, the minimum over the media types that it plays; this keeps the end of the media that
 * the completed media chunks of each type cover, and gives the buffer length of a type as the buffered duration of the player plus the distance of its
 * end from the least advanced end of the types that are played. The type that limits the player has the buffer length of the player. Implementation
 * choice, text silent on how to measure the buffer of one type, see the commit message: an estimate from the chunks, not from the buffers of the
 * decoders. What is known is forgotten at a seek (the buffer may be dropped) and when the media is replaced.
 */
@UnstableApi
class MediaBufferLengths : AnalyticsListener {
    private val loadedEndMs = HashMap<String, Long>()

    override fun onLoadCompleted(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData) =
        record(mediaLoadData.dataType, mediaLoadData.trackType, mediaLoadData.mediaEndTimeMs)

    override fun onPositionDiscontinuity(
        eventTime: AnalyticsListener.EventTime, oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
    ) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) onSeek()
    }

    /** A media chunk of a media type was completely loaded: it ends at [mediaEndTimeMs] on the timeline of the media; other data is not media */
    @Synchronized
    fun record(dataType: Int, trackType: Int, mediaEndTimeMs: Long) {
        if (dataType != C.DATA_TYPE_MEDIA || mediaEndTimeMs == C.TIME_UNSET) return
        val type = MediaTypes.of(trackType) ?: return
        loadedEndMs[type] = maxOf(loadedEndMs[type] ?: Long.MIN_VALUE, mediaEndTimeMs)
    }

    /** The player jumped to another position: the buffer may have been dropped, so what was loaded is not known any more */
    fun onSeek() = clear()

    @Synchronized
    fun clear() = loadedEndMs.clear()

    /**
     * The buffer length of [mediaType] in milliseconds, given the types that are [played] and [playerMs], the buffered duration of the player (the
     * minimum over the types that it plays). A type that has loaded nothing since the position is known has the buffer length of the player: no more
     * can be said of it.
     */
    @Synchronized
    fun lengthMs(mediaType: String, played: List<String>, playerMs: Long): Long {
        val end = loadedEndMs[mediaType] ?: return playerMs
        val least = (played.mapNotNull { loadedEndMs[it] } + end).min()
        return playerMs + (end - least)
    }
}
