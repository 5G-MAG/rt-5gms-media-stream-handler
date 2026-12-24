package com.fivegmag.a5gmsmediastreamhandler.streamer

import com.fivegmag.a5gmscommonlibrary.helpers.DeliveryProtocols
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents
import com.fivegmag.a5gmscommonlibrary.helpers.TransportProtocols
import com.fivegmag.a5gmscommonlibrary.models.DynamicPolicyInvocationConfiguration
import com.fivegmag.a5gmscommonlibrary.models.EntryPoint
import com.fivegmag.a5gmscommonlibrary.models.NetworkAssistanceConfiguration
import com.fivegmag.a5gmscommonlibrary.models.PolicyTemplateBinding
import com.fivegmag.a5gmscommonlibrary.session.StreamingRequest
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.MediaPlayerNotification
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * ProjectTrackers issue 191 (uplink media streaming, Media Stream Handler), cases 0b7f2b51dc35, 59708a4fe75a, eee39e30a321 and a16c85a9f7ad: the Media
 * Streamer establishes an uplink media streaming session with the 5GMSu AS at reference point M4u (TS 26.512 V19.3.0 clause 5.6.1) and tells the status
 * of its M4u transport connections (clause 5.9.2). The 5GMSu AS is a local HTTP server.
 */
class MediaStreamerEstablishmentTest {
    private val server = MockWebServer()
    private val notifications = ArrayList<MediaPlayerNotification>()
    private val sessionId = "8bf9f090-82fd-4686-aa4a-39e6a9381b76"

    // the requests run on the calling thread, so that the test sees the outcome as soon as the call returns
    private val direct = Executor { it.run() }
    private val ingest = "http://dashif.org/ingest/v1.2/interface-1"

    @Before
    fun start() {
        server.start()
    }

    @After
    fun stop() {
        server.shutdown()
    }

    private fun streamer(capabilities: StreamerCapabilities = StreamerCapabilities(protocols = setOf(ingest))) =
        MediaStreamer(capabilities = capabilities, executor = direct).also { s -> s.addNotificationListener { notifications.add(it) } }

    private fun request(vararg entries: EntryPoint, protocols: List<String>? = null) =
        StreamingRequest(ArrayList(entries.toList()), sessionId, deliveryProtocols = protocols?.let { ArrayList(it) })

    private fun entryAt(path: String) = EntryPoint(server.url(path).toString(), null, null, ingest)

    // TS 26.512 V19.3.0 clause 5.1: the QoS policy and the support for AF-based network assistance accessed at M5u are further passed to the Media Streamer
    @Test
    fun case_94053c7ead2b_theMediaStreamerKeepsThePolicyAndNetworkAssistanceConfigurationsOfTheRequest() {
        server.enqueue(MockResponse().setResponseCode(200))
        server.enqueue(MockResponse().setResponseCode(200))
        val policy = DynamicPolicyInvocationConfiguration(
            arrayListOf("https://maf.example/dp/"), arrayListOf(PolicyTemplateBinding("gold", "pt1")), arrayListOf("SDF_METHOD_5_TUPLE")
        )
        val assistance = NetworkAssistanceConfiguration(arrayListOf("https://maf.example/na/"))
        val streamer = streamer()
        assertNull(streamer.dynamicPolicyInvocationConfiguration)
        assertNull(streamer.networkAssistanceConfiguration)
        streamer.handleStreamingRequest(
            StreamingRequest(arrayListOf(entryAt("/ingest/entry")), sessionId, dynamicPolicyInvocationConfiguration = policy, networkAssistanceConfiguration = assistance)
        )
        assertEquals(policy, streamer.dynamicPolicyInvocationConfiguration)
        assertEquals(assistance, streamer.networkAssistanceConfiguration)
        // the next session is served with its own information: a request without them leaves none behind
        streamer.handleStreamingRequest(request(entryAt("/ingest/entry")))
        assertNull(streamer.dynamicPolicyInvocationConfiguration)
        assertNull(streamer.networkAssistanceConfiguration)
    }

