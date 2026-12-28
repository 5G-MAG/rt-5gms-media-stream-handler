package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.DeliveryProtocols
import com.fivegmag.a5gmscommonlibrary.session.HostRecord
import io.mockk.mockk
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * ProjectTrackers issues 154, 180, 200 and 404, cases 09c6e68dfd22, c1fbb3cc9138, b240ebae6490 and 93f0f1ce52c1: the requests of the real Media Player
 * go through the HTTP stack that selects the content delivery protocols, and the requests keep the User-Agent of the Media Stream Handler.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ExoPlayerAdapterHttpStackTest {
    private val server = MockWebServer()
    private var adapter: ExoPlayerAdapter? = null

    @After
    fun tearDown() {
        adapter?.destroy()
        server.shutdown()
    }

    private fun firstRequestOfManifest(protocols: List<String>?): okhttp3.mockwebserver.RecordedRequest {
        server.enqueue(MockResponse().setResponseCode(404))
        server.start()
        val player = ExoPlayerAdapter()
        adapter = player
        player.initialize(mockk<androidx.media3.ui.PlayerView>(relaxed = true), RuntimeEnvironment.getApplication())
        player.setDeliveryProtocols(protocols)
        player.attach(server.url("/manifest.mpd").toString(), ContentTypes.DASH, null)
        player.preload(null)
        val request = server.takeRequest(10, TimeUnit.SECONDS)
        assertNotNull("the Media Player did not request the manifest", request)
        return request!!
    }

    @Test
    fun case_09c6e68dfd22_2bad850c0a42_theRequestOfTheManifestKeepsTheUserAgentOfTheMediaStreamHandler() {
        val request = firstRequestOfManifest(null)
        assertTrue(request.getHeader("User-Agent")!!.startsWith("5GMSMediaStreamHandler"))
    }

    // TS 26.512 clause 4.6.1: "The Media Player shall support HTTP/1.1 and may support HTTP/2 and HTTP/3." The Media Player with its default protocols
    // requests the manifest of a server over HTTP/1.1, the version that a server of the Media Delivery System has to speak with it, and with the method GET
    @Test
    fun case_95117c39fbda_theMediaPlayerWithItsDefaultProtocolsRequestsOverHttp1_1() {
        val request = firstRequestOfManifest(null)
        assertTrue(request.requestLine, request.requestLine.endsWith("HTTP/1.1"))
        assertEquals("GET", request.method)
    }

    @Test
    fun case_09c6e68dfd22_aListWithHttp2OnlyStillReachesAnHttp1_1ServerOverCleartext() {
        val request = firstRequestOfManifest(listOf(DeliveryProtocols.HTTP_2))
        assertTrue(request.requestLine.endsWith("HTTP/1.1"))
    }

    // ProjectTrackers issue 149, case c984117586d2: the real Media Player connects to the address of the record for the host name of the Media Entry Point
    @Test
    fun case_c984117586d2_theMediaPlayerConnectsToTheAddressThatTheRecordGivesForTheHostName() {
        server.enqueue(MockResponse().setResponseCode(404))
        server.start()
        val player = ExoPlayerAdapter()
        adapter = player
        player.initialize(mockk<androidx.media3.ui.PlayerView>(relaxed = true), RuntimeEnvironment.getApplication())
        player.setHostRecords(listOf(HostRecord("media.example", arrayListOf("127.0.0.1"))))
        player.attach("http://media.example:${server.port}/manifest.mpd", ContentTypes.DASH, null)
        player.preload(null)
        val request = server.takeRequest(10, TimeUnit.SECONDS)
        assertNotNull("the Media Player did not reach the server by the record", request)
        assertEquals("media.example:${server.port}", request!!.getHeader("Host"))
    }
}
