package com.fivegmag.a5gmsmediastreamhandler.service

import android.os.Bundle
import android.os.Looper
import android.os.Message
import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerEvents
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmsmediastreamhandler.controller.IConsumptionReportingController
import com.fivegmag.a5gmsmediastreamhandler.controller.IQoEMetricsReportingController
import com.fivegmag.a5gmsmediastreamhandler.controller.ISessionController
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * TS 26.510 V19.2.0 table 11.2.3-2: SESSION_HANDLING_ACTIVATED is sent when media session handling was activated, the start of a media delivery
 * session for the Media Access Function (clause 5.4.4). The notification reaches the hook with the media delivery session identifier.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class SessionHandlingActivatedNotificationUnitTest {
    private val activated = mutableListOf<String?>()
    private val notified = mutableListOf<String>()
    private val handler = IncomingMessageHandler().also {
        it.initialize(mockk<IConsumptionReportingController>(relaxed = true), mockk<IQoEMetricsReportingController>(relaxed = true), mockk<ISessionController>(relaxed = true))
        it.onSessionHandlingActivated = { sessionId -> activated.add(sessionId) }
        it.generalSessionListener = object : GeneralSessionListener {
            override fun onMediaDeliverySessionCreated(mediaDeliverySessionIdentifier: String?, sessionHandlingState: String?) {}
            override fun onSessionStatus(mediaDeliverySessionIdentifier: String?, contentIdentifier: String?, sessionHandlingState: String?) {}
            override fun onNotification(event: String, payload: Bundle) {
                notified.add(event)
            }
        }
    }

    private fun send(event: String, sessionId: String) {
        val bundle = Bundle()
        bundle.putString(SessionHandlerBundleKeys.EVENT, event)
        bundle.putString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER, sessionId)
        val message = Message.obtain(null, SessionHandlerMessageTypes.NOTIFICATION_EVENT)
        message.data = bundle
        handler.getIncomingMessenger().send(message)
        shadowOf(Looper.getMainLooper()).idle()
    }

    // case bb0726b26270
    @Test
    fun case_bb0726b26270_theActivationOfTheSessionHandlingReachesTheHookWithTheSession() {
        send(SessionHandlerEvents.Notification.SESSION_HANDLING_ACTIVATED, "session-1")
        assertEquals(listOf<String?>("session-1"), activated)
    }

    @Test
    fun case_bb0726b26270_theApplicationStillReceivesTheNotification() {
        send(SessionHandlerEvents.Notification.SESSION_HANDLING_ACTIVATED, "session-1")
        assertEquals(listOf(SessionHandlerEvents.Notification.SESSION_HANDLING_ACTIVATED), notified)
    }

    @Test
    fun case_bb0726b26270_anotherNotificationIsNotTheStartOfASession() {
        send(SessionHandlerEvents.Notification.SESSION_HANDLING_TERMINATED, "session-1")
        send(SessionHandlerEvents.Error.ERROR_SESSION_HANDLING, "session-1")
        assertEquals(emptyList<String?>(), activated)
    }
}
