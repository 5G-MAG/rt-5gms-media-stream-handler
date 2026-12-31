package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.helpers.CmcdSchemes
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMessageTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.models.EntryPoint
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
import com.fivegmag.a5gmsmediastreamhandler.MediaSessionHandlerHarness
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * How a media streaming session starts at the Media Stream Handler once the Media Session Handler has assigned its media delivery session identifier and
 * sent the playback request (TRIGGER_PLAYBACK at M11d): the identifier on the media requests of reference point M4d, the Service Access Information
 * parameters that the playback request carries, and the client data collection that it instructs. The 5GMSd AS is a MockWebServer and the player is the real
 * Media3 player of the Media Stream Handler, with the subtitles of the presentation as the media (no decoder of a device is needed).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class SessionStartAtM11dRealPlayerTest {
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val harness = MediaSessionHandlerHarness().start().withRealPlayer()

    private val manifest = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011" mediaPresentationDuration="PT6S">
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
                    request.path!!.startsWith("/manifest.mpd") -> MockResponse().setBody(manifest).setHeader("Content-Type", "application/dash+xml")
                    request.path!!.startsWith("/subs/") -> MockResponse().setBody(subtitles).setHeader("Content-Type", "application/ttml+xml")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        // the subtitles are what the application shows: the player takes their media
        exoPlayer().trackSelectionParameters = exoPlayer().trackSelectionParameters.buildUpon()
            .setPreferredTextLanguage("en").setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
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

    private fun trigger(sessionId: String, entryPoints: ArrayList<EntryPoint>? = null, schemes: List<QoeMetricsRequest> = emptyList(), contentId: String? = null) {
        val playbackRequest = PlaybackRequest(
            entryPoints ?: arrayListOf(EntryPoint(server.url("/manifest.mpd").toString(), ContentTypes.DASH, null)), ConsumptionRequest(), ArrayList(schemes), "stream-1",
            mediaDeliverySessionIdentifier = sessionId, contentIdentifier = contentId
        )
        harness.send(SessionHandlerMessageTypes.TRIGGER_PLAYBACK, Bundle().apply { putParcelable("playbackRequest", playbackRequest) })
    }

    private fun waitFor(what: String, found: () -> Boolean) {
        val until = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
            if (found()) return
            Thread.sleep(50)
        }
        throw AssertionError("the Media Player did not $what; the requests were ${requests.map { it.path }}")
    }

    private fun mediaRequests() = requests.filter { it.path!!.startsWith("/subs/") }

    private fun sidOf(request: RecordedRequest) = Regex("sid=\"([^\"]*)\"").find(request.getHeader("CMCD-Session").orEmpty())?.groupValues?.get(1)

    private fun cmcd(scheme: String) = QoeMetricsRequest(scheme, 1, 5, ArrayList(), "cmcd-" + scheme.substringAfterLast(':'))

    // TS 26.512 clause 10.1A: "All media requests addressed by the Media Stream Handler (Media Player or Media Streamer) to the 5GMS AS at reference point M4 shall
    // cite a media delivery session identifier using the HTTP header specified in clause 6.2.3.6. The value of this identifier shall be different for every media
    // streaming session." The Media Session Handler assigns the identifiers; two sessions follow each other on the same Media Player, and the media requests
    // of each cite the identifier of their session in the CMCD-Session header and none cites the identifier of the other. A method that cites the identifier of the
    // session that has ended is not for this Media Player any more
    @Test
    fun case_ea10ba49e7f4_theMediaRequestsOfEachSessionCiteTheIdentifierOfThatSessionAndNoOtherOne() {
        trigger("mds-1")
        waitFor("request the media of the first session") { mediaRequests().isNotEmpty() }
        assertTrue(mediaRequests().all { sidOf(it) == "mds-1" })
        val firstManifestRequests = requests.count { it.path!!.startsWith("/manifest.mpd") }
        trigger("mds-2")
        waitFor("request the manifest of the second session") { requests.count { it.path!!.startsWith("/manifest.mpd") } > firstManifestRequests }
        val boundary = requests.indexOfLast { it.path!!.startsWith("/manifest.mpd") }
        waitFor("request the media of the second session") { requests.drop(boundary).any { it.path!!.startsWith("/subs/") } }
        val second = requests.drop(boundary).filter { it.path!!.startsWith("/subs/") }
        assertTrue(second.all { sidOf(it) == "mds-2" })
        assertEquals(setOf("mds-1", "mds-2"), mediaRequests().map { sidOf(it) }.toSet())
        try {
            harness.adapter.getExoPlayerAdapter().pause("mds-1")
            fail("a method that cites the session that has ended must be refused")
        } catch (_: IllegalArgumentException) {
        }
    }

    // TS 26.512 clause 4.7.2.1: "Service Access Information is the set of parameters and addresses needed by the 5GMSd Client to activate reception of a downlink
    // media streaming session". The Media Session Handler hands the Media Stream Handler the part that it needs in the playback request: the Media Entry Points,
    // the client metrics reporting configurations and the content identifier. The Media Entry Point of the DASH type is the address that the reception is
    // activated at (the other one is not requested), and the CMCD configuration is what the requests of the reception carry
    @Test
    fun case_4e2c471f74a7_theAddressesAndParametersOfTheServiceAccessInformationInThePlaybackRequestActivateTheReception() {
        trigger(
            "mds-1",
            entryPoints = arrayListOf(
                EntryPoint(server.url("/playlist.m3u8").toString(), ContentTypes.HLS, null), EntryPoint(server.url("/manifest.mpd").toString(), ContentTypes.DASH, null)
            ),
            schemes = listOf(cmcd(CmcdSchemes.SESSION)), contentId = "movie-42"
        )
        waitFor("request the media") { mediaRequests().isNotEmpty() }
        assertTrue("the Media Entry Point of the other type is not used", requests.none { it.path!!.startsWith("/playlist.m3u8") })
        val session = mediaRequests().first().getHeader("CMCD-Session")!!
        assertTrue(session, session.contains("sid=\"mds-1\"") && session.contains("cid=\"movie-42\""))
    }

    // TS 26.501 clause 5.13.2: "4: Using a suitable interaction at reference point M11d, the Media Session Handler interrogates the Media Player at reference
    // point M11d on its capability to perform client data collection and in-band reporting at reference point M4d and instructs the player to enable client data
    // collection and in-band reporting, including a session identifier. In response the Media Player acknowledges its support for the collection of the required
    // client data." The interrogation is answered with the session that it names; the instruction (the CMCD configuration of the playback request, with the
    // session identifier) is acted on: the requests carry the client data, and the Media Player tells the Media Session Handler, with the session, that CMCD data was
    // generated. TS 26.512 table 13.2.4-2 names no capability for the collection of client data and the clause defines no acknowledgement message:
    // the reply of the interrogation lists the capabilities of the table and the notification is the Media Player's only report that the collection takes place
    @Test
    fun case_55e230fc8f06_theInstructionToCollectClientDataIsActedOnAndTheMediaSessionHandlerIsToldThatTheDataWasGenerated() {
        harness.send(SessionHandlerMessageTypes.GET_PLAYER_CAPABILITIES, Bundle().apply { putString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER, "mds-1") })
        val reply = harness.sent(SessionHandlerMessageTypes.GET_PLAYER_CAPABILITIES_REPLY).single()
        assertEquals("mds-1", reply.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
        assertNotNull(reply.getStringArrayList(SessionHandlerBundleKeys.CAPABILITIES))
        trigger("mds-1", schemes = listOf(cmcd(CmcdSchemes.SESSION)))
        waitFor("request the media") { mediaRequests().isNotEmpty() }
        assertEquals("mds-1", sidOf(mediaRequests().first()))
        waitFor("tell the Media Session Handler that CMCD data was generated") {
            harness.sent(MediaPlayerMessageTypes.MEDIA_PLAYER_NOTIFICATION).any { it.getString(SessionHandlerBundleKeys.EVENT) == MediaPlayerNotificationEvents.CMCD_DATA_GENERATED }
        }
        val notification = harness.sent(MediaPlayerMessageTypes.MEDIA_PLAYER_NOTIFICATION).first { it.getString(SessionHandlerBundleKeys.EVENT) == MediaPlayerNotificationEvents.CMCD_DATA_GENERATED }
        assertEquals("mds-1", notification.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
    }
}
