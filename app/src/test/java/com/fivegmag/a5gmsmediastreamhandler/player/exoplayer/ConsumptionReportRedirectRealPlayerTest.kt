package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fasterxml.jackson.databind.ObjectMapper
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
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
 * The Media Player Entry of a consumption report, for a presentation that the 5GMSd AS serves behind an HTTP redirect: the real Media3 player follows the
 * redirect of a MockWebServer and the consumption report that the Media Stream Handler gives the Media Session Handler (CONSUMPTION_REPORT) is read.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class ConsumptionReportRedirectRealPlayerTest {
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val harness = MediaSessionHandlerHarness().start().withRealPlayer()

    private val manifest = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011" mediaPresentationDuration="PT600S">
  <Period id="p1">
    <AdaptationSet id="2" contentType="text" mimeType="application/ttml+xml" lang="en">
      <Role schemeIdUri="urn:mpeg:dash:role:2011" value="main"/>
      <SegmentTemplate timescale="1" duration="2" startNumber="1" media="subs/${'$'}RepresentationID${'$'}/s${'$'}Number${'$'}.ttml"/>
      <Representation id="subs-en" bandwidth="1000"/>
    </AdaptationSet>
  </Period>
</MPD>"""

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.add(request)
                return when {
                    request.path == "/manifest.mpd" -> MockResponse().setResponseCode(302).setHeader("Location", "/dyn/manifest.mpd")
                    request.path == "/plain/manifest.mpd" || request.path == "/dyn/manifest.mpd" ->
                        MockResponse().setBody(manifest).setHeader("Content-Type", "application/dash+xml")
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

    private fun exoPlayer(): ExoPlayer {
        val adapter = harness.adapter.getExoPlayerAdapter()
        return adapter.javaClass.getDeclaredField("playerInstance").also { it.isAccessible = true }.get(adapter) as ExoPlayer
    }

    // the Media Session Handler asks the player to play the entry point and, once the manifest is read, for a consumption report
    private fun consumptionReportAfterPlaying(path: String): String {
        val playbackRequest = PlaybackRequest(
            arrayListOf(EntryPoint(server.url(path).toString(), ContentTypes.DASH, null)), ConsumptionRequest(), ArrayList(), "stream-1", "mds-1"
        )
        harness.send(SessionHandlerMessageTypes.TRIGGER_PLAYBACK, Bundle().apply { putParcelable("playbackRequest", playbackRequest) })
        val until = System.currentTimeMillis() + 20_000
        while (exoPlayer().currentTracks.groups.none { it.type == C.TRACK_TYPE_TEXT }) {
            check(System.currentTimeMillis() < until) { "the Media Player did not read the manifest; the requests were ${requests.map { it.path }}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(50)
        }
        harness.send(
            SessionHandlerMessageTypes.GET_CONSUMPTION_REPORT,
            Bundle().apply { putParcelable("consumptionRequest", ConsumptionRequest()) }
        )
        val report = harness.sent(SessionHandlerMessageTypes.CONSUMPTION_REPORT).single().getString("consumptionReport")!!
        return ObjectMapper().readTree(report).get("mediaPlayerEntry").asText()
    }

    // TS 26.512 clause 11.3.3.1: "The mediaPlayerEntry property shall be populated with the URL of the Media Player Entry (e.g., a MPD resource or a document
    // pointing to the MPD resource) that was retrieved at reference point M4d after following any HTTP redirects." The 5GMSd AS answers the request of the
    // entry point with a redirect; the player follows it and the report has the URL that it was redirected to
    @Test
    fun case_1112377d2dd5_d1c785df8906_theMediaPlayerEntryOfAReportIsTheUrlThatWasRetrievedAfterFollowingTheHttpRedirect() {
        assertEquals(server.url("/dyn/manifest.mpd").toString(), consumptionReportAfterPlaying("/manifest.mpd"))
        assertEquals(listOf("/manifest.mpd", "/dyn/manifest.mpd"), requests.map { it.path }.take(2))
    }

    // without a redirect the URL that was retrieved is the one of the entry point
    @Test
    fun case_1112377d2dd5_d1c785df8906_theMediaPlayerEntryOfAReportWithoutARedirectIsTheUrlOfTheEntryPoint() {
        assertEquals(server.url("/plain/manifest.mpd").toString(), consumptionReportAfterPlaying("/plain/manifest.mpd"))
    }
}
