package com.fivegmag.a5gmsmediastreamhandler.streamer

import com.fivegmag.a5gmscommonlibrary.helpers.TransportProtocols
import com.fivegmag.a5gmscommonlibrary.models.EntryPoint
import com.fivegmag.a5gmscommonlibrary.session.StreamingRequest
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.MediaPlayerNotification
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * ProjectTrackers issue 186, case 68fa14da4867: the termination of an uplink media streaming session (TS 26.501 V19.4.0 clause 6.4, steps 3 and 4):
 * the Media Streamer stops, and the uplink transport session is released, which it tells by the status of its M4u transport connection (clause 5.9.2 of
 * TS 26.512 V19.3.0). A stop for another media delivery session is not for this Media Streamer.
 */
class MediaStreamerStopTest {
    private val server = MockWebServer()
    private val notifications = CopyOnWriteArrayList<MediaPlayerNotification>()
    private val sessionId = "8bf9f090-82fd-4686-aa4a-39e6a9381b76"
    private val ingest = "http://dashif.org/ingest/v1.2/interface-1"
    private val direct = Executor { it.run() }

    @Before
    fun start() {
        server.start()
    }

    @After
    fun stop() {
        server.shutdown()
    }

    private fun streamer(executor: Executor = direct) =
        MediaStreamer(capabilities = StreamerCapabilities(protocols = setOf(ingest)), executor = executor).also { s -> s.addNotificationListener { notifications.add(it) } }

    private fun request() = StreamingRequest(arrayListOf(EntryPoint(server.url("/ingest/").toString(), null, null, ingest)), sessionId)

    @Test
    fun case_68fa14da4867_theStopEndsTheSessionOfTheMediaStreamer() {
        server.enqueue(MockResponse().setResponseCode(200))
        val streamer = streamer()
        streamer.handleStreamingRequest(request())
        streamer.stop(sessionId)
        assertEquals(MediaStreamerState.IDLE, streamer.state)
        assertNull(streamer.mediaDeliverySessionIdentifier)
        assertNull(streamer.entryResource)
    }

    @Test
    fun case_68fa14da4867_theStopReleasesTheTransportConnectionAndTellsIt() {
        server.enqueue(MockResponse().setResponseCode(200))
        val streamer = streamer()
        streamer.handleStreamingRequest(request())
        notifications.clear()
        streamer.stop(sessionId)
        val released = notifications.single()
        assertEquals(MediaStreamerNotificationEvents.TRANSPORT_CONNECTION_STATUS_CHANGED, released.event)
        assertEquals(sessionId, released.mediaDeliverySessionId)
        assertEquals(TransportProtocols.TCP, released.transportConnectionStatus!!.transportProtocol)
        assertEquals(0, released.transportConnectionStatus!!.numberOfActivePaths)
    }

    @Test
    fun case_68fa14da4867_aStopForAnotherMediaDeliverySessionLeavesTheSession() {
        server.enqueue(MockResponse().setResponseCode(200))
        val streamer = streamer()
        streamer.handleStreamingRequest(request())
        notifications.clear()
        streamer.stop("another-session")
        assertEquals(MediaStreamerState.ESTABLISHED, streamer.state)
        assertEquals(sessionId, streamer.mediaDeliverySessionIdentifier)
        assertTrue(notifications.isEmpty())
    }

    @Test
    fun case_68fa14da4867_aStopWithoutASessionIsNothing() {
        val streamer = streamer()
        streamer.stop(sessionId)
        streamer.stop()
        assertEquals(MediaStreamerState.IDLE, streamer.state)
        assertTrue(notifications.isEmpty())
    }

    // a stop without a media delivery session identifier is for the session that the Media Streamer serves
    @Test
    fun case_68fa14da4867_aStopWithoutAnIdentifierEndsTheSession() {
        server.enqueue(MockResponse().setResponseCode(200))
        val streamer = streamer()
        streamer.handleStreamingRequest(request())
        streamer.stop()
        assertEquals(MediaStreamerState.IDLE, streamer.state)
    }

    // the request of the Media Streamer Entry that is still on its way is cancelled: its answer is not the establishment of a session that was stopped
    @Test
    fun case_68fa14da4867_aStopWhileTheMediaStreamerEntryIsRequestedCancelsTheRequest() {
        server.enqueue(MockResponse().setResponseCode(200).setHeadersDelay(3, TimeUnit.SECONDS))
        val executor = Executors.newSingleThreadExecutor()
        val streamer = streamer(executor)
        streamer.handleStreamingRequest(request())
        assertEquals(MediaStreamerState.ESTABLISHING, streamer.state)
        // the request is on its way when the server has it
        assertTrue(server.takeRequest(5, TimeUnit.SECONDS) != null)
        streamer.stop(sessionId)
        executor.shutdown()
        assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS))
        assertEquals(MediaStreamerState.IDLE, streamer.state)
        assertNull(streamer.entryResource)
        assertTrue(notifications.none { it.event == MediaStreamerNotificationEvents.STREAMING_ERROR })
    }
}
