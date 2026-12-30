package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.models.EntryPoint
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
import com.fivegmag.a5gmsmediastreamhandler.MediaSessionHandlerHarness
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The properties of the manifest that the Media Stream Handler passes to the Media Session Handler at reference point M11d are those of the manifest of each
 * media delivery session (TS 26.501 clause 5.2.3: "The Media Player notifies the Media Session Handler about the MPD."): the Media Player of the
 * application is initialized once and plays one media delivery session after another.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class ManifestNotificationPerSessionTest {
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val harness = MediaSessionHandlerHarness().start().withRealPlayer()

    private fun manifest(durationSeconds: Int) = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011" mediaPresentationDuration="PT${durationSeconds}S">
  <Period id="p1">
    <AdaptationSet id="2" contentType="text" mimeType="application/ttml+xml" lang="en">
      <Role schemeIdUri="urn:mpeg:dash:role:2011" value="main"/>
      <SegmentTemplate timescale="1" duration="2" startNumber="1" media="subs/${'$'}RepresentationID${'$'}/s${'$'}Number${'$'}.ttml"/>
      <Representation id="subs-en" bandwidth="1000"/>
    </AdaptationSet>
  </Period>
</MPD>"""

    private val subtitles = """<?xml version="1.0"?><tt xmlns="http://www.w3.org/ns/ttml" xml:lang="en"><body><div><p begin="0s" end="1s">M11d</p></div></body></tt>"""

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.add(request)
                return when {
                    request.path!!.startsWith("/first.mpd") -> MockResponse().setBody(manifest(600)).setHeader("Content-Type", "application/dash+xml")
                    request.path!!.startsWith("/second.mpd") -> MockResponse().setBody(manifest(120)).setHeader("Content-Type", "application/dash+xml")
                    request.path!!.startsWith("/subs/") -> MockResponse().setBody(subtitles).setHeader("Content-Type", "application/ttml+xml")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        harness.stop()
        server.shutdown()
    }

    private fun triggerPlayback(path: String, mediaDeliverySessionId: String) {
        val playbackRequest = PlaybackRequest(
            arrayListOf(EntryPoint(server.url(path).toString(), ContentTypes.DASH, null)), ConsumptionRequest(), ArrayList(), "stream-1",
            mediaDeliverySessionIdentifier = mediaDeliverySessionId
        )
        harness.send(SessionHandlerMessageTypes.TRIGGER_PLAYBACK, Bundle().apply { putParcelable("playbackRequest", playbackRequest) })
    }

    private fun waitFor(what: String, found: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (found()) return
            Thread.sleep(50)
        }
        throw AssertionError("the Media Player did not $what; the requests were ${requests.map { it.path }}")
    }

    // TS 26.501 clause 5.2.3: "10: The Media Player notifies the Media Session Handler about the MPD. The notification may contain parameters from the MPD."
    // Two media delivery sessions follow each other on the same Media Player: each has its own manifest, which the Media Session Handler is told about with
    // the media delivery session that it belongs to
    @Test
    fun case_a485b093f8ac_6b1b82a1ea4b_everyMediaDeliverySessionHasItsManifestPassedToTheMediaSessionHandler() {
        triggerPlayback("/first.mpd", "mds-1")
        waitFor("have the first manifest processed") { harness.sent(SessionHandlerMessageTypes.MANIFEST_NOTIFICATION).isNotEmpty() }
        triggerPlayback("/second.mpd", "mds-2")
        waitFor("have the second manifest processed") { requests.any { it.path!!.startsWith("/second.mpd") } }
        // what is in flight arrives
        Thread.sleep(500)
        shadowOf(Looper.getMainLooper()).idle()
        val notifications = harness.sent(SessionHandlerMessageTypes.MANIFEST_NOTIFICATION)
        assertEquals(listOf("mds-1", "mds-2"), notifications.map { it.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER) })
        assertEquals(listOf(600_000L, 120_000L), notifications.map { it.getLong(SessionHandlerBundleKeys.MPD_DURATION_MS) })
    }
}
