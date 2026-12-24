package com.fivegmag.a5gmsmediastreamhandler.service

import android.os.Bundle
import android.os.Looper
import android.os.Message
import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMessageTypes
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerEvents
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.models.EntryPoint
import com.fivegmag.a5gmscommonlibrary.session.StreamingRequest
import com.fivegmag.a5gmsmediastreamhandler.controller.IConsumptionReportingController
import com.fivegmag.a5gmsmediastreamhandler.controller.IQoEMetricsReportingController
import com.fivegmag.a5gmsmediastreamhandler.controller.ISessionController
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.MediaPlayerNotification
import com.fivegmag.a5gmsmediastreamhandler.streamer.MediaStreamer
import com.fivegmag.a5gmsmediastreamhandler.streamer.MediaStreamerLink
import com.fivegmag.a5gmsmediastreamhandler.streamer.MediaStreamerNotificationEvents
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The Media Streamer in the Media Stream Handler (ProjectTrackers issues 186, 340 and 443): the Media Session Handler triggers it with a
 * StreamingRequest (TS 26.512 V19.3.0 clause 5.1), the end of the media delivery session stops it (TS 26.501 V19.4.0 clause 6.4, steps 3 and 4), the
 * application's Stop command stops it and ends the session (step 2), and its notifications go to the Media Session Handler at M11u (clause 5.9.2).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class MediaStreamerLinkTest {
    private val streamer = mockk<MediaStreamer>(relaxed = true)
    private val sent = ArrayList<Pair<Int, Map<String, Any?>>>()
    private val destroyed = ArrayList<String>()
    private val previouslyTerminated = ArrayList<String?>()
    private val handler = IncomingMessageHandler().also {
        it.initialize(mockk<IConsumptionReportingController>(relaxed = true), mockk<IQoEMetricsReportingController>(relaxed = true), mockk<ISessionController>(relaxed = true))
        it.onSessionHandlingTerminated = { id -> previouslyTerminated.add(id) }
    }
    private val link = MediaStreamerLink(streamer, { type, payload -> sent.add(type to payload) }, { id -> destroyed.add(id) }).also { it.attachTo(handler) }

    private fun send(message: Message) {
        handler.getIncomingMessenger().send(message)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun case_44dc757020a0_theTriggerOfTheMediaSessionHandlerReachesTheMediaStreamer() {
        val request = StreamingRequest(arrayListOf(EntryPoint("https://ingest.example/live/", null, null, "p")), "session-1", "content")
        val bundle = Bundle()
        bundle.putParcelable(SessionHandlerBundleKeys.STREAMING_REQUEST, request)
        send(Message.obtain(null, SessionHandlerMessageTypes.TRIGGER_STREAMING).also { it.data = bundle })
        verify(exactly = 1) { streamer.handleStreamingRequest(request) }
    }

    @Test
    fun case_44dc757020a0_aTriggerWithoutARequestIsIgnored() {
        send(Message.obtain(null, SessionHandlerMessageTypes.TRIGGER_STREAMING).also { it.data = Bundle() })
        verify(exactly = 0) { streamer.handleStreamingRequest(any()) }
    }

    private fun terminated(sessionId: String) {
        val bundle = Bundle()
        bundle.putString(SessionHandlerBundleKeys.EVENT, SessionHandlerEvents.Notification.SESSION_HANDLING_TERMINATED)
        bundle.putString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER, sessionId)
        send(Message.obtain(null, SessionHandlerMessageTypes.NOTIFICATION_EVENT).also { it.data = bundle })
    }

    @Test
    fun case_68fa14da4867_theEndOfTheMediaDeliverySessionStopsTheMediaStreamer() {
        terminated("session-1")
        verify(exactly = 1) { streamer.stop("session-1") }
        // what the Media Stream Handler did on that notification before stays
        assertEquals(listOf<String?>("session-1"), previouslyTerminated)
    }

    @Test
    fun case_68fa14da4867_theStopCommandOfTheApplicationStopsTheMediaStreamerAndEndsTheSession() {
        link.stop("session-1")
        verify(exactly = 1) { streamer.stop("session-1") }
        assertEquals(listOf("session-1"), destroyed)
    }

    @Test
    fun case_f9d88591093f_theNotificationsOfTheMediaStreamerGoToTheMediaSessionHandler() {
        val listener = io.mockk.slot<com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.MediaPlayerNotificationListener>()
        verify { streamer.addNotificationListener(capture(listener)) }
        listener.captured.onNotification(MediaPlayerNotification(MediaStreamerNotificationEvents.STREAMING_ERROR, "session-1", "ERROR_M4U_TRANSFER"))
        val (type, payload) = sent.single()
        assertEquals(MediaPlayerMessageTypes.MEDIA_PLAYER_NOTIFICATION, type)
        assertEquals("STREAMING_ERROR", payload[SessionHandlerBundleKeys.EVENT])
        assertEquals("session-1", payload[SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER])
        assertEquals("ERROR_M4U_TRANSFER", payload[SessionHandlerBundleKeys.ERROR_REASON])
    }
}
