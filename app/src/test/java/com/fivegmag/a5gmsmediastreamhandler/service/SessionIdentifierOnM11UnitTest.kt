package com.fivegmag.a5gmsmediastreamhandler.service

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.eventbus.PlaybackStateChangedEvent
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
import com.fivegmag.a5gmsmediastreamhandler.controller.ManifestProcessedEvent
import com.fivegmag.a5gmsmediastreamhandler.controller.SessionController
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.IExoPlayerAdapter
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The interactions of the Media Stream Handler (the Media Access Function) with the Media Session Handler at reference point M11 that follow the
 * creation of a media delivery session cite its media delivery session identifier (clause 5.4.2.1 of TS 26.510). Case 1361593b0f71.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class SessionIdentifierOnM11UnitTest {
    private val received = mutableListOf<Message>()
    private val mediaSessionHandler = Messenger(Handler(Looper.getMainLooper()) { message -> received.add(Message.obtain(message)); true })
    private val outgoing = OutgoingMessageHandler().also {
        it.handleServiceConnected(mediaSessionHandler.binder, Messenger(Handler(Looper.getMainLooper()) { true }))
    }
    private val manifest = ManifestProcessedEvent(true, null, 2000L, 1)

    private fun sent(messageType: Int): Bundle {
        shadowOf(Looper.getMainLooper()).idle()
        return received.single { it.what == messageType }.data
    }

    @Test
    fun case_1361593b0f71_thePlaybackStateCitesTheMediaDeliverySession() {
        outgoing.updatePlaybackState("READY", "s1")
        assertEquals("s1", sent(SessionHandlerMessageTypes.STATUS_MESSAGE).getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
    }

    @Test
    fun case_1361593b0f71_theManifestNotificationCitesTheMediaDeliverySession() {
        outgoing.notifyManifest(manifest, "s1")
        assertEquals("s1", sent(SessionHandlerMessageTypes.MANIFEST_NOTIFICATION).getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
    }

    // the state of the player says what it says; without a session in hand nothing is cited and the other properties are as before
    @Test
    fun case_1361593b0f71_withoutASessionNothingIsCited() {
        outgoing.updatePlaybackState("READY", null)
        outgoing.notifyManifest(manifest, null)
        val state = sent(SessionHandlerMessageTypes.STATUS_MESSAGE)
        assertFalse(state.containsKey(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
        assertEquals("READY", state.getString("playbackState"))
        val notification = sent(SessionHandlerMessageTypes.MANIFEST_NOTIFICATION)
        assertFalse(notification.containsKey(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
        assertEquals(true, notification.getBoolean(SessionHandlerBundleKeys.MPD_DYNAMIC))
    }

    private val handler = mockk<OutgoingMessageHandler>(relaxed = true)
    private val controller = SessionController(RuntimeEnvironment.getApplication(), mockk<IExoPlayerAdapter>(relaxed = true), handler)
    private val stateEvent = PlaybackStateChangedEvent(mockk<AnalyticsListener.EventTime>(relaxed = true), "READY")

    private fun trigger(mediaDeliverySessionIdentifier: String?) = controller.handleTriggerPlayback(
        PlaybackRequest(ArrayList(), ConsumptionRequest(), ArrayList(), "s", mediaDeliverySessionIdentifier = mediaDeliverySessionIdentifier)
    )

    @Test
    fun case_1361593b0f71_theSessionOfThePlaybackRequestIsTheOneCited() {
        trigger("s7")
        controller.onPlaybackStateChangedEvent(stateEvent)
        controller.onManifestProcessedEvent(manifest)
        verify(exactly = 1) { handler.updatePlaybackState("READY", "s7") }
        verify(exactly = 1) { handler.notifyManifest(manifest, "s7") }
    }

    @Test
    fun case_1361593b0f71_beforeAPlaybackRequestNoSessionIsCited() {
        controller.onPlaybackStateChangedEvent(stateEvent)
        verify(exactly = 1) { handler.updatePlaybackState("READY", null) }
    }

    @Test
    fun case_1361593b0f71_aLaterPlaybackWithoutASessionDoesNotKeepTheEarlierOne() {
        trigger("s7")
        trigger(null)
        controller.onManifestProcessedEvent(manifest)
        verify(exactly = 1) { handler.notifyManifest(manifest, null) }
    }
}
