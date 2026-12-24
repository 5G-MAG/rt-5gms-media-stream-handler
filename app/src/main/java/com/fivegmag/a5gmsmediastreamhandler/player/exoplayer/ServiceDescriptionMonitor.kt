package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMediaTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents
import com.fivegmag.a5gmscommonlibrary.helpers.ServiceOperationPointModes

/**
 * SERVICE_DESCRIPTION_VIOLATED (TS 26.512 V19.3.0 table 13.2.5-1): "the service description parameters are currently not met", with the parameters
 * of the service description that are not met. The service description is the operative Service Operation Point (table 13.2.6-2). A parameter is not
 * met when the player is outside its limits:
 * - latency.max and latency.min: the live offset of the player is above the maximum or below the minimum latency, in the live mode (the target
 *   latency is a goal that the player steers to, not a limit, and is not checked);
 * - playbackRate.max and playbackRate.min: the playback speed is above the maximum or below the minimum;
 * - bitRate.[type].max and bitRate.[type].min, the type being video, audio or all: the bit rate of the selected track of the type (of all selected
 *   tracks together for all) is above the maximum or below the minimum. Media3 gives the bit rate of the stream, not the one at IP level that the
 *   table has.
 * The names of the parameters are those of table 13.2.6-2 with a dot; the text does not give names for the unmet parameters. The notification is
 * given when the set of the unmet parameters changes and is not empty, not at every check. The latency is checked every [periodMs] while the player
 * plays; the other parameters when the player reports a change. Implementation choices, text silent on what a violation is and on its payload.
 */
@UnstableApi
class ServiceDescriptionMonitor(
    private val player: Player,
    private val operativePoint: () -> ServiceOperationPoint?,
    private val mediaDeliverySessionId: () -> String?,
    private val handler: Handler? = null,
    private val periodMs: Long = 1000L,
    private val emit: (MediaPlayerNotification) -> Unit
) : Player.Listener {
    private var last: List<String> = emptyList()
    private var ticking = false

    private val ticker = object : Runnable {
        override fun run() {
            evaluate()
            if (player.isPlaying) handler?.postDelayed(this, periodMs) else ticking = false
        }
    }

    /** The media is replaced or removed: a violation of the next one is a new one */
    fun mediaReset() {
        last = emptyList()
    }

    fun release() {
        handler?.removeCallbacks(ticker)
        ticking = false
    }

    /** The parameters of the operative point that the player does not meet now; none when there is no operative point */
    fun unmet(): List<String> {
        val point = operativePoint() ?: return emptyList()
        val result = ArrayList<String>()
        val offset = player.currentLiveOffset
        point.latency?.takeIf { point.mode == ServiceOperationPointModes.LIVE && offset != C.TIME_UNSET }?.let { latency ->
            if (latency.maxMs != null && offset > latency.maxMs) result.add("latency.max")
            if (latency.minMs != null && offset < latency.minMs) result.add("latency.min")
        }
        point.playbackRate?.let { rate ->
            val speed = player.playbackParameters.speed
            if (rate.max != null && speed > rate.max) result.add("playbackRate.max")
            if (rate.min != null && speed < rate.min) result.add("playbackRate.min")
        }
        if (point.bitRates.isNotEmpty()) {
            val selected = selectedBitRates(player.currentTracks)
            for ((type, limits) in point.bitRates) {
                val bitRate = if (type == MediaPlayerMediaTypes.ALL) selected.values.takeIf { it.isNotEmpty() }?.sum() else selected[type]
                if (bitRate == null) continue
                if (limits.max != null && bitRate > limits.max) result.add("bitRate.$type.max")
                if (limits.min != null && bitRate < limits.min) result.add("bitRate.$type.min")
            }
        }
        return result
    }

    private fun selectedBitRates(tracks: Tracks): Map<String, Long> {
        val result = LinkedHashMap<String, Long>()
        for (setting in MediaTypes.settings(tracks)) {
            val bitRate = setting.bitrate ?: continue
            result[setting.mediaType] = (result[setting.mediaType] ?: 0L) + bitRate
        }
        return result
    }

    fun evaluate() {
        val now = unmet()
        if (now.isNotEmpty() && now != last) {
            emit(MediaPlayerNotification(MediaPlayerNotificationEvents.SERVICE_DESCRIPTION_VIOLATED, mediaDeliverySessionId(), unmetParameters = now))
        }
        last = now
    }

    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) = evaluate()

    override fun onTracksChanged(tracks: Tracks) = evaluate()

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        evaluate()
        val handler = handler ?: return
        if (isPlaying && !ticking) {
            ticking = true
            handler.postDelayed(ticker, periodMs)
        } else if (!isPlaying) {
            handler.removeCallbacks(ticker)
            ticking = false
        }
    }
}
