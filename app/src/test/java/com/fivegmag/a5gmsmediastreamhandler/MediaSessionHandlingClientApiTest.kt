package com.fivegmag.a5gmsmediastreamhandler

import android.content.ComponentName
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.eventbus.PlaybackStateChangedEvent
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys as Keys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.models.EntryPoint
import com.fivegmag.a5gmscommonlibrary.models.ServiceListEntry
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
import com.fivegmag.a5gmsmediastreamhandler.service.GeneralSessionListener
import com.fivegmag.a5gmsmediastreamhandler.service.MediaSessionHandlerPackage
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The Media Stream Handler as the Media Player side of the client API for Media Session Handling (reference point M11d) and the media delivery session
 * identifier that the Media Session Handler assigns and the Media Stream Handler uses in the interactions that follow. The Media Session Handler is the
 * stand-in of the harness (a Messenger on a Handler); the Media Stream Handler is the real adapter with its message handlers and controllers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class MediaSessionHandlingClientApiTest {
    private val harness = MediaSessionHandlerHarness().start()
    private val adapter = harness.adapter

    @After
    fun tearDown() = harness.stop()

    private class Listener : GeneralSessionListener {
        val created = ArrayList<Pair<String?, String?>>()
        override fun onMediaDeliverySessionCreated(mediaDeliverySessionIdentifier: String?, sessionHandlingState: String?) {
            created.add(mediaDeliverySessionIdentifier to sessionHandlingState)
        }

        override fun onSessionStatus(mediaDeliverySessionIdentifier: String?, contentIdentifier: String?, sessionHandlingState: String?) {}

        override fun onNotification(event: String, payload: Bundle) {}
    }

    // TS 26.512 clause 12.1: "This clause defines the client APIs for Media Session Handling to be used by other 5G System components such as a Media Player
    // in a 5GMSd Client or the Media Streamer in a 5GMSu Client." The Media Stream Handler is the Media Player side of the API. It binds to the service of the Media Session Handler and, once bound, registers with it, naming the Messenger on which it
    // receives; what the Media Session Handler sends there is what the application's listener is given, and what the application asks of the API goes to
    // the Media Session Handler with the identifier of this client instance
    @Test
    fun case_73b0f232da6e_theMediaStreamHandlerBindsToTheMediaSessionHandlerAndExchangesTheMessagesOfTheClientApiWithIt() {
        val received = ArrayList<Message>()
        val mediaSessionHandler = Messenger(Handler(Looper.getMainLooper()) { message -> received.add(Message.obtain(message)); true })
        val application = RuntimeEnvironment.getApplication()
        shadowOf(application).setComponentNameAndServiceForBindService(
            ComponentName(MediaSessionHandlerPackage.STANDALONE_PACKAGE, MediaSessionHandlerPackage.SERVICE_CLASS), mediaSessionHandler.binder
        )
        val client = MediaSessionHandlerAdapter()
        var connections = 0
        val listener = Listener()
        client.initialize(application) { connections++ }
        client.generalSessionListener = listener
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the service of the Media Session Handler is bound", 1, connections)
        assertEquals(SessionHandlerMessageTypes.REGISTER_CLIENT, received.first().what)
        val clientMessenger = received.first().replyTo
        assertNotNull("the registration names where the Media Session Handler answers", clientMessenger)
        client.createMediaDeliverySession("svc-1")
        shadowOf(Looper.getMainLooper()).idle()
        val request = received.single { it.what == SessionHandlerMessageTypes.CREATE_MEDIA_DELIVERY_SESSION }
        assertEquals("svc-1", request.data.getString(Keys.SERVICE_ID))
        assertNotNull(request.data.getString(Keys.CLIENT_INSTANCE_ID))
        clientMessenger.send(Message.obtain(null, SessionHandlerMessageTypes.CREATE_MEDIA_DELIVERY_SESSION_REPLY).apply {
            data = Bundle().apply {
                putString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER, "mds-3")
                putString(Keys.SESSION_HANDLING_STATE, "ACTIVE")
            }
        })
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf<Pair<String?, String?>>("mds-3" to "ACTIVE"), listener.created)
    }

    // TS 26.501 clause 4.1.3: "3. If the media streaming session is initiated by the 5GMS-Aware Application invoking the
    // Media Stream Handler (Media Player or Media Streamer) at reference point M7 ... the media delivery session identifier shall be assigned by the Media
    // Session Handler and the assigned media delivery session identifier shall be returned to the Media Stream Handler at reference point M11 for use in
    // subsequent interactions at this reference point." The application asks the Media Stream Handler to create the session: the request names none, as
    // the Media Stream Handler assigns none; the identifier that the Media Session Handler returns is the one that the interactions that follow cite
    @Test
    fun case_0f40aa1918a8_theIdentifierThatTheMediaSessionHandlerReturnsAtM11IsTheOneThatTheFollowingInteractionsCite() {
        val listener = Listener()
        adapter.generalSessionListener = listener
        adapter.createMediaDeliverySession("svc-1")
        assertFalse("the Media Stream Handler assigns no identifier", harness.sent(SessionHandlerMessageTypes.CREATE_MEDIA_DELIVERY_SESSION).single().containsKey(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
        harness.send(
            SessionHandlerMessageTypes.CREATE_MEDIA_DELIVERY_SESSION_REPLY,
            Bundle().apply { putString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER, "mds-9") }
        )
        val assigned = listener.created.single().first!!
        assertEquals("mds-9", assigned)
        adapter.getSessionStatus(assigned)
        adapter.destroyMediaDeliverySession(assigned)
        assertEquals("mds-9", harness.sent(SessionHandlerMessageTypes.GET_SESSION_STATUS).single().getString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
        assertEquals("mds-9", harness.sent(SessionHandlerMessageTypes.DESTROY_MEDIA_DELIVERY_SESSION).single().getString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
    }

    // The same clause, the other way into the Media Stream Handler at M7: the application starts the playback of a service list entry. The request to the
    // Media Session Handler cites the entry and no identifier; the Media Session Handler assigns one and gives it to the Media Stream Handler with the
    // playback request, and what the Media Stream Handler tells the Media Session Handler at M11 from then on cites that identifier
    @Test
    fun case_0f40aa1918a8_thePlaybackThatTheApplicationStartsIsKnownByTheIdentifierThatTheMediaSessionHandlerGivesWithTheTrigger() {
        adapter.initializePlaybackByServiceListEntry(ServiceListEntry("svc-1", "Service 1", arrayListOf(EntryPoint("http://as.example/manifest.mpd", "application/dash+xml", null))))
        val request = harness.sent(SessionHandlerMessageTypes.START_PLAYBACK_BY_SERVICE_LIST_ENTRY_MESSAGE).single()
        assertFalse(request.containsKey(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
        // the Media Session Handler has assigned "mds-7" and triggers the playback of a request that holds no entry point (nothing is played here)
        val playbackRequest = PlaybackRequest(ArrayList(), ConsumptionRequest(), ArrayList(), "svc-1", mediaDeliverySessionIdentifier = "mds-7")
        harness.send(SessionHandlerMessageTypes.TRIGGER_PLAYBACK, Bundle().apply { putParcelable("playbackRequest", playbackRequest) })
        adapter.getExoPlayerAdapter().eventBus.post(PlaybackStateChangedEvent(mockk<AnalyticsListener.EventTime>(relaxed = true), "READY"))
        shadowOf(Looper.getMainLooper()).idle()
        val states = harness.sent(SessionHandlerMessageTypes.STATUS_MESSAGE)
        assertEquals("READY", states.last().getString("playbackState"))
        assertEquals("mds-7", states.last().getString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
    }
}