    // TS 26.512 V19.3.0 clause 5.6.1: "The Media Streamer shall send an HTTP GET message to the 5GMSu AS including the URL of the Media Streamer Entry resource."
    @Test
    fun case_eee39e30a321_theMediaStreamerSendsAnHttpGetForTheUrlOfTheMediaStreamerEntry() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("entry"))
        streamer().handleStreamingRequest(request(entryAt("/ingest/entry")))
        val received = server.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull("the Media Streamer sent no request", received)
        assertEquals("GET", received!!.method)
        assertEquals("/ingest/entry", received.path)
    }

    // clause 5.6.1: "On success, the 5GMSu AS shall respond with a 200 (OK) message that includes the requested Media Streamer Entry resource."
    @Test
    fun case_eee39e30a321_theMediaStreamerEntryResourceOfA200AnswerIsKept() {
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("{\"a\":1}"))
        val streamer = streamer()
        streamer.handleStreamingRequest(request(entryAt("/ingest/entry")))
        val resource = streamer.entryResource
        assertNotNull(resource)
        assertEquals(server.url("/ingest/entry").toString(), resource!!.url)
        assertEquals("application/json", resource.contentType)
        assertEquals("{\"a\":1}", String(resource.body))
        assertEquals(MediaStreamerState.ESTABLISHED, streamer.state)
    }

    @Test
    fun case_0b7f2b51dc35_theUplinkMediaStreamingSessionIsEstablishedWhenTheAsAnswersWith200() {
        server.enqueue(MockResponse().setResponseCode(200))
        val streamer = streamer()
        assertEquals(MediaStreamerState.IDLE, streamer.state)
        streamer.handleStreamingRequest(request(entryAt("/ingest/")))
        assertEquals(MediaStreamerState.ESTABLISHED, streamer.state)
        assertEquals(sessionId, streamer.mediaDeliverySessionIdentifier)
    }

    @Test
    fun case_0b7f2b51dc35_anAnswerOtherThan200LeavesNoSessionAndIsAnError() {
        server.enqueue(MockResponse().setResponseCode(404))
        val streamer = streamer()
        streamer.handleStreamingRequest(request(entryAt("/ingest/")))
        assertEquals(MediaStreamerState.ERRORED, streamer.state)
        assertNull(streamer.entryResource)
        val error = notifications.single { it.event == MediaStreamerNotificationEvents.STREAMING_ERROR }
        assertEquals(sessionId, error.mediaDeliverySessionId)
        assertEquals(MediaStreamerErrorReasons.ERROR_MEDIA_STREAMER_ENTRY_NOT_FOUND, error.errorReason)
    }

    @Test
    fun case_0b7f2b51dc35_anAnswerThatIsNeitherA200NorANotFoundIsATransferError() {
        server.enqueue(MockResponse().setResponseCode(503))
        val streamer = streamer()
        streamer.handleStreamingRequest(request(entryAt("/ingest/")))
        assertEquals(MediaStreamerErrorReasons.ERROR_M4U_TRANSFER, notifications.single { it.event == MediaStreamerNotificationEvents.STREAMING_ERROR }.errorReason)
    }

    @Test
    fun case_0b7f2b51dc35_aServerThatCannotBeReachedIsATransferError() {
        val url = server.url("/ingest/").toString()
        server.shutdown()
        val streamer = streamer()
        streamer.handleStreamingRequest(request(EntryPoint(url, null, null, ingest)))
        assertEquals(MediaStreamerState.ERRORED, streamer.state)
        assertEquals(MediaStreamerErrorReasons.ERROR_M4U_TRANSFER, notifications.single { it.event == MediaStreamerNotificationEvents.STREAMING_ERROR }.errorReason)
    }

    // clause 5.6.1: "To initiate uplink media streaming, the Media Streamer receives the URL of a Media Streamer Entry from the 5GMSu-Aware Application"
    @Test
    fun case_59708a4fe75a_theMediaStreamerEntryThatIsRequestedIsTheOneThatTheStreamerSelectsFromTheRequest() {
        server.enqueue(MockResponse().setResponseCode(200))
        val unsupported = EntryPoint(server.url("/other").toString(), null, null, "urn:example:other-protocol")
        streamer().handleStreamingRequest(request(unsupported, entryAt("/ingest/entry")))
        assertEquals("/ingest/entry", server.takeRequest(5, TimeUnit.SECONDS)!!.path)
        assertEquals(1, server.requestCount)
    }

    // TS 26.512 V19.3.0 clause 10.1A: "All media requests addressed by the Media Stream Handler (Media Player or Media Streamer) to the 5GMS AS at reference point M4 shall cite a media delivery session identifier"
    @Test
    fun case_eee39e30a321_theRequestCitesTheMediaDeliverySessionInTheCmcdSessionHeader() {
        server.enqueue(MockResponse().setResponseCode(200))
        streamer().handleStreamingRequest(request(entryAt("/ingest/entry")))
        assertEquals("sid=\"$sessionId\"", server.takeRequest(5, TimeUnit.SECONDS)!!.getHeader("CMCD-Session"))
    }

    // clause 6.2.3.2.1: the Media Stream Handler identifies itself with a User-Agent that has the product token 5GMSMediaStreamHandler and a version
    @Test
    fun case_eee39e30a321_theRequestIdentifiesTheMediaStreamHandlerInTheUserAgent() {
        server.enqueue(MockResponse().setResponseCode(200))
        streamer().handleStreamingRequest(request(entryAt("/ingest/entry")))
        val agent = server.takeRequest(5, TimeUnit.SECONDS)!!.getHeader("User-Agent")!!
        assertTrue(agent, agent.startsWith("5GMSMediaStreamHandler/"))
    }

    // clause 5.9.2: "The Media Streamer should inform the 5GMSu-Aware Application and the Media Session Handler using reference point M7u and M11u notifications
    // respectively about changes to the status of reference point M4u transport connections."
    @Test
    fun case_a16c85a9f7ad_theInitialEstablishmentOfTheM4uTransportConnectionIsNotified() {
        server.enqueue(MockResponse().setResponseCode(200))
        streamer().handleStreamingRequest(request(entryAt("/ingest/entry")))
        val changed = notifications.single { it.event == MediaPlayerNotificationEvents.TRANSPORT_CONNECTION_STATUS_CHANGED }
        assertEquals(sessionId, changed.mediaDeliverySessionId)
        assertEquals(TransportProtocols.TCP, changed.transportConnectionStatus!!.transportProtocol)
        assertEquals(1, changed.transportConnectionStatus!!.numberOfActivePaths)
    }

    @Test
    fun case_a16c85a9f7ad_aListenerThatWasRemovedGetsNoMoreNotifications() {
        server.enqueue(MockResponse().setResponseCode(200))
        val seen = ArrayList<MediaPlayerNotification>()
        val listener = com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.MediaPlayerNotificationListener { seen.add(it) }
        val streamer = streamer()
        streamer.addNotificationListener(listener)
        streamer.removeNotificationListener(listener)
        streamer.handleStreamingRequest(request(entryAt("/ingest/entry")))
        assertEquals(emptyList<MediaPlayerNotification>(), seen)
        assertTrue(notifications.isNotEmpty())
    }

    @Test
    fun case_0b7f2b51dc35_withoutAMediaStreamerEntryTheStreamerCanUseNoSessionIsEstablishedAndTheErrorIsNotified() {
        val streamer = streamer()
        streamer.handleStreamingRequest(request(EntryPoint(server.url("/x").toString(), null, null, "urn:example:other-protocol")))
        assertEquals(0, server.requestCount)
        assertEquals(MediaStreamerState.ERRORED, streamer.state)
        assertEquals(MediaStreamerErrorReasons.ERROR_UNSUPPORTED_MEDIA_STREAMER_ENTRY, notifications.single { it.event == MediaStreamerNotificationEvents.STREAMING_ERROR }.errorReason)
    }

    // clause 5.9.2 and 4.9.1A: the content delivery protocols that the 3GPP Service URL suggests are offered; HTTP/2 only where TLS negotiates it
    @Test
    fun case_59708a4fe75a_aSuggestionOfHttp2OnlyStillReachesAnHttp1_1ServerOverCleartext() {
        server.enqueue(MockResponse().setResponseCode(200))
        streamer().handleStreamingRequest(request(entryAt("/ingest/entry"), protocols = listOf(DeliveryProtocols.HTTP_2)))
        assertTrue(server.takeRequest(5, TimeUnit.SECONDS)!!.requestLine.endsWith("HTTP/1.1"))
    }
}
