package com.fivegmag.a5gmsmediastreamhandler.service

import android.os.Bundle
import android.os.Looper
import android.os.Message
import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerStates
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerEvents
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmsmediastreamhandler.controller.IConsumptionReportingController
import com.fivegmag.a5gmsmediastreamhandler.controller.IQoEMetricsReportingController
import com.fivegmag.a5gmsmediastreamhandler.controller.ISessionController
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.IExoPlayerAdapter
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The Media Session Handler stops the Media Player when the media delivery session ends (step 16 of clause 5.12.3 of TS 26.501, the same step in
 * clauses 5.6.1 and 5.10.3): the Media Session Handler controls the Media Player through reference point M11d (clause 13.2.1 of TS 26.512), and the
 * method that ends playback is reset() (clause 13.2.3.8). The Media Session Handler tells the Media Stream Handler that it ended the session with
 * the notification SESSION_HANDLING_TERMINATED, which the Media Stream Handler answers by resetting the Media Player of that session.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class SessionTerminationStopsMediaPlayerUnitTest {
    private val player = mockk<IExoPlayerAdapter>(relaxed = true).also { every { it.getMediaPlayerState() } returns MediaPlayerStates.PLAYING }
    private val stopper = SessionTerminationStopsMediaPlayer(player)
    private val terminated = mutableListOf<String?>()
    private val handler = IncomingMessageHandler().also {
        it.initialize(mockk<IConsumptionReportingController>(relaxed = true), mockk<IQoEMetricsReportingController>(relaxed = true), mockk<ISessionController>(relaxed = true))
        it.onSessionHandlingTerminated = { sessionId -> terminated.add(sessionId) }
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

    @Test
    fun case_746cb599faf8_theTerminationOfTheSessionReachesTheHookWithTheSession() {
        send(SessionHandlerEvents.Notification.SESSION_HANDLING_TERMINATED, "session-1")
        assertEquals(listOf<String?>("session-1"), terminated)
    }

    @Test
    fun case_746cb599faf8_anotherNotificationIsNotTheEndOfASession() {
        send(SessionHandlerEvents.Notification.SESSION_HANDLING_ACTIVATED, "session-1")
        send(SessionHandlerEvents.Error.ERROR_SESSION_HANDLING, "session-1")
        assertEquals(emptyList<String?>(), terminated)
    }

    @Test
    fun case_746cb599faf8_theMediaPlayerOfTheSessionIsReset() {
        stopper.onSessionTerminated("session-1")
        verify(exactly = 1) { player.reset("session-1", false) }
    }

    @Test
    fun case_746cb599faf8_aMediaPlayerThatIsNotInitialisedIsLeftAlone() {
        every { player.getMediaPlayerState() } returns MediaPlayerStates.IDLE
        stopper.onSessionTerminated("session-1")
        verify(exactly = 0) { player.reset(any(), any()) }
    }

    @Test
    fun case_746cb599faf8_aMediaPlayerOfAnotherSessionIsLeftAlone() {
        every { player.reset("session-1", false) } throws IllegalArgumentException("the media delivery session session-1 is not the one of this Media Player")
        stopper.onSessionTerminated("session-1") // does not throw
        verify(exactly = 1) { player.reset("session-1", false) }
    }

    @Test
    fun case_746cb599faf8_aNotificationWithoutASessionIsIgnored() {
        stopper.onSessionTerminated(null)
        stopper.onSessionTerminated("")
        verify(exactly = 0) { player.reset(any(), any()) }
    }
}
