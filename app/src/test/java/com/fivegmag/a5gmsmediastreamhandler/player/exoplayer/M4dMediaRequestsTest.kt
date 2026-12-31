package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmsmediastreamhandler.MediaSessionHandlerHarness
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.helpers.ClientDataReportingModes
import com.fivegmag.a5gmscommonlibrary.helpers.CmcdSchemes
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.models.EntryPoint
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import com.fivegmag.a5gmscommonlibrary.session.ClientDataReportingEntry
import com.fivegmag.a5gmscommonlibrary.session.HostRecord
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What the Media Stream Handler asks of the Content Hosting function of the 5GMSd AS at reference point M4d once the Media Session Handler has asked it
 * to play (TRIGGER_PLAYBACK at M11d), with a MockWebServer as the 5GMSd AS: the manifest of the Media Entry Point as the Application Provider gave it,
 * then the media that the manifest lists, with the client data that the playback request configured. Everything between the message and the HTTP request
 * is the real code: the message handler, the session controller and the Media3 player with its CMCD support. The media of the presentation is subtitles
 * in TTML, which Media3 requests and parses without a decoder of the device (a video decoder needs a device); the requests do not depend on the media type.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class M4dMediaRequestsTest {
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val harness = MediaSessionHandlerHarness().start().withRealPlayer()

    // a video Adaptation Set that the manifest protects (the Media3 player of a test without a video decoder does not play it) and the subtitles that it does
    private val manifest = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" xmlns:cenc="urn:mpeg:cenc:2013" type="static" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011" mediaPresentationDuration="PT6S">
  <Period id="p1">
    <AdaptationSet id="1" contentType="video" mimeType="video/mp4" segmentAlignment="true">
      <ContentProtection schemeIdUri="urn:mpeg:dash:mp4protection:2011" value="cenc" cenc:default_KID="10000000-1000-1000-1000-100000000000"/>
      <ContentProtection schemeIdUri="urn:uuid:e2719d58-a985-b3c9-781a-b030af78d30e" value="ClearKey1.0"/>
      <SegmentTemplate timescale="1" duration="2" startNumber="1" initialization="video/init.mp4" media="video/s${'$'}Number${'$'}.m4s"/>
      <Representation id="video-720p" bandwidth="2500000" width="1280" height="720" codecs="avc1.4d401f"/>
    </AdaptationSet>
    <AdaptationSet id="2" contentType="text" mimeType="application/ttml+xml" lang="en">
      <Role schemeIdUri="urn:mpeg:dash:role:2011" value="main"/>
      <SegmentTemplate timescale="1" duration="2" startNumber="1" media="subs/${'$'}RepresentationID${'$'}/s${'$'}Number${'$'}.ttml"/>
      <Representation id="subs-en" bandwidth="1000"/>
    </AdaptationSet>
  </Period>
</MPD>"""

    private val subtitles = """<?xml version="1.0"?><tt xmlns="http://www.w3.org/ns/ttml" xml:lang="en"><body><div><p begin="0s" end="1s">M4d</p></div></body></tt>"""

    @After
    fun tearDown() {
        harness.stop()
        server.shutdown()
    }

    private fun exoPlayer(): ExoPlayer {
        val adapter = harness.adapter.getExoPlayerAdapter()
        return adapter.javaClass.getDeclaredField("playerInstance").also { it.isAccessible = true }.get(adapter) as ExoPlayer
    }

    private fun serve(on: MockWebServer = server) {
        on.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.add(request)
                return when {
                    request.path!!.startsWith("/manifest.mpd") -> MockResponse().setBody(manifest).setHeader("Content-Type", "application/dash+xml")
                    request.path!!.startsWith("/subs/") -> MockResponse().setBody(subtitles).setHeader("Content-Type", "application/ttml+xml")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        on.start()
    }

    private fun cmcd(scheme: String, vararg terms: String) = QoeMetricsRequest(scheme, 1, 5, ArrayList(terms.toList()), "cmcd-" + scheme.substringAfterLast(':'))

    private fun playbackRequest(
        manifestPath: String = "/manifest.mpd",
        host: MockWebServer = server,
        hostRecords: List<HostRecord>? = null,
        entryPoints: ArrayList<EntryPoint>? = null,
        schemes: List<QoeMetricsRequest> = emptyList(),
        contentId: String? = null,
        mode: String? = null,
        entries: List<ClientDataReportingEntry>? = null
    ) = PlaybackRequest(
        entryPoints ?: arrayListOf(EntryPoint(host.url(manifestPath).toString(), ContentTypes.DASH, null)), ConsumptionRequest(), ArrayList(schemes), "stream-1",
        mediaDeliverySessionIdentifier = "mds-1", contentIdentifier = contentId, clientDataReportingMode = mode, clientDataReporting = entries?.let { ArrayList(it) },
        hostRecords = hostRecords?.let { ArrayList(it) }
    )

    // the Media Session Handler asks the Media Stream Handler to play: the message of reference point M11d
    private fun triggerPlayback(on: MockWebServer = server, build: () -> PlaybackRequest) {
        serve(on)
        harness.send(SessionHandlerMessageTypes.TRIGGER_PLAYBACK, Bundle().apply { putParcelable("playbackRequest", build()) })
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

    // the application shows the subtitles: its text track is selected as soon as the manifest has made it known, and the media is requested
    private fun showSubtitles() {
        val player = exoPlayer()
        waitFor("know a text track from the manifest") { player.currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT } }
        val group = player.currentTracks.groups.first { it.type == C.TRACK_TYPE_TEXT }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0)).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
    }

    private fun mediaRequests(count: Int): List<RecordedRequest> {
        showSubtitles()
        waitFor("request $count media segments") { requests.count { it.path!!.startsWith("/subs/") } >= count }
        return requests.filter { it.path!!.startsWith("/subs/") }
    }

    // CMCD data as the player puts it in one request: the keys of each header (CTA-5004: CMCD-Object, CMCD-Request, CMCD-Session and CMCD-Status)
    private fun parse(data: String): Map<String, String> =
        Regex("""([a-z]+)(?:=("[^"]*"|[^,]*))?""").findAll(data).associate { it.groupValues[1] to it.groupValues[2].trim('"') }

    private fun byHeader(request: RecordedRequest): Map<String, Map<String, String>> =
        listOf("CMCD-Object", "CMCD-Request", "CMCD-Session", "CMCD-Status").mapNotNull { name -> request.getHeader(name)?.let { name to parse(it) } }.toMap()

    private fun inQuery(request: RecordedRequest): Map<String, String>? = request.requestUrl!!.queryParameter("CMCD")?.let { parse(it) }

    // TS 26.510 table 8.8.3.1-1: "The name of the query parameter that the Media Access Function shall use to present the authentication token in
    // the M4 request URL when required to do so." (tokenName) and, in the same table, tokenExpiryName: "The name of the query parameter that the Media
    // Access Function shall use to present the token expiry time point in the cleartext part of the M4 request URL." The Application Provider puts the token and its expiry in the
    // Media Entry Point that it gives the application; the Media Stream Handler holds no secret and presents the URL at M4d as it was given.
    // TS 26.512 clause 4.6.1: "The Media Player shall send an HTTP GET message to the 5GMSd AS including the URL of the Media Player Entry (MPD) resource."
    // TS 26.510 clause 5.4.2.1: "If invoked by a Media-aware Application at reference point M6, the Media Session Handler shall initialise a new Media
    // Access Function instance on behalf of the invoker, and shall initiate media delivery by passing it the Media Entry Point URL." The Media Stream Handler
    // is the Media Access Function instance of the invoker: the Media Session Handler passes it the Media Entry Point (the playback request), and the
    // delivery that starts is the request of that URL
    @Test
    fun case_030dce634bf8_ffe84ea67fc8_cefad87ec846_6f49b889e0ba_theMediaEntryPointThatCarriesTheTokenAndItsExpiryIsRequestedWithHttpGetAtM4dAsItWasGiven() {
        triggerPlayback { playbackRequest(manifestPath = "/manifest.mpd?token=Xq3nK9aZ%2Fb%3D&expires=1798675200&profile=a") }
        waitFor("request the manifest") { requests.any { it.path!!.startsWith("/manifest.mpd") } }
        val request = requests.first { it.path!!.startsWith("/manifest.mpd") }
        assertEquals("GET", request.method)
        assertEquals("/manifest.mpd?token=Xq3nK9aZ%2Fb%3D&expires=1798675200&profile=a", request.path)
        assertEquals("Xq3nK9aZ/b=", request.requestUrl!!.queryParameter("token"))
        assertEquals("1798675200", request.requestUrl!!.queryParameter("expires"))
    }

    // TS 26.510 table 8.8.3.1-1: "The MIME content type of the Media Entry Point. Used by the Media Client to select a Media Entry Point." (contentType)
    // The Media Entry Points that the Media Session Handler gives are chosen by their content type: DASH is played, the HLS one is not requested
    @Test
    fun case_f3a6e3cb71de_theMediaEntryPointIsSelectedByItsMimeContentType() {
        triggerPlayback {
            val hls = EntryPoint(server.url("/master.m3u8").toString(), ContentTypes.HLS, null)
            val dash = EntryPoint(server.url("/manifest.mpd").toString(), ContentTypes.DASH, null)
            playbackRequest(entryPoints = arrayListOf(hls, dash))
        }
        waitFor("request the manifest") { requests.any { it.path!!.startsWith("/manifest.mpd") } }
        assertTrue(requests.none { it.path!!.startsWith("/master.m3u8") })
    }

    // TS 26.501 clause 5.14.2: "The Media Access Client requests the presentation manifest including Content Protection Information from the Content
    // Hosting function on the 5GMSd AS via reference point M4d." The manifest that the Content Hosting function returns carries the Content Protection
    // Information of its video Adaptation Set (the common encryption scheme and the ClearKey system); it is read and reaches the Media Player
    @Test
    fun case_1b5704aaf8e2_ec285da376ff_6011a55eb522_theManifestWithTheContentProtectionInformationIsRequestedAtM4dAndReadByThePlayer() {
        triggerPlayback { playbackRequest() }
        val player = exoPlayer()
        waitFor("read the manifest") { player.currentTracks.groups.any { it.type == C.TRACK_TYPE_VIDEO } }
        val manifestRequest = requests.first { it.path!!.startsWith("/manifest.mpd") }
        assertEquals("GET", manifestRequest.method)
        assertEquals("${server.hostName}:${server.port}", manifestRequest.getHeader("Host"))
        val protection = player.currentTracks.groups.first { it.type == C.TRACK_TYPE_VIDEO }.getTrackFormat(0).drmInitData
        assertNotNull("the Content Protection Information of the manifest did not reach the player", protection)
        assertEquals("cenc", protection!!.schemeType)
        assertTrue((0 until protection.schemeDataCount).any { protection[it].uuid == C.CLEARKEY_UUID })
    }

    // TS 26.501 clause 5.13.2: "The media playback pipeline is set up between the Media Player, the 5GMSd AS at reference point M4d and with the 5GMSd
    // Application Provider at reference point M2d." (step 3e) and, in the same clause: "The Media Player requests media content from the 5GMSd AS via
    // reference point M4d and includes configured client data in the request according to the configuration obtained in step 4 above." (step 5a) After the playback request the player
    // requests the media of the manifest from the same Content Hosting function and puts the configured client data in the requests
    @Test
    fun case_147bf51c595e_c7cc90cc007b_1d9b260a9c4d_180eade926b2_afterTheManifestThePlayerRequestsTheMediaFromTheContentHostingFunctionWithTheConfiguredClientData() {
        triggerPlayback { playbackRequest(schemes = listOf(cmcd(CmcdSchemes.SESSION)), contentId = "movie-42") }
        val media = mediaRequests(2)
        for (request in media) {
            assertEquals("GET", request.method)
            assertEquals("${server.hostName}:${server.port}", request.getHeader("Host"))
            assertTrue(request.path, request.path!!.matches(Regex("/subs/subs-en/s[0-9]+\\.ttml")))
            assertEquals("movie-42", byHeader(request).getValue("CMCD-Session")["cid"])
        }
        assertTrue("the manifest came first", requests.indexOfFirst { it.path!!.startsWith("/manifest.mpd") } < requests.indexOfFirst { it.path!!.startsWith("/subs/") })
    }

    // TS 26.501 clause 5.7.4: "The Media Player should be able to use the MPD information to initialize the media pipelines for each media stream." (step 9)
    // The player has read the manifest: a track group for each Adaptation Set (the streams), the Content Protection
    // Information for the DRM client, and the pipeline of the subtitles is set up, as the media requests that follow show
    @Test
    fun case_06b9c34cd7bd_1a3d711d4bb1_4047c0e8d479_9bbae6c1090d_b4d9c6ae7868_thePlayerProcessesTheMediaPlayerEntryAndSetsUpThePipelinesOfItsStreams() {
        triggerPlayback { playbackRequest() }
        val player = exoPlayer()
        waitFor("read the manifest") { player.currentTracks.groups.size >= 2 }
        assertEquals(setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_TEXT), player.currentTracks.groups.map { it.type }.toSet())
        assertEquals("cenc", player.currentTracks.groups.first { it.type == C.TRACK_TYPE_VIDEO }.getTrackFormat(0).drmInitData!!.schemeType)
        assertEquals("the video Adaptation Set has its Representation", 2_500_000, player.currentTracks.groups.first { it.type == C.TRACK_TYPE_VIDEO }.getTrackFormat(0).bitrate)
        assertTrue(mediaRequests(1).isNotEmpty())
    }

    // TS 26.501 clause 7.2: "A 5GMSd Client sends a request for media content to one of the 5GMSd AS instance(s) listed in the provisioned Content Hosting
    // Configuration (see clause 5.4)." Two Content Hosting instances serve the presentation; the Media Session Handler chose the second one: the manifest
    // and the media are requested from it and nothing is requested from the first
    @Test
    fun case_17617902237b_theMediaIsRequestedFromTheInstanceThatTheEntryPointNames() {
        val chosen = MockWebServer()
        try {
            triggerPlayback(chosen) { playbackRequest(host = chosen) }
            val media = mediaRequests(1)
            assertEquals(0, server.requestCount)
            assertTrue(requests.all { it.getHeader("Host") == "${chosen.hostName}:${chosen.port}" })
            assertTrue(media.isNotEmpty())
        } finally {
            chosen.shutdown()
        }
    }

    // TS 26.501 clause 8.1: "The 5GMS-Aware Application connects to the selected EAS" instance and the streaming starts (step 24). The Media Session Handler
    // selected the instance and gave the records for the host name of the Media Entry Point: the player connects to the address of the record for that name
    @Test
    fun case_aa2559e28775_theStreamingStartsWithTheInstanceThatTheMediaSessionHandlerSelected() {
        triggerPlayback {
            val entry = EntryPoint("http://media.example:${server.port}/manifest.mpd", ContentTypes.DASH, null)
            playbackRequest(entryPoints = arrayListOf(entry), hostRecords = listOf(HostRecord("media.example", arrayListOf("127.0.0.1"))))
        }
        waitFor("request the manifest from the selected instance") { requests.any { it.path!!.startsWith("/manifest.mpd") } }
        assertEquals("media.example:${server.port}", requests.first().getHeader("Host"))
        assertTrue(mediaRequests(1).all { it.getHeader("Host") == "media.example:${server.port}" })
    }

    // TS 26.512 clause 6.2.3.6: "At applicable reference points, the media delivery session identifier specified in clause 7.3.2 of TS 26.510 [56] shall be
    // conveyed in the HTTP header CMCD-Session:sid as specified in table 1 of CTA-5004 [65]." and clause 10.5.1: "In the context of the present document, a
    // Media Player shall support at least the sid key." No CMCD scheme is provisioned, and every media request still carries the sid, and nothing else
    @Test
    fun case_cbee2d6a3c48_9ab735232ea6_d34782d7085d_55b45f09dc14_7e5339281675_bac4b75ce731_everyMediaRequestCarriesTheMediaDeliverySessionIdentifierInCmcdSessionEvenWithoutAProvisionedScheme() {
        triggerPlayback { playbackRequest() }
        for (request in mediaRequests(2)) {
            assertEquals(mapOf("CMCD-Session" to mapOf("sid" to "mds-1")), byHeader(request))
            assertNull(inQuery(request))
        }
    }

    // TS 26.512 clause 10.5.1: "the corresponding class(es) of CMCD information shall be collected by the Media Player and reported to the 5GMSd AS at
    // reference point M4d per [70]." The scheme of the CMCD per-object information is provisioned: its keys are reported in the header of their class and
    // the keys of the other classes are not
    @Test
    fun case_63de77471566_aa2673100d4d_onlyTheClassOfTheProvisionedSchemeIsReported() {
        triggerPlayback { playbackRequest(schemes = listOf(cmcd(CmcdSchemes.OBJECT))) }
        for (request in mediaRequests(2)) {
            val headers = byHeader(request)
            assertEquals(setOf("CMCD-Object", "CMCD-Session"), headers.keys)
            assertTrue(headers.getValue("CMCD-Object").toString(), headers.getValue("CMCD-Object").keys.all { it in CmcdSchemes.KEYS.getValue(CmcdSchemes.OBJECT) })
            assertTrue(headers.getValue("CMCD-Object").toString(), headers.getValue("CMCD-Object").keys.containsAll(setOf("br", "tb")))
            // the session identifier is cited with every report; the keys of the session class are not asked for
            assertEquals(setOf("sid"), headers.getValue("CMCD-Session").keys)
        }
    }

    // a metric of a class is asked for by its term: only that key of the class is reported
    @Test
    fun case_63de77471566_aTermOfTheConfigurationSelectsOneKeyOfTheClass() {
        triggerPlayback { playbackRequest(schemes = listOf(cmcd(CmcdSchemes.OBJECT, CmcdSchemes.OBJECT + "#object/br"))) }
        for (request in mediaRequests(2)) assertEquals(setOf("br"), byHeader(request).getValue("CMCD-Object").keys)
    }

    // TS 26.512 clause G.5.2.3: "The derivation and reporting of all metrics defined in CTA-5004 [70]." The four classes are provisioned: what the player has
    // to derive for the first media requests of a session is reported. The others depend on the media and the session (ot and bl for audio and video
    // objects, mtp once a throughput is measured, bs after a rebuffering, pr for a speed other than 1, d, dl, v when it is not 1) and are not asked of subtitles
    @Test
    fun case_39daa504ef91_theKeysOfTheFourClassesThatAPlayerCanDeriveForTheMediaRequestsAreReported() {
        triggerPlayback {
            playbackRequest(schemes = listOf(cmcd(CmcdSchemes.SESSION), cmcd(CmcdSchemes.OBJECT), cmcd(CmcdSchemes.REQUEST), cmcd(CmcdSchemes.STATUS)), contentId = "movie-42")
        }
        val keys = mediaRequests(2).flatMap { request -> byHeader(request).flatMap { it.value.keys } }.toSet()
        println("CMCD keys of the first media requests: $keys")
        assertTrue(keys.toString(), keys.containsAll(setOf("sid", "cid", "sf", "st", "br", "tb", "nor", "su", "rtp")))
        assertTrue("every key is a key of CTA-5004", keys.all { key -> CmcdSchemes.KEYS.values.any { key in it } })
    }

    // TS 26.512 clause 10.5.1: "the Media Player shall include in every CMCD report the content identifier of the media streaming asset being consumed in
    // the contentId property of the MetricsSession (see clause 9.5.3.2 of TS 26.510 [56])." The content-id of the 3GPP Service URL (table 12.4-1) is the
    // content identifier of the playback request: it is the cid key of every report
    @Test
    fun case_f17c05e06b7f_93fadf1acda6_theContentIdentifierOfThePlaybackRequestIsTheCidOfEveryRequest() {
        triggerPlayback { playbackRequest(schemes = listOf(cmcd(CmcdSchemes.SESSION)), contentId = "movie-42") }
        for (request in mediaRequests(2)) {
            val session = byHeader(request).getValue("CMCD-Session")
            assertEquals("movie-42", session["cid"])
            assertEquals("mds-1", session["sid"])
        }
    }

    // TS 26.512 clause 10.5.1: "The Media Player Entry may explicitly specify a set of CMCD keys to be reported (e.g., as required by clauses K.3.7 and
    // K.4.2.7 of ISO/IEC 23009-1 [32])." The entry names the encoded bit rate key, which the provisioned session scheme does not: it is reported in addition
    @Test
    fun case_731924c9c73d_aa00ce40fc05_theKeysThatTheMediaPlayerEntryNamesAreReportedInAdditionToThoseOfTheConfigurations() {
        triggerPlayback { playbackRequest(schemes = listOf(cmcd(CmcdSchemes.SESSION)), entries = listOf(ClientDataReportingEntry(keys = arrayListOf("br")))) }
        for (request in mediaRequests(2)) {
            val headers = byHeader(request)
            assertEquals(setOf("br"), headers.getValue("CMCD-Object").keys)
            assertEquals("mds-1", headers.getValue("CMCD-Session")["sid"])
        }
    }

    // TS 26.512 clause 10.5.1: "The currently effective Media Player Entry may restrict the subset of Service Locations and/or media object types for
    // which CMCD information is reported. These are honoured by the Media Player." The entry names the key br for the requests of the object type "m"
    // (the manifest says which media objects): a request of the text track is not one of them, and the same entry without the restriction is reported
    @Test
    fun case_0d8232f7904f_aa00ce40fc05_theMediaPlayerEntryRestrictsTheObjectTypesForWhichTheKeysOfTheEntryAreReported() {
        triggerPlayback { playbackRequest(entries = listOf(ClientDataReportingEntry(objectTypes = arrayListOf("m"), keys = arrayListOf("br")))) }
        for (request in mediaRequests(2)) assertNull("the object type of the request is not one of the entry", byHeader(request)["CMCD-Object"])
    }

    @Test
    fun case_0d8232f7904f_theSameEntryWithoutTheRestrictionIsReportedForTheRequests() {
        triggerPlayback { playbackRequest(entries = listOf(ClientDataReportingEntry(keys = arrayListOf("br")))) }
        for (request in mediaRequests(2)) assertEquals(setOf("br"), byHeader(request).getValue("CMCD-Object").keys)
    }

    // TS 26.512 clause 10.5.1: "If both the metricsConfiguration[ ] and the cmcdReporting are present in the configuration and settings API specified in
    // clause 13.2.4 and they configure different metrics, the Media Player shall report the union of the two sets." The session class is provisioned for
    // the playback and the application asks for the br key through the settings API
    @Test
    fun case_739d08c4157d_theMediaPlayerReportsTheUnionOfTheKeysOfTheConfigurationsAndOfTheSettingsOfTheApplication() {
        harness.adapter.getExoPlayerAdapter().setCmcdReporting(listOf("br"), null, null)
        triggerPlayback { playbackRequest(schemes = listOf(cmcd(CmcdSchemes.SESSION))) }
        for (request in mediaRequests(2)) {
            val headers = byHeader(request)
            assertTrue(headers.getValue("CMCD-Object").containsKey("br"))
            assertEquals("mds-1", headers.getValue("CMCD-Session")["sid"])
        }
    }

    // TS 26.512 clause G.5.2.3: "If values are configured via the Media Player configuration and settings API at reference point M7d/M11d (see clause 13.2.4)
    // and in the MPD, then the value provided on the M7d/M11d API shall take precedence as specified in clause 10.5.1." The content identifier of the
    // application and the one of the Media Player Entry differ: the one of the application is the cid
    @Test
    fun case_8e081ce763ac_b090cf0b5223_theValueOfTheSettingsApiTakesPrecedenceOverTheOneOfTheMediaPlayerEntry() {
        harness.adapter.getExoPlayerAdapter().setCmcdReporting(listOf("cid"), "app-cid", null)
        triggerPlayback { playbackRequest(entries = listOf(ClientDataReportingEntry(keys = arrayListOf("cid"), contentId = "entry-cid"))) }
        for (request in mediaRequests(2)) assertEquals("app-cid", byHeader(request).getValue("CMCD-Session")["cid"])
    }

    // TS 26.512 clause 10.5.1: "This value shall take precedence over any client data reporting mode indicated in the currently effective Media Player
    // Entry." The entry says headers, the application asks for the query argument: the request has the query argument and no CMCD header
    @Test
    fun case_ce34d470969a_theModeOfTheSettingsApiTakesPrecedenceOverTheModeOfTheMediaPlayerEntry() {
        harness.adapter.getExoPlayerAdapter().setCmcdUseQueryParameters(true)
        triggerPlayback { playbackRequest(schemes = listOf(cmcd(CmcdSchemes.SESSION)), entries = listOf(ClientDataReportingEntry(mode = ClientDataReportingModes.CMCD_HEADERS))) }
        for (request in mediaRequests(2)) {
            assertTrue(byHeader(request).isEmpty())
            assertEquals("mds-1", inQuery(request)!!["sid"])
        }
    }

    // The 3GPP Service URL asks for headers (table 12.4-1), the entry for the query argument: the headers are used
    @Test
    fun case_ce34d470969a_755f7899fc56_theModeOfTheServiceUrlTakesPrecedenceOverTheModeOfTheMediaPlayerEntry() {
        triggerPlayback {
            playbackRequest(
                schemes = listOf(cmcd(CmcdSchemes.SESSION)), mode = ClientDataReportingModes.CMCD_HEADERS, entries = listOf(ClientDataReportingEntry(mode = ClientDataReportingModes.CMCD_QUERY))
            )
        }
        for (request in mediaRequests(2)) {
            assertEquals("mds-1", byHeader(request).getValue("CMCD-Session")["sid"])
            assertNull(inQuery(request))
        }
    }

    // TS 26.512 clause 4.9.2: "The default transmission mode in this version of the present document is to report using HTTP request headers." A scheme of CMCD
    // is provisioned and nothing says how to report: the media requests carry the keys in the CMCD headers and have no CMCD query argument
    @Test
    fun case_ef3be8893d8f_theDefaultTransmissionModeOfCmcdIsTheHttpRequestHeaders() {
        triggerPlayback { playbackRequest(schemes = listOf(cmcd(CmcdSchemes.SESSION))) }
        for (request in mediaRequests(2)) {
            assertEquals("mds-1", byHeader(request).getValue("CMCD-Session")["sid"])
            assertNull(inQuery(request))
        }
    }

    // TS 26.512 clause 4.9.2: "The 5GMS-Aware Application may override this configuration." The application asks for the query argument through the settings
    // API, with no mode in the Service URL or the entry: the media requests carry the argument and no CMCD header
    @Test
    fun case_ef3be8893d8f_theApplicationMayOverrideTheTransmissionModeToTheQueryArgument() {
        harness.adapter.getExoPlayerAdapter().setCmcdUseQueryParameters(true)
        triggerPlayback { playbackRequest(schemes = listOf(cmcd(CmcdSchemes.SESSION))) }
        for (request in mediaRequests(2)) {
            assertTrue(byHeader(request).isEmpty())
            assertEquals("mds-1", inQuery(request)!!["sid"])
        }
    }

    // clause 10.5.1 as a whole for a playback: the classes of the provisioned schemes (session and request), the keys of the Media Player Entry (the bit
    // rate) in addition, the sid and the cid, in the headers; the object class has only what the entry names and the status class is not reported
    @Test
    fun case_47698e303517_theRequirementsOfClause10_5_1AreMetForAPlaybackWithSchemesAndAMediaPlayerEntry() {
        triggerPlayback {
            playbackRequest(
                schemes = listOf(cmcd(CmcdSchemes.SESSION), cmcd(CmcdSchemes.REQUEST)), contentId = "movie-42", entries = listOf(ClientDataReportingEntry(keys = arrayListOf("br")))
            )
        }
        val media = mediaRequests(2)
        // the keys of the request class that apply depend on the request (su in the first one, nor where a next object is known): the classes seen are those provisioned
        assertEquals(setOf("CMCD-Object", "CMCD-Request", "CMCD-Session"), media.flatMap { byHeader(it).keys }.toSet())
        for (request in media) {
            val headers = byHeader(request)
            assertEquals("movie-42", headers.getValue("CMCD-Session")["cid"])
            assertEquals("mds-1", headers.getValue("CMCD-Session")["sid"])
            assertEquals(setOf("br"), headers.getValue("CMCD-Object").keys)
            assertTrue(headers["CMCD-Request"].orEmpty().keys.all { it in CmcdSchemes.KEYS.getValue(CmcdSchemes.REQUEST) })
        }
    }
    private fun cmcdFrom(scheme: String, reportingStartOffset: Long?) =
        QoeMetricsRequest(scheme, 1, 5, ArrayList(), "cmcd-" + scheme.substringAfterLast(':'), reportingStartOffset = reportingStartOffset)

    // TS 26.510 clause 8.11.3.1 (reportingStartOffset): "The time offset (expressed in seconds) from the start of a media delivery session when the Media Client
    // is required to begin submitting metrics reports." The configuration of the CMCD per-object keys starts an hour after the start of the session: the
    // media requests of the first moments carry none of its keys, and the sid of the media delivery session, which the keys of a configuration do not
    // select, is still there. Without an offset the keys are reported from the first request
    @Test
    fun case_b59ab7a4713d_theKeysOfAConfigurationAreNotReportedBeforeItsStartOffsetAndAreReportedFromTheStartWithoutOne() {
        triggerPlayback { playbackRequest(schemes = listOf(cmcdFrom(CmcdSchemes.OBJECT, 3600))) }
        for (request in mediaRequests(2)) {
            assertNull("no per-object key before the offset", byHeader(request)["CMCD-Object"])
            assertEquals("mds-1", byHeader(request).getValue("CMCD-Session")["sid"])
        }
    }

    @Test
    fun case_b59ab7a4713d_aConfigurationWithoutAStartOffsetReportsItsKeysFromTheFirstMediaRequest() {
        triggerPlayback { playbackRequest(schemes = listOf(cmcdFrom(CmcdSchemes.OBJECT, null))) }
        for (request in mediaRequests(2)) assertTrue(byHeader(request).getValue("CMCD-Object").keys.containsAll(setOf("br", "tb")))
    }

    // The same table: "The value shall not be negative." A negative value is not one that a Media Access Function accepts, and a Media Player that is given
    // one starts at the start of the session (the offset counts as zero), not later: the keys are in the first requests
    @Test
    fun case_2cce061f8ca0_aNegativeStartOffsetCountsAsZeroAndTheKeysAreReportedFromTheStart() {
        triggerPlayback { playbackRequest(schemes = listOf(cmcdFrom(CmcdSchemes.OBJECT, -30))) }
        for (request in mediaRequests(2)) assertTrue(byHeader(request).getValue("CMCD-Object").keys.containsAll(setOf("br", "tb")))
    }

    // TS 26.512 clause 12.4: "The client-data-reporting-mode query parameter is used to select between different reporting modes for in-band client data
    // provided by the 5GMS Client at reference point M4." The Service URL asks for the query argument: the media requests carry the CMCD query argument and no
    // CMCD header (the other mode is that of the tests of the precedence)
    @Test
    fun case_4610600fbfa5_755f7899fc56_theClientDataReportingModeOfTheServiceUrlSelectsTheQueryArgumentInsteadOfTheHeaders() {
        triggerPlayback { playbackRequest(schemes = listOf(cmcd(CmcdSchemes.SESSION)), mode = ClientDataReportingModes.CMCD_QUERY) }
        for (request in mediaRequests(2)) {
            assertTrue(byHeader(request).isEmpty())
            assertEquals("mds-1", inQuery(request)!!["sid"])
        }
    }

    // TS 26.512 clause 6.2.3.2.1: "The Media Stream Handler in the 5GMS Client shall identify itself to the 5GMS AS at reference point M4 using a User-Agent
    // request header (see section 5.5.3 of RFC 7231 [25])", "If this product identifier is supplied, the optional product-version suffix shall be present." and
    // "The Media Stream Handler may additionally supply a comment element in the User-Agent request header containing vendor-specific information." The header
    // of the requests for the manifest and for the media is, by the grammar of RFC 7231 section 5.5.3 (a product, then products and comments), the product token
    // of the Media Stream Handler with its version first and the comment of the Media Stream Handler at the end; the content of the comment is
    // implementation choice (the specification is silent), here the Android release and the device model
    @Test
    fun case_2bad850c0a42_77166aa7eee7_7751c5a381db_everyRequestAtM4dHasTheUserAgentWithTheProductTokenOfTheMediaStreamHandlerItsVersionAndAComment() {
        triggerPlayback { playbackRequest() }
        mediaRequests(2)
        val all = requests.toList()
        assertTrue("the manifest and the media were requested", all.size >= 3)
        for (request in all) {
            val userAgent = request.getHeader("User-Agent")
            assertNotNull("User-Agent of ${request.path}", userAgent)
            val elements = Regex("""\([^)]*\)|[^\s()]+""").findAll(userAgent!!).map { it.value }.toList()
            assertTrue("the first element is the product token with its version: $userAgent", Regex("""5GMSMediaStreamHandler/\d+\.\d+\.\d+""").matches(elements.first()))
            // the comment that the Media Stream Handler supplies after the products (the Media3 library has one of its own, inside)
            assertEquals("the comment of the Media Stream Handler ends the header: $userAgent", "(Android ${android.os.Build.VERSION.RELEASE}; ${android.os.Build.MODEL})", elements.last())
        }
    }
}
