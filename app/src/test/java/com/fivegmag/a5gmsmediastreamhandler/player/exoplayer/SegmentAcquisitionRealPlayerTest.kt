package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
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
import okio.Buffer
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
 * How the Media Player takes the media of a presentation from the 5GMSd AS at reference point M4d once the Media Session Handler has asked it to play
 * (TRIGGER_PLAYBACK): the initialization information, the media Segments that the manifest lists, and what the player does with them. The AS is a
 * MockWebServer, the player is the real Media3 player of the Media Stream Handler, and the presentation has two Periods, each with its own
 * initialization Segment; its streams are subtitles in TTML (ISO BMFF, the CMAF encapsulation), which a player without the decoders of a device plays.
 * The steps are those of the procedure of clause 5.12.4 of TS 26.501 for the unicast alternative (the 5GMSd AS); the alternative of the local Media
 * Server of the MBS Client is the delivery by 5MBS, which is not in this change.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class SegmentAcquisitionRealPlayerTest {
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val harness = MediaSessionHandlerHarness().start().withRealPlayer()
    private val cues = CopyOnWriteArrayList<String>()

    // the manifest of the test that has the media in two data networks, when it is the one that is served
    private var twoNetworks: String? = null

    // two Periods of four seconds, each with the initialization Segment and the two media Segments of its Representation
    private val manifest = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011" mediaPresentationDuration="PT8S">
  <Period id="p1" start="PT0S" duration="PT4S">
    <AdaptationSet id="1" contentType="text" mimeType="application/mp4" codecs="stpp.ttml.im1t" lang="en">
      <Role schemeIdUri="urn:mpeg:dash:role:2011" value="main"/>
      <SegmentTemplate timescale="1" duration="2" startNumber="1" initialization="p1/init.mp4" media="p1/s${'$'}Number${'$'}.m4s"/>
      <Representation id="subs-p1" bandwidth="1000"/>
    </AdaptationSet>
  </Period>
  <Period id="p2" start="PT4S" duration="PT4S">
    <AdaptationSet id="1" contentType="text" mimeType="application/mp4" codecs="stpp.ttml.im1t" lang="en">
      <Role schemeIdUri="urn:mpeg:dash:role:2011" value="main"/>
      <SegmentTemplate timescale="1" duration="2" startNumber="1" initialization="p2/init.mp4" media="p2/s${'$'}Number${'$'}.m4s"/>
      <Representation id="subs-p2" bandwidth="1000"/>
    </AdaptationSet>
  </Period>
</MPD>"""

    @After
    fun tearDown() {
        harness.stop()
        server.shutdown()
    }

    private fun exoPlayer(): ExoPlayer {
        val adapter = harness.adapter.getExoPlayerAdapter()
        return adapter.javaClass.getDeclaredField("playerInstance").also { it.isAccessible = true }.get(adapter) as ExoPlayer
    }

    private var serving = false

    private fun serve() {
        if (serving) return
        serving = true
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.add(request)
                val path = request.path!!
                return when {
                    path.startsWith("/manifest.mpd") -> MockResponse().setBody(twoNetworks ?: manifest).setHeader("Content-Type", "application/dash+xml")
                    path.endsWith("/init.mp4") -> MockResponse().setBody(Buffer().write(TtmlSegments.initSegment())).setHeader("Content-Type", "video/mp4")
                    path.matches(Regex("/p[12]/s[0-9]+\\.m4s")) -> {
                        val number = path.substringAfterLast("/s").substringBefore(".m4s").toInt()
                        MockResponse().setBody(Buffer().write(TtmlSegments.mediaSegment(number, "${path.substring(1, 3)} Segment $number")))
                            .setHeader("Content-Type", "video/mp4")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    // the Media Session Handler asks the Media Stream Handler to play (M11d); the application shows the subtitles of the presentation, which is what makes the
    // player take the media of the text streams, and what the player presents is recorded
    private fun triggerPlayback() {
        serve()
        exoPlayer().addListener(object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) {
                cueGroup.cues.forEach { cue -> cue.text?.let { cues.add(it.toString()) } }
            }
        })
        exoPlayer().trackSelectionParameters = exoPlayer().trackSelectionParameters.buildUpon()
            .setPreferredTextLanguage("en").setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
        val playbackRequest = PlaybackRequest(
            arrayListOf(EntryPoint(server.url("/manifest.mpd").toString(), ContentTypes.DASH, null)), ConsumptionRequest(), ArrayList(), "stream-1",
            mediaDeliverySessionIdentifier = "mds-1"
        )
        harness.send(SessionHandlerMessageTypes.TRIGGER_PLAYBACK, Bundle().apply { putParcelable("playbackRequest", playbackRequest) })
    }

    private fun waitFor(what: String, found: () -> Boolean) {
        val until = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < until) {
            // the clock of the test moves on with the real time, so that the player has a position
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
            if (found()) return
            Thread.sleep(50)
        }
        throw AssertionError("the Media Player did not $what; the requests were ${requests.map { it.path }}, the cues $cues, the error ${exoPlayer().playerError}")
    }

    private fun requested(path: String) = requests.any { it.path!! == path }

    private fun indexOf(path: String) = requests.indexOfFirst { it.path!! == path }

    // TS 26.501 clause 5.12.4.1: "17: The Media Player requests initialization information either from the local Media Server or from the 5GMSd AS." The
    // unicast alternative: the initialization Segment that the manifest names for the Representation is requested from the 5GMSd AS with HTTP GET, and before
    // the first media Segment of that Representation
    @Test
    fun case_d7d5e1ecbd15_theInitializationInformationIsRequestedFromTheAsBeforeTheMediaOfItsRepresentation() {
        triggerPlayback()
        waitFor("request the first media Segment") { requested("/p1/s1.m4s") }
        val init = requests[indexOf("/p1/init.mp4")]
        assertEquals("GET", init.method)
        assertEquals("${server.hostName}:${server.port}", init.getHeader("Host"))
        assertTrue("the initialization Segment comes first", indexOf("/p1/init.mp4") < indexOf("/p1/s1.m4s"))
    }

    // TS 26.501 clause 5.12.4.1: "18: The Media Player receives the initialization information." A media Segment of the ISO BMFF stream cannot be read
    // without the movie box of the initialization Segment: that its text is presented shows that the player received and used the initialization information
    @Test
    fun case_f47ec758db89_theInitializationInformationReceivedIsWhatTheMediaSegmentsAreReadWith() {
        triggerPlayback()
        waitFor("present the cue of the first media Segment") { cues.isNotEmpty() }
        assertEquals("p1 Segment 1", cues.first())
        assertTrue(requested("/p1/init.mp4"))
    }

    // TS 26.501 clause 5.12.4.1: "The Media Player repeats this step for each required initialization segment." The second Period has an initialization
    // Segment of its own, and it is requested from the 5GMSd AS too, once, as the first Period's is
    @Test
    fun case_78271072e6ac_theInitializationSegmentOfEveryPeriodIsRequestedOnce() {
        triggerPlayback()
        waitFor("request the media of the second Period") { requested("/p2/s1.m4s") }
        assertEquals(1, requests.count { it.path == "/p1/init.mp4" })
        assertEquals(1, requests.count { it.path == "/p2/init.mp4" })
        assertTrue(indexOf("/p2/init.mp4") < indexOf("/p2/s1.m4s"))
        assertEquals("${server.hostName}:${server.port}", requests[indexOf("/p2/init.mp4")].getHeader("Host"))
    }

    // TS 26.501 clause 5.12.4.1: "19: The Media Player requests media segments according to the Media Player Entry, either from the local Media Server or from
    // the 5GMSd AS." The unicast alternative: the media Segments that the manifest lists (the numbers of its template, for each Period) are requested from the
    // 5GMSd AS with HTTP GET, and nothing else is: no URL that the manifest does not give
    @Test
    fun case_dc55848e82d9_theMediaSegmentsThatTheManifestListsAreRequestedFromTheAsAndNothingElse() {
        triggerPlayback()
        val listed = setOf("/manifest.mpd", "/p1/init.mp4", "/p1/s1.m4s", "/p1/s2.m4s", "/p2/init.mp4", "/p2/s1.m4s", "/p2/s2.m4s")
        waitFor("request the last media Segment") { requested("/p2/s2.m4s") }
        assertEquals(listed, requests.map { it.path!! }.toSet())
        assertTrue(requests.all { it.method == "GET" && it.getHeader("Host") == "${server.hostName}:${server.port}" })
    }

    // TS 26.501 clause 5.12.4.1: "20: The Media Player receives media segments and puts the information into the appropriate media rendering pipeline." The
    // media of the Segments is subtitles: each Segment's text is presented by the text pipeline, in the order of the Segments
    @Test
    fun case_33c6b2f330a4_theMediaOfTheSegmentsIsPutIntoTheRenderingPipelineOfItsTypeInOrder() {
        triggerPlayback()
        waitFor("present the cues of the first two Segments") { cues.containsAll(listOf("p1 Segment 1", "p1 Segment 2")) }
        assertTrue(cues.indexOf("p1 Segment 1") < cues.indexOf("p1 Segment 2"))
    }

    // TS 26.501 clause 5.12.4.1: "14: The Media Player processes the Media Player Entry and identifies that content is available from different data
    // networks (the local Media Server and the 5GMSd AS)." and, in the same clause, "These resources are differentiated in the delivery manifest through different
    // Data Networks, for example different Base URLs in DASH MPDs". The manifest names two Base URLs, the first of a server that has none of the media (it stands
    // for a data network that does not serve this content: the Media Server of the MBS Client is not part of this change) and the second the 5GMSd AS: the
    // player tries the first, which is the one of the higher priority, and takes the initialization Segment and the media Segments from the other
    @Test
    fun case_ef9628954de6_aManifestThatNamesTwoDataNetworksHasTheMediaTakenFromTheOneThatHasIt() {
        val first = MockWebServer()
        val firstRequests = CopyOnWriteArrayList<RecordedRequest>()
        first.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                firstRequests.add(request)
                return MockResponse().setResponseCode(404)
            }
        }
        first.start()
        try {
            serve()
            twoNetworks = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" xmlns:dvb="urn:dvb:dash-extensions:2014-1" type="static" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011" mediaPresentationDuration="PT4S">
  <BaseURL serviceLocation="first" dvb:priority="1">${first.url("/")}</BaseURL>
  <BaseURL serviceLocation="as" dvb:priority="2">${server.url("/p1/")}</BaseURL>
  <Period id="p1">
    <AdaptationSet id="1" contentType="text" mimeType="application/mp4" codecs="stpp.ttml.im1t" lang="en">
      <Role schemeIdUri="urn:mpeg:dash:role:2011" value="main"/>
      <SegmentTemplate timescale="1" duration="2" startNumber="1" initialization="init.mp4" media="s${'$'}Number${'$'}.m4s"/>
      <Representation id="subs-p1" bandwidth="1000"/>
    </AdaptationSet>
  </Period>
</MPD>"""
            triggerPlayback()
            waitFor("present the cue of the first media Segment") { cues.isNotEmpty() }
            assertEquals("p1 Segment 1", cues.first())
            assertTrue("the first data network was asked", firstRequests.any { it.path!!.endsWith("/init.mp4") })
            assertTrue("the initialization Segment came from the 5GMSd AS", requested("/p1/init.mp4"))
            assertTrue("the media Segment came from the 5GMSd AS", requested("/p1/s1.m4s"))
        } finally {
            first.shutdown()
        }
    }
}
