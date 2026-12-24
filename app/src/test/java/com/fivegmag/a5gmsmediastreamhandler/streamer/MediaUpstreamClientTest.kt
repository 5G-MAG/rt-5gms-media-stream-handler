package com.fivegmag.a5gmsmediastreamhandler.streamer

import com.fivegmag.a5gmscommonlibrary.models.EntryPoint
import com.fivegmag.a5gmscommonlibrary.session.StreamingRequest
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.MediaPlayerNotification
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/** The Media Capturing and Media Encoder(s) of the UE, as the tests have them: a source that gives the objects that the test tells it to */
private class FakeMediaSource : MediaSource {
    var started = 0
    var stopped = 0
    private var sink: ((MediaObject) -> Unit)? = null

    override fun start(sink: (MediaObject) -> Unit) {
        started += 1
        this.sink = sink
    }

    override fun stop() {
        stopped += 1
    }

    fun emit(vararg objects: MediaObject) = objects.forEach { sink!!(it) }
}

/**
 * Uplink media streaming by the Media Upstream Client of the Media Streamer (TS 26.501 V19.4.0 clause 4.3.2: it "encapsulates encoded media data and pushes
 * it upstream to the 5GMSu AS in real time or non-real time"), ProjectTrackers issues 170, 186 and 20, cases cbc4b7c24aa0, 815be317ebdc and d63fc1ce76c4.
 * The Media Capturing and the Media Encoder(s) are a fake source here (a real camera or encoder needs a device); the 5GMSu AS is a local HTTP server.
 */
class MediaUpstreamClientTest {
    private val server = MockWebServer()
    private val notifications = CopyOnWriteArrayList<MediaPlayerNotification>()
    private val sessionId = "8bf9f090-82fd-4686-aa4a-39e6a9381b76"
    private val ingest = "http://dashif.org/ingest/v1.2/interface-1"
    private val direct = Executor { it.run() }
    private val source = FakeMediaSource()
    private val init = MediaObject("init.mp4", "video/mp4", byteArrayOf(1, 2, 3))

    @Before
    fun start() {
        server.start()
    }

    @After
    fun stop() {
        server.shutdown()
    }

    private fun streamer() = MediaStreamer(executor = direct).also { s -> s.addNotificationListener { notifications.add(it) } }

    private fun request(entry: EntryPoint = EntryPoint(server.url("/ingest/").toString(), null, null, ingest)) = StreamingRequest(arrayListOf(entry), sessionId)

    private fun established(streamer: MediaStreamer = streamer()): MediaStreamer {
        server.enqueue(MockResponse().setResponseCode(200))
        streamer.handleStreamingRequest(request())
        assertEquals(MediaStreamerState.ESTABLISHED, streamer.state)
        server.takeRequest(5, TimeUnit.SECONDS)
        return streamer
    }

    // by default the Media Streamer handles the contribution protocol of table 10.4.1-1 of TS 26.512 V19.3.0
    @Test
    fun case_d63fc1ce76c4_theMediaStreamerHandlesTheContributionProtocolByDefault() {
        val entry = EntryPoint("https://as.example/ingest/", null, null, ingest)
        assertEquals(entry, MediaStreamerEntries.select(listOf(entry), StreamerCapabilities.DEFAULT))
    }

    @Test
    fun case_cbc4b7c24aa0_anObjectOfTheMediaSourceIsPostedBelowTheUrlOfTheMediaStreamerEntry() {
        val streamer = established()
        streamer.startStreaming(source)
        server.enqueue(MockResponse().setResponseCode(200))
        source.emit(init)
        val received = server.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull("the object was not sent", received)
        assertEquals("POST", received!!.method)
        assertEquals("/ingest/init.mp4", received.path)
        assertEquals("video/mp4", received.getHeader("Content-Type"))
        assertEquals(listOf<Byte>(1, 2, 3), received.body.readByteArray().toList())
    }

    // clause 10.1A: every media request cites the media delivery session
    @Test
    fun case_cbc4b7c24aa0_theObjectCitesTheMediaDeliverySessionAndIdentifiesTheMediaStreamHandler() {
        val streamer = established()
        streamer.startStreaming(source)
        server.enqueue(MockResponse().setResponseCode(200))
        source.emit(init)
        val received = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("sid=\"$sessionId\"", received.getHeader("CMCD-Session"))
        assertTrue(received.getHeader("User-Agent")!!.startsWith("5GMSMediaStreamHandler/"))
    }

    @Test
    fun case_cbc4b7c24aa0_theObjectsAreSentInTheOrderTheSourceGivesThem() {
        val streamer = established()
        streamer.startStreaming(source)
        repeat(3) { server.enqueue(MockResponse().setResponseCode(200)) }
        source.emit(init, MediaObject("seg/1.m4s", "video/iso.segment", byteArrayOf(4)), MediaObject("seg/2.m4s", "video/iso.segment", byteArrayOf(5)))
        assertEquals(listOf("/ingest/init.mp4", "/ingest/seg/1.m4s", "/ingest/seg/2.m4s"), (1..3).map { server.takeRequest(5, TimeUnit.SECONDS)!!.path })
    }

