package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.DeliveryProtocols
import io.mockk.mockk
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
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
    fun case_09c6e68dfd22_theRequestOfTheManifestKeepsTheUserAgentOfTheMediaStreamHandler() {
        val request = firstRequestOfManifest(null)
        assertTrue(request.getHeader("User-Agent")!!.startsWith("5GMSMediaStreamHandler"))
    }

    @Test
    fun case_09c6e68dfd22_aListWithHttp2OnlyStillReachesAnHttp1_1ServerOverCleartext() {
        val request = firstRequestOfManifest(listOf(DeliveryProtocols.HTTP_2))
        assertTrue(request.requestLine.endsWith("HTTP/1.1"))
    }
}
