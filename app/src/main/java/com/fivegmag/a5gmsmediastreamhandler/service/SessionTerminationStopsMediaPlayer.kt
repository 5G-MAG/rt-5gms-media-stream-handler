package com.fivegmag.a5gmsmediastreamhandler.service

import android.util.Log
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerStates
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.IExoPlayerAdapter

/**
 * The Media Session Handler stops the Media Player when the media delivery session ends (step 16 of clause 5.12.3 of TS 26.501): it controls the
 * Media Player through reference point M11d (clause 13.2.1 of TS 26.512) and the method that ends playback is reset() (clause 13.2.3.8: the playback
 * is terminated and the open requests are cancelled). The Media Session Handler tells the Media Stream Handler by the notification
 * SESSION_HANDLING_TERMINATED (TS 26.510 V19.2.0 table 11.2.3-2); this resets the Media Player if it serves that session. The carrier of the
 * instruction is a choice of the implementation: the clauses do not name a message.
 */
class SessionTerminationStopsMediaPlayer(private val player: IExoPlayerAdapter) {
    companion object {
        const val TAG = "5GMS-SessionTermination"
    }

    fun onSessionTerminated(mediaDeliverySessionIdentifier: String?) {
        if (mediaDeliverySessionIdentifier.isNullOrEmpty()) return
        // a Media Player that is not initialised (or was destroyed) has no playback to end
        if (player.getMediaPlayerState() == MediaPlayerStates.IDLE) return
        try {
            // the playback ends; what the Media Player downloaded and stored for later playback is kept until its expiry
            player.reset(mediaDeliverySessionIdentifier, discardStoredMedia = false)
        } catch (e: IllegalArgumentException) {
            // the Media Player serves another media delivery session (clause 13.2.3.2): the one that ended is not its own
            Log.d(TAG, "The Media Player is not that of the media delivery session $mediaDeliverySessionIdentifier: " + e.message)
        }
    }
}