    // the URL of a Media Streamer Entry may lack the closing slash
    @Test
    fun case_cbc4b7c24aa0_anEntryUrlWithoutAClosingSlashIsTheDirectoryOfTheObjects() {
        server.enqueue(MockResponse().setResponseCode(200))
        val streamer = streamer()
        streamer.handleStreamingRequest(request(EntryPoint(server.url("/ingest/live").toString(), null, null, ingest)))
        server.takeRequest(5, TimeUnit.SECONDS)
        streamer.startStreaming(source)
        server.enqueue(MockResponse().setResponseCode(200))
        source.emit(init)
        assertEquals("/ingest/live/init.mp4", server.takeRequest(5, TimeUnit.SECONDS)!!.path)
    }

    // clause 5.1: upon successful session establishment the Media Streamer begins uplink media streaming
    @Test
    fun case_815be317ebdc_aSourceThatWasGivenBeforeTheEstablishmentStartsWhenTheSessionIsEstablished() {
        val streamer = streamer()
        streamer.startStreaming(source)
        assertEquals(0, source.started)
        server.enqueue(MockResponse().setResponseCode(200))
        streamer.handleStreamingRequest(request())
        assertEquals(1, source.started)
        assertEquals(MediaStreamerState.STREAMING, streamer.state)
        assertEquals(1, notifications.count { it.event == MediaStreamerNotificationEvents.STREAMING_STARTED && it.mediaDeliverySessionId == sessionId })
    }

    @Test
    fun case_815be317ebdc_aSourceGivenToAnEstablishedSessionStartsAtOnce() {
        val streamer = established()
        streamer.startStreaming(source)
        assertEquals(1, source.started)
        assertEquals(MediaStreamerState.STREAMING, streamer.state)
    }

    @Test
    fun case_815be317ebdc_aSessionThatIsNotEstablishedDoesNotStartTheSource() {
        server.enqueue(MockResponse().setResponseCode(404))
        val streamer = streamer()
        streamer.startStreaming(source)
        streamer.handleStreamingRequest(request())
        assertEquals(0, source.started)
        assertEquals(MediaStreamerState.ERRORED, streamer.state)
    }

    // the contribution protocol is the one that the Media Streamer Entry names: an entry that has only a media type gives no way to stream
    @Test
    fun case_d63fc1ce76c4_anEntryThatNamesNoContributionProtocolStartsNoStreaming() {
        server.enqueue(MockResponse().setResponseCode(200))
        val streamer = MediaStreamer(capabilities = StreamerCapabilities(contentTypes = setOf("application/dash+xml")), executor = direct)
            .also { s -> s.addNotificationListener { notifications.add(it) } }
        streamer.handleStreamingRequest(request(EntryPoint(server.url("/m.mpd").toString(), "application/dash+xml", null)))
        streamer.startStreaming(source)
        assertEquals(0, source.started)
        assertEquals(MediaStreamerErrorReasons.ERROR_UNSUPPORTED_MEDIA_STREAMER_ENTRY, notifications.single { it.event == MediaStreamerNotificationEvents.STREAMING_ERROR }.errorReason)
    }

    @Test
    fun case_cbc4b7c24aa0_anAnswerThatIsNotASuccessEndsTheStreamingWithATransferError() {
        val streamer = established()
        streamer.startStreaming(source)
        server.enqueue(MockResponse().setResponseCode(500))
        source.emit(init)
        server.takeRequest(5, TimeUnit.SECONDS)
        assertEquals(MediaStreamerState.ERRORED, streamer.state)
        assertEquals(1, source.stopped)
        assertEquals(MediaStreamerErrorReasons.ERROR_M4U_TRANSFER, notifications.single { it.event == MediaStreamerNotificationEvents.STREAMING_ERROR }.errorReason)
        // what the source gives after the error is not sent
        source.emit(MediaObject("seg/1.m4s", "video/iso.segment", byteArrayOf(4)))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun case_cbc4b7c24aa0_theStopEndsTheSourceAndWhatItGivesAfterwardsIsNotSent() {
        val streamer = established()
        streamer.startStreaming(source)
        streamer.stop(sessionId)
        assertEquals(1, source.stopped)
        assertEquals(1, notifications.count { it.event == MediaStreamerNotificationEvents.STREAMING_STOPPED && it.mediaDeliverySessionId == sessionId })
        server.enqueue(MockResponse().setResponseCode(200))
        source.emit(init)
        assertEquals(1, server.requestCount)
        assertNull(server.takeRequest(200, TimeUnit.MILLISECONDS))
    }

    @Test
    fun case_cbc4b7c24aa0_aStopThatIsNotForTheSessionLeavesTheStreaming() {
        val streamer = established()
        streamer.startStreaming(source)
        streamer.stop("another-session")
        assertEquals(0, source.stopped)
        assertEquals(MediaStreamerState.STREAMING, streamer.state)
    }

    // the name of an object cannot lead out of the directory of the Media Streamer Entry
    @Test
    fun case_cbc4b7c24aa0_theNameOfAnObjectStaysBelowTheEntry() {
        for (name in listOf("", "../x.mp4", "a/../../x.mp4", "./x.mp4", "a//b.mp4", "/x.mp4")) {
            assertFalse(name, runCatching { MediaObject(name, "video/mp4", ByteArray(0)) }.isSuccess)
        }
        assertTrue(runCatching { MediaObject("a/b-1.m4s", "video/iso.segment", ByteArray(0)) }.isSuccess)
    }
}
