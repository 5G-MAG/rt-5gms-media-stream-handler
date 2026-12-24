package com.fivegmag.a5gmsmediastreamhandler.service

import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.MediaPlayerNotification
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.MediaPlayerNotificationListener
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMessageTypes
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys as Keys

/** The payload of the message that tells the Media Session Handler a notification of the Media Player at M11d (TS 26.512 V19.3.0 clause 13.2.5) */
object MediaPlayerNotificationPayloads {
    fun of(notification: MediaPlayerNotification): Map<String, Any?> {
        val payload = LinkedHashMap<String, Any?>()
        payload[Keys.EVENT] = notification.event
        payload[Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER] = notification.mediaDeliverySessionId
        payload[Keys.ERROR_REASON] = notification.errorReason
        payload[Keys.SERVICE_OPERATION_POINT_REFERENCE] = notification.serviceOperationPointReference
        payload[Keys.MEDIA_TYPE] = notification.mediaType
        payload[Keys.TIME_BEFORE_PLAYBACK_MS] = notification.timeBeforePlaybackMs
        payload[Keys.UNMET_PARAMETERS] = notification.unmetParameters
        payload[Keys.METRIC_IDENTIFIER] = notification.metricIdentifier
        notification.transportConnectionStatus?.let {
            payload[Keys.COMPONENT_IDS] = it.componentIds
            payload[Keys.TRANSPORT_PROTOCOL] = it.transportProtocol
            payload[Keys.NUMBER_OF_ACTIVE_PATHS] = it.numberOfActivePaths
        }
        return payload
    }
}

/** Passes each notification of the Media Player on as MEDIA_PLAYER_NOTIFICATION to [send] (the outgoing messages to the Media Session Handler) */
class MediaPlayerNotificationForwarder(private val send: (Int, Map<String, Any?>) -> Unit) : MediaPlayerNotificationListener {
    override fun onNotification(notification: MediaPlayerNotification) {
        send(MediaPlayerMessageTypes.MEDIA_PLAYER_NOTIFICATION, MediaPlayerNotificationPayloads.of(notification))
    }
}
