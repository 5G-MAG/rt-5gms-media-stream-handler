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

/** TS 26.510 V19.2.0 clause 5.4.3: the Media Session Handler sends the L4S_ENABLED notification to the Media Access Function at reference point M11 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class L4sEnabledNotificationUnitTest {
    private val handler = IncomingMessageHandler().also {
        it.initialize(mockk<IConsumptionReportingController>(relaxed = true), mockk<IQoEMetricsReportingController>(relaxed = true), mockk<ISessionController>(relaxed = true))
    }

    private fun notify(event: String, mediaDeliverySessionId: String) {
        val bundle = Bundle()
        bundle.putString(SessionHandlerBundleKeys.EVENT, event)
        bundle.putString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER, mediaDeliverySessionId)
        val message = Message.obtain(null, SessionHandlerMessageTypes.NOTIFICATION_EVENT)
        message.data = bundle
        handler.getIncomingMessenger().send(message)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun case_e98e5e2fa134_theL4sEnabledNotificationReachesTheHookWithTheSession() {
        val enabledFor = mutableListOf<String?>()
        handler.onL4sEnabled = { enabledFor.add(it) }
        notify(SessionHandlerEvents.DynamicPolicy.L4S_ENABLED, "s1")
        assertEquals(listOf<String?>("s1"), enabledFor)
    }

    @Test
    fun case_e98e5e2fa134_anotherNotificationDoesNotReachTheHook() {
        val enabledFor = mutableListOf<String?>()
        handler.onL4sEnabled = { enabledFor.add(it) }
        notify(SessionHandlerEvents.DynamicPolicy.QOS_MONITORING_ENABLED, "s1")
        assertEquals(emptyList<String?>(), enabledFor)
    }
}
