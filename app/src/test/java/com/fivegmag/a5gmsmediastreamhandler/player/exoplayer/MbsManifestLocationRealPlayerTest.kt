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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A downlink media streaming session that is partly delivered through MBS (TS 26.512 clause 4.14): the real Media3 player plays a live presentation and
 * refreshes its manifest; one MockWebServer is the 5GMSd AS (reference point M4d) and another the Media Server in the MBSTF Client (reference point MBS-7).
 * The Media Session Handler, a stand-in of the harness, tells the Media Stream Handler where the manifest is served now.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class MbsManifestLocationRealPlayerTest {
    private val mediaAs = MockWebServer()
    private val mbsServer = MockWebServer()
    private val asRequests = CopyOnWriteArrayList<RecordedRequest>()
    private val mbsRequests = CopyOnWriteArrayList<RecordedRequest>()
    private val harness = MediaSessionHandlerHarness().start().withRealPlayer()

    // a live presentation of subtitles whose manifest is to be updated every second
    private val manifest = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="dynamic" availabilityStartTime="2026-01-01T00:00:00Z" minimumUpdatePeriod="PT1S" timeShiftBufferDepth="PT60S" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011">
  <Period id="p1" start="PT0S">
    <AdaptationSet id="2" contentType="text" mimeType="application/ttml+xml" lang="en">
      <Role schemeIdUri="urn:mpeg:dash:role:2011" value="main"/>
      <SegmentTemplate timescale="1" duration="2" startNumber="1" media="subs/${'$'}RepresentationID${'$'}/s${'$'}Number${'$'}.ttml"/>
      <Representation id="subs-en" bandwidth="1000"/>
    </AdaptationSet>
  </Period>
</MPD>"""

    private val subtitles = """<?xml version="1.0"?><tt xmlns="http://www.w3.org/ns/ttml" xml:lang="en"><body><div><p begin="0s" end="1s">MBS</p></div></body></tt>"""

    private fun serve(server: MockWebServer, into: CopyOnWriteArrayList<RecordedRequest>) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                into.add(request)
                return when {
                    request.path!!.startsWith("/manifest.mpd") -> MockResponse().setBody(manifest).setHeader("Content-Type", "application/dash+xml")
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
        mediaAs.shutdown()
        mbsServer.shutdown()
    }

    // the clock of the test is simulated: the manifest is refreshed by a timer of the player, which runs when that clock moves on
    private fun passTime() = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))

    private fun manifestRequests(of: List<RecordedRequest>) = of.count { it.path!!.startsWith("/manifest.mpd") }

    private fun waitFor(what: String, found: () -> Boolean) {
        val until = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < until) {
            passTime()
            if (found()) return
            Thread.sleep(50)
        }
        throw AssertionError("the Media Player did not $what; the AS saw ${asRequests.map { it.path }}, the MBS server ${mbsRequests.map { it.path }}")
    }

    // the Media Session Handler tells where the manifest of the media delivery session is served now (UPDATE_MANIFEST_LOCATION)
    private fun manifestIsServedAt(manifestUrl: String, hostedManifestUrl: String?) = harness.send(
        SessionHandlerMessageTypes.UPDATE_MANIFEST_LOCATION,
        Bundle().apply {
            putString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER, "mds-1")
            putString(SessionHandlerBundleKeys.MANIFEST_URL, manifestUrl)
            hostedManifestUrl?.let { putString(SessionHandlerBundleKeys.HOSTED_MANIFEST_URL, it) }
        }
    )

    // TS 26.512 clause 4.14: "If the 5GMSd service is currently available as an MBS User Service, the 5GMSd Client forwards the manifest request to the Media
    // Server in the MBSTF Client via reference point MBS-7; otherwise, it forwards the request to the 5GMSd AS via reference point M4d." The session starts at the
    // 5GMSd AS and its manifest is refreshed there; the service becomes available as an MBS User Service and the refresh goes to the Media Server in the MBSTF
    // Client (the 5GMSd AS is not asked again); the service leaves MBS and the refresh goes back to the 5GMSd AS
    @Test
    fun case_356831e73d7e_theManifestIsRequestedFromTheMediaServerOfTheMbsClientWhileTheServiceIsAnMbsUserServiceAndFromTheAsOtherwise() {
        serve(mediaAs, asRequests)
        serve(mbsServer, mbsRequests)
        val asManifest = mediaAs.url("/manifest.mpd").toString()
        val hostedManifest = mbsServer.url("/manifest.mpd").toString()
        val playbackRequest = PlaybackRequest(
            arrayListOf(EntryPoint(asManifest, ContentTypes.DASH, null)), ConsumptionRequest(), ArrayList(), "stream-1", mediaDeliverySessionIdentifier = "mds-1"
        )
        harness.send(SessionHandlerMessageTypes.TRIGGER_PLAYBACK, Bundle().apply { putParcelable("playbackRequest", playbackRequest) })
        waitFor("refresh the manifest at the 5GMSd AS") { manifestRequests(asRequests) >= 2 }
        assertEquals(0, manifestRequests(mbsRequests))

        manifestIsServedAt(asManifest, hostedManifest)
        waitFor("refresh the manifest at the MBSTF Client") { manifestRequests(mbsRequests) >= 2 }
        val atTheAs = manifestRequests(asRequests)
        repeat(10) {
            passTime()
            Thread.sleep(100)
        }
        assertTrue("the 5GMSd AS is not asked for the manifest while the service is an MBS User Service", manifestRequests(asRequests) <= atTheAs + 1)

        manifestIsServedAt(asManifest, null)
        val atTheMbs = manifestRequests(mbsRequests)
        waitFor("go back to the 5GMSd AS") { manifestRequests(asRequests) >= atTheAs + 3 }
        assertTrue(manifestRequests(mbsRequests) <= atTheMbs + 1)
    }
}
