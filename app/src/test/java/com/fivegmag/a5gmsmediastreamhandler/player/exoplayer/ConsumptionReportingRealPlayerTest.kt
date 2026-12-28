package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerStates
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The consumption report that the Media Stream Handler gives the Media Session Handler for a presentation that the real Media3 player plays from a 5GMSd AS
 * (a MockWebServer): the report is the CONSUMPTION_REPORT message that the Media Session Handler asks for with GET_CONSUMPTION_REPORT and submits to the
 * Media AF. The presentation has a subtitle Adaptation Set, which Media3 plays without a decoder of the device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class ConsumptionReportingRealPlayerTest {
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val harness = MediaSessionHandlerHarness().start().withRealPlayer()
    private val player get() = harness.adapter.getExoPlayerAdapter()
    private val mapper = ObjectMapper()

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

    private val subtitles = """<?xml version="1.0"?><tt xmlns="http://www.w3.org/ns/ttml" xml:lang="en"><body><div><p begin="0s" end="1s">M4d</p></div></body></tt>"""

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.add(request)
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
        server.shutdown()
    }

    private fun exoPlayer(): ExoPlayer =
        player.javaClass.getDeclaredField("playerInstance").also { it.isAccessible = true }.get(player) as ExoPlayer

    private fun waitFor(what: String, found: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (found()) return
            Thread.sleep(50)
        }
        throw AssertionError("the Media Player did not $what; the requests were ${requests.map { it.path }}")
    }

    // the Media Session Handler asks the player to play the entry point; the viewer shows the subtitles, which makes the player fetch the media
    private fun play(contentIdentifier: String? = null) {
        val playbackRequest = PlaybackRequest(
            arrayListOf(EntryPoint(server.url("/manifest.mpd").toString(), ContentTypes.DASH, null)), ConsumptionRequest(), ArrayList(), "stream-1",
            mediaDeliverySessionIdentifier = "mds-1", contentIdentifier = contentIdentifier
        )
        harness.send(SessionHandlerMessageTypes.TRIGGER_PLAYBACK, Bundle().apply { putParcelable("playbackRequest", playbackRequest) })
        waitFor("process the manifest") { exoPlayer().currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT } }
        val group = exoPlayer().currentTracks.groups.first { it.type == C.TRACK_TYPE_TEXT }
        exoPlayer().trackSelectionParameters = exoPlayer().trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0)).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
        waitFor("play the media") { exoPlayer().isPlaying }
    }

    // the Media Session Handler asks for the report of the consumption so far, as it does when the reporting interval of the configuration runs out
    private fun reportOf(request: ConsumptionRequest): JsonNode {
        harness.send(SessionHandlerMessageTypes.GET_CONSUMPTION_REPORT, Bundle().apply { putParcelable("consumptionRequest", request) })
        return mapper.readTree(harness.sent(SessionHandlerMessageTypes.CONSUMPTION_REPORT).last().getString("consumptionReport"))
    }

    // the unit of the media is there once the player has started to load it
    private fun unitsOf(request: ConsumptionRequest): List<JsonNode> {
        var units = emptyList<JsonNode>()
        waitFor("start a unit for the media that it consumes") {
            units = reportOf(request).get("consumptionReportingUnits").toList()
            units.isNotEmpty()
        }
        return units
    }

    // TS 26.510 clause 5.3.6.1: "When no media is being consumed (e.g., because the media streaming presentation is paused), the selected media shall still be
    // indicated in the consumption reporting unit." The application pauses the presentation that plays; the report that the Media Session Handler asks for
    // while it is paused has the unit of the media that is selected, the one that was there before, with the start time that it had and no unit after it
    @Test
    fun case_d12bdac2b49c_theSelectedMediaIsStillInTheUnitWhileThePresentationIsPaused() {
        play()
        val playing = unitsOf(ConsumptionRequest()).single()
        assertEquals("subs-en", playing.get("mediaConsumed").asText())
        player.pause()
        waitFor("pause") { !exoPlayer().isPlaying }
        assertEquals(MediaPlayerStates.PAUSED, player.getMediaPlayerState())
        val paused = reportOf(ConsumptionRequest()).get("consumptionReportingUnits").toList()
        assertEquals(listOf("subs-en"), paused.map { it.get("mediaConsumed").asText() })
        assertEquals(playing.get("startTime").asText(), paused.single().get("startTime").asText())
        assertTrue(paused.single().get("duration").asInt() >= playing.get("duration").asInt())
    }

    // The mediaConsumed property of a unit (TS 26.510 clause 9.6.3.2): "Populated from the current content identifier, if set in the Media Session Handler
    // (see table 11.2.3-1 and clause 11.2.2.1) and/or additional identifiers specified outside the present document." and the content identifier and the
    // Representation@id from the MPD, in that order, with a single pipe (TS 26.512 clause 11.3.3.2). The Media Session Handler sets the content identifier
    // with the playback request and the player selects the Representation of the manifest that the 5GMSd AS served
    @Test
    fun case_e3cc32a67f71_ef3ee58c58a4_theMediaConsumedHasTheContentIdentifierOfTheMediaSessionHandlerAndTheRepresentationIdOfTheManifest() {
        play(contentIdentifier = "movie-42")
        assertEquals(listOf("movie-42|subs-en"), unitsOf(ConsumptionRequest()).map { it.get("mediaConsumed").asText() })
    }

    // TS 26.501 clause 5.12.3: "12: The Media Player transmits information about the media streaming resources consumed to the Media Session Handler,
    // including the source of the media." The source is the serverEndpointAddress of the unit (TS 26.510 clause 9.6.3.2): "The IP address, port number and
    // host name of the Media AS endpoint used to access the media consumed (see clause 7.3.3.11). Present only if access reporting is enabled in the
    // Consumption Reporting Configuration." and the clientEndpointAddress is "The IP address and port number of the Media Access Function endpoint used to
    // access the media consumed (see clause 7.3.3.11). Present only if access reporting is enabled in the Consumption Reporting Configuration." The player
    // loads the media from the 5GMSd AS at the host and port of the server: with access reporting the unit has them, and the report that is asked for
    // without it has neither
    @Test
    fun case_e35917ef9970_2060189b1700_3eef0f31a849_theUnitHasTheSourceOfTheMediaOnlyWhenAccessReportingIsEnabled() {
        play()
        val withAccess = unitsOf(ConsumptionRequest(accessReporting = true)).single()
        val host = server.url("/").host
        assertEquals(host, withAccess.get("serverEndpointAddress").get("domainName").asText())
        assertEquals(listOf(server.port), withAccess.get("serverEndpointAddress").get("portNumbers").map { it.asInt() })
        assertEquals(listOf(server.port), withAccess.get("clientEndpointAddress").get("portNumbers").map { it.asInt() })
        assertTrue(withAccess.get("clientEndpointAddress").get("domainName").asText().isNotEmpty())
        val withoutAccess = reportOf(ConsumptionRequest(accessReporting = false)).get("consumptionReportingUnits").toList().single()
        assertEquals("subs-en", withoutAccess.get("mediaConsumed").asText())
        assertFalse(withoutAccess.has("serverEndpointAddress"))
        assertFalse(withoutAccess.has("clientEndpointAddress"))
    }
}
