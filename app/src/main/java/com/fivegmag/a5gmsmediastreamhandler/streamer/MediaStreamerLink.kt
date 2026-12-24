package com.fivegmag.a5gmsmediastreamhandler.streamer

import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmsmediastreamhandler.service.IncomingMessageHandler
import com.fivegmag.a5gmsmediastreamhandler.service.MediaPlayerNotificationForwarder

/**
 * The Media Streamer in the Media Stream Handler, linked to the Media Session Handler (TS 26.512 V19.3.0 clauses 5.1 and 5.9): the trigger of the Media
 * Session Handler starts it, the end of the media delivery session stops it (TS 26.501 V19.4.0 clause 6.4), the Stop command of the application
 * ([stop]) stops it and ends the session, and its notifications go to the Media Session Handler (reference point M11u) as those of the Media Player do.
 *
 * @param send the outgoing messages to the Media Session Handler (type and payload)
 * @param destroySession ends the media delivery session at the Media Session Handler (destroyMediaDeliverySession())
 */
@UnstableApi
class MediaStreamerLink(
    private val streamer: MediaStreamer,
    send: (Int, Map<String, Any?>) -> Unit,
    private val destroySession: (String) -> Unit
) {
    init {
        streamer.addNotificationListener(MediaPlayerNotificationForwarder(send))
    }

    /** Takes the trigger and the end of the session from the incoming messages of the Media Session Handler; what the handler did on the end of a session stays */
    fun attachTo(handler: IncomingMessageHandler) {
        handler.onStreamingRequest = streamer::handleStreamingRequest
        val before = handler.onSessionHandlingTerminated
        handler.onSessionHandlingTerminated = { sessionId ->
            before?.invoke(sessionId)
            streamer.stop(sessionId)
        }
    }

    /** The Stop command of the 5GMSu-Aware Application (clause 6.4, step 2): the Media Streamer stops and the Media Session Handler ends the session */
    fun stop(mediaDeliverySessionIdentifier: String) {
        streamer.stop(mediaDeliverySessionIdentifier)
        destroySession(mediaDeliverySessionIdentifier)
    }
}
