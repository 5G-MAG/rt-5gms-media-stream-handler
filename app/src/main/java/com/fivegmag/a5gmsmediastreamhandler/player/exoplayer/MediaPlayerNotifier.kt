package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.datasource.HttpDataSource
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerErrorReasons
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents

/** A notification of the Media Player (TS 26.512 V19.3.0 table 13.2.5-1), disambiguated by the media delivery session identifier; errorReason only for PLAYBACK_ERROR */
data class MediaPlayerNotification(
    val event: String,
    val mediaDeliverySessionId: String?,
    val errorReason: String? = null,
    /** Only for TRANSPORT_CONNECTION_STATUS_CHANGED: the status of the connection that changed (table 13.2.6-3) */
    val transportConnectionStatus: TransportConnectionStatus? = null,
    /** Only for OPERATION_POINT_CHANGED: the external reference identifier of the Service Operation Point that is selected now; null if there is none */
    val serviceOperationPointReference: String? = null,
    /** BUFFER_EMPTY, BUFFER_LOADED and AVAILABLE_MEDIA_CHANGED: video, audio, subtitle (or all, for the last) */
    val mediaType: String? = null,
    /** AST_IN_FUTURE: the time before playback will start, in milliseconds */
    val timeBeforePlaybackMs: Long? = null,
    /** SERVICE_DESCRIPTION_VIOLATED: the parameters of the service description that are not met */
    val unmetParameters: List<String>? = null,
    /** METRIC_CHANGED and METRIC_UPDATED: the metric identifier, the unqualified term identifier of the metric (BufferLevel, AvgThroughput) */
    val metricIdentifier: String? = null
)

fun interface MediaPlayerNotificationListener {
    fun onNotification(notification: MediaPlayerNotification)
}

/**
 * The notifications of the Media Player (TS 26.512 V19.3.0 clause 13.2.5) that the events of Media3 define unambiguously: PLAYBACK_PLAYING when the media
 * begins to play, PLAYBACK_PAUSED when playback is paused, PLAYBACK_STARTED when it is resumed after a pause, PLAYBACK_ENDED, PLAYBACK_SEEKING and
 * PLAYBACK_SEEKED around a seek, CAN_PLAY when enough data is available, MANIFEST_LOADED when the manifest is loaded, and PLAYBACK_ERROR with a
 * reason of table 13.2.5-2. Of the buffer events only PLAYBACK_WAITING is given: its definition ("the media playback has stopped because of a
 * temporary lack of data") is the rebuffering of Media3 while playing, outside a seek. Implementation choice, text silent on the mapping, see
 * CR-042 (open item O-18). BUFFER_EMPTY and BUFFER_LOADED carry a media type: they are given by MediaPlayerMediaNotifier. PLAYBACK_STALLED
 * ("the media playback platform reports stalled") is given by MediaPlayerMediaNotifier for a wait for data that lasts three seconds, where
 * PLAYBACK_WAITING is any wait.
 */
class MediaPlayerNotifier(
    private val player: Player,
    private val mediaDeliverySessionId: () -> String?,
    private val emit: (MediaPlayerNotification) -> Unit
) : Player.Listener {
    private var paused = false
    private var seeking = false
    private var canPlaySent = false
    private var played = false

    /** The media is replaced or removed: the next one can play again */
    fun mediaReset() {
        paused = false
        seeking = false
        canPlaySent = false
        played = false
    }

    fun notify(
        event: String,
        errorReason: String? = null,
        transportConnectionStatus: TransportConnectionStatus? = null,
        serviceOperationPointReference: String? = null,
        metricIdentifier: String? = null
    ) {
        emit(
            MediaPlayerNotification(
                event, mediaDeliverySessionId(), errorReason, transportConnectionStatus, serviceOperationPointReference,
                metricIdentifier = metricIdentifier
            )
        )
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) {
            played = true
            notify(MediaPlayerNotificationEvents.PLAYBACK_PLAYING)
            if (paused) {
                paused = false
                notify(MediaPlayerNotificationEvents.PLAYBACK_STARTED)
            }
        } else if (player.playbackState == Player.STATE_READY && !player.playWhenReady) {
            paused = true
            notify(MediaPlayerNotificationEvents.PLAYBACK_PAUSED)
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        when (playbackState) {
            Player.STATE_ENDED -> notify(MediaPlayerNotificationEvents.PLAYBACK_ENDED)
            Player.STATE_BUFFERING -> if (played && !seeking && player.playWhenReady) notify(MediaPlayerNotificationEvents.PLAYBACK_WAITING)
            Player.STATE_READY -> {
                if (!canPlaySent) {
                    canPlaySent = true
                    notify(MediaPlayerNotificationEvents.CAN_PLAY)
                }
                if (seeking) {
                    seeking = false
                    notify(MediaPlayerNotificationEvents.PLAYBACK_SEEKED)
                }
            }
        }
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            seeking = true
            notify(MediaPlayerNotificationEvents.PLAYBACK_SEEKING)
        }
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if (reason == Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE && player.currentManifest != null) {
            notify(MediaPlayerNotificationEvents.MANIFEST_LOADED)
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        notify(MediaPlayerNotificationEvents.PLAYBACK_ERROR, errorReasonOf(error, player.currentManifest != null))
    }

    companion object {
        /**
         * The error reason of table 13.2.5-2 for an error of Media3: a 404 or 410 is ERROR_MEDIA_ENTRY_NOT_FOUND while there is no manifest yet and
         * ERROR_CONTENT_NOT_FOUND afterwards; a manifest that cannot be parsed is ERROR_INVALID_MEDIA_ENTRY, one that uses what the player does not
         * support ERROR_UNSUPPORTED_PROFILE; any other error is one of the media playback platform, ERROR_MEDIA_PLAYBACK. Implementation choice,
         * texts conflicting, see CR-042 (open item O-19): clause 13.2.3.3 names ERROR_MPD_NOT_FOUND, ERROR_MPD_NOT_VALID, ERROR_PROFILE_NOT_SUPPORTED and
         * ERROR_MEDIA_NOT_SUPPORTED, which table 13.2.5-2 does not have; the table is followed.
         */
        fun errorReasonOf(error: PlaybackException, manifestLoaded: Boolean): String {
            val response = generateSequence(error.cause) { it.cause }.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
            return when {
                response != null && (response.responseCode == 404 || response.responseCode == 410) ->
                    if (manifestLoaded) MediaPlayerErrorReasons.ERROR_CONTENT_NOT_FOUND else MediaPlayerErrorReasons.ERROR_MEDIA_ENTRY_NOT_FOUND
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> MediaPlayerErrorReasons.ERROR_INVALID_MEDIA_ENTRY
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> MediaPlayerErrorReasons.ERROR_UNSUPPORTED_PROFILE
                else -> MediaPlayerErrorReasons.ERROR_MEDIA_PLAYBACK
            }
        }
    }
}
