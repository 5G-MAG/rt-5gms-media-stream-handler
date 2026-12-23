package com.fivegmag.a5gmsmediastreamhandler.service

import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.MediaPlayerNotification
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.TransportConnectionStatus
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerErrorReasons
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMessageTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmscommonlibrary.helpers.TransportProtocols
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The notifications of the Media Player reach the Media Session Handler at M11d (TS 26.512 V19.3.0 clause 13.2.5, table 13.2.6-3 for the transport connection status) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MediaPlayerNotificationPayloadsTest {
    @Test
    fun case_90dd7e47ac56_aTransportConnectionStatusIsInTheMessageToTheMediaSessionHandler() {
        val sent = ArrayList<Pair<Int, Map<String, Any?>>>()
        val forwarder = MediaPlayerNotificationForwarder { type, payload -> sent.add(type to payload) }
        forwarder.onNotification(
            MediaPlayerNotification(
                MediaPlayerNotificationEvents.TRANSPORT_CONNECTION_STATUS_CHANGED, "sid-1", null,
                TransportConnectionStatus(listOf("v1", "a1"), TransportProtocols.TCP, 1)
            )
        )
        assertEquals(MediaPlayerMessageTypes.MEDIA_PLAYER_NOTIFICATION, sent.single().first)
        val payload = sent.single().second
        assertEquals("TRANSPORT_CONNECTION_STATUS_CHANGED", payload[SessionHandlerBundleKeys.EVENT])
        assertEquals("sid-1", payload[SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER])
        assertEquals(listOf("v1", "a1"), payload[SessionHandlerBundleKeys.COMPONENT_IDS])
        assertEquals("TRANSPORT_PROTOCOL_TCP", payload[SessionHandlerBundleKeys.TRANSPORT_PROTOCOL])
        assertEquals(1, payload[SessionHandlerBundleKeys.NUMBER_OF_ACTIVE_PATHS])
    }

    // The payload is a bundle that carries it: strings, a list of strings and an integer
    @Test
    fun case_90dd7e47ac56_thePayloadFitsInABundle() {
        val bundle = MediaPlayerNotificationPayloads.of(
            MediaPlayerNotification(
                MediaPlayerNotificationEvents.TRANSPORT_CONNECTION_STATUS_CHANGED, "sid-1", null,
                TransportConnectionStatus(listOf("v1"), TransportProtocols.TCP, 1)
            )
        ).toBundle()
        assertEquals(listOf("v1"), bundle.getStringArrayList(SessionHandlerBundleKeys.COMPONENT_IDS))
        assertEquals(1, bundle.getInt(SessionHandlerBundleKeys.NUMBER_OF_ACTIVE_PATHS))
        assertEquals(false, bundle.containsKey(SessionHandlerBundleKeys.ERROR_REASON))
    }

    // Table 13.2.5-1: OPERATION_POINT_CHANGED has the external reference identifier of the Service Operation Point that is selected now
    @Test
    fun case_eea760fc1335_anOperationPointChangeHasTheReferenceOfTheSelectedPoint() {
        val payload = MediaPlayerNotificationPayloads.of(
            MediaPlayerNotification(MediaPlayerNotificationEvents.OPERATION_POINT_CHANGED, "sid-1", serviceOperationPointReference = "2")
        )
        assertEquals("OPERATION_POINT_CHANGED", payload[SessionHandlerBundleKeys.EVENT])
        assertEquals("sid-1", payload[SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER])
        assertEquals("2", payload[SessionHandlerBundleKeys.SERVICE_OPERATION_POINT_REFERENCE])
    }

    @Test
    fun case_90dd7e47ac56_anErrorNotificationHasItsReason() {
        val payload = MediaPlayerNotificationPayloads.of(
            MediaPlayerNotification(MediaPlayerNotificationEvents.DOWNLOAD_ERROR, "sid-1", MediaPlayerErrorReasons.ERROR_DOWNLOAD_DEADLINE_MISSED)
        )
        assertEquals("DOWNLOAD_ERROR", payload[SessionHandlerBundleKeys.EVENT])
        assertEquals("ERROR_DOWNLOAD_DEADLINE_MISSED", payload[SessionHandlerBundleKeys.ERROR_REASON])
        assertEquals(false, payload.containsKey(SessionHandlerBundleKeys.COMPONENT_IDS))
    }
}
