package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmsmediastreamhandler.MediaSessionHandlerHarness
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.helpers.MetricReportingSchemes
import com.fivegmag.a5gmscommonlibrary.helpers.Metrics
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsResponse
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.QoeSchemaValidator
import com.fivegmag.a5gmscommonlibrary.helpers.CmcdSchemes
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.models.EntryPoint
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import com.fivegmag.a5gmscommonlibrary.session.ClientDataReportingEntry
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The QoE metrics report that the Media Stream Handler gives the Media Session Handler (TS 26.512 clause 11.4.3.2, TS 26.510 clause 5.6.3): the Media
 * Session Handler hands the metrics requests with the playback request (TRIGGER_PLAYBACK at M11d), the real Media3 player plays a presentation of a
 * MockWebServer, and what the Media Stream Handler sends back (REPORT_QOE_METRICS) is read. The presentation is subtitles in TTML, which Media3 plays
 * without a decoder of the device; the report is made from what the player did (the manifest, the requests, the Representation, the buffer).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class QoeMetricsSessionTest {
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val harness = MediaSessionHandlerHarness().start().withRealPlayer()
    private val application get() = org.robolectric.RuntimeEnvironment.getApplication()

    // a video Adaptation Set that the manifest protects (the Media3 player of a test without a video decoder does not play it) and the subtitles that it does
    private val manifest = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" xmlns:cenc="urn:mpeg:cenc:2013" type="static" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011" mediaPresentationDuration="PT600S">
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

    private fun serve(on: MockWebServer) {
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

    private fun qm10(id: String, samplingPeriod: Long = 1, interval: Long? = null, vararg metrics: String) =
        QoeMetricsRequest(MetricReportingSchemes.THREE_GPP_DASH_METRIC_REPORTING, samplingPeriod, interval, ArrayList(metrics.toList()), id)

    private fun vr(id: String) = QoeMetricsRequest(MetricReportingSchemes.THREE_GPP_VR_METRIC_REPORTING, 1, null, ArrayList(), id)

    private fun playbackRequest(configurations: List<QoeMetricsRequest>) = PlaybackRequest(
        arrayListOf(EntryPoint(server.url("/manifest.mpd").toString(), ContentTypes.DASH, null)), ConsumptionRequest(), ArrayList(configurations), "stream-1",
        mediaDeliverySessionIdentifier = "00ab12cd34ef"
    )

    // the Media Session Handler asks the Media Stream Handler to play: the message of reference point M11d
    private fun triggerPlayback(build: () -> PlaybackRequest) {
        serve(server)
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

    // the application plays the subtitles for a while and stops the player: the media delivery session is finished (the player is IDLE)
    private fun playAndStop(seconds: Long = 0) {
        mediaRequests(2)
        if (seconds > 0) shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(seconds))
        harness.adapter.getExoPlayerAdapter().stop()
        shadowOf(Looper.getMainLooper()).idle()
    }

    // the reports that the Media Stream Handler sent to the Media Session Handler so far, by the identifier of the metrics reporting configuration
    private fun reports(): Map<String, String> = harness.sent(SessionHandlerMessageTypes.REPORT_QOE_METRICS).associate {
        it.classLoader = QoeMetricsResponse::class.java.classLoader
        val response = it.getParcelable<QoeMetricsResponse>("qoeMetricsResponse")!!
        response.metricsReportingConfigurationId!! to response.metricsString
    }

    private fun count(xml: String, element: String) = Regex("<$element[ />]").findAll(xml).count()

    // TS 26.510 clause 5.6.3: "If metrics are to be reported for the session, the Media Session Handler shall request the Media Access Function to create a
    // metrics collection job." and TS 26.512 clause 4.9.2: "If metrics are reported for the session, the Media Session Handler shall request the Media Player
    // to create a metrics collection job." The Media Session Handler hands the metrics reporting configurations with the playback request; each of them gets
    // a job in the Media Stream Handler, which collects what the configuration lists (TS 26.501 clause 5.5.2: "The configuration for the metrics collection
    // job is sent to the Media Player (i.e. which metrics should be measured) along with the measurement resolution interval).")
    @Test
    fun case_4228cc69facc_97c2522f118f_4ed61c564490_0d4533007356_everyMetricsReportingConfigurationOfThePlaybackRequestGetsAJobThatCollectsItsMetrics() {
        triggerPlayback { playbackRequest(listOf(qm10("qoe-rep", 1, null, Metrics.REP_SWITCH_LIST), qm10("qoe-buffer", 1, null, Metrics.BUFFER_LEVEL), vr("qoe-vr"))) }
        playAndStop()
        val reports = reports()
        assertEquals(setOf("qoe-rep", "qoe-buffer", "qoe-vr"), reports.keys)
        assertEquals(1, count(reports.getValue("qoe-rep"), "RepSwitchList"))
        assertEquals(0, count(reports.getValue("qoe-rep"), "BufferLevel"))
        assertEquals(1, count(reports.getValue("qoe-buffer"), "BufferLevel"))
        assertEquals(0, count(reports.getValue("qoe-buffer"), "RepSwitchList"))
        assertTrue(reports.getValue("qoe-vr").contains("vrMetricSchemaVersion"))
    }

    // TS 26.510 table 8.11.3-1: "If present, a non-empty list of QoE metrics, each indicated using a fully-qualified term identifier from a controlled
    // vocabulary, which shall be collected and reported by the Media Client." and, when the list is omitted, the complete (or default, as applicable) set of
    // metrics of the scheme: all the metrics that the player can make are in the report
    @Test
    fun case_5fd21acec029_f4fab6f4c27b_aConfigurationWithoutAMetricsListCollectsTheCompleteSetOfTheScheme() {
        triggerPlayback { playbackRequest(listOf(qm10("qoe-all", 1))) }
        playAndStop()
        val xml = reports().getValue("qoe-all")
        for (metric in listOf("RepSwitchList", "BufferLevel", "MPDInformation", "AvgThroughput", "PlayList", "deviceinformation")) {
            assertEquals("the report has $metric once", 1, count(xml, "(sup:)?$metric"))
        }
        assertTrue("the Representation that the real player selected", xml.contains("representationId=\"subs-en\""))
    }

    // TS 26.510 table 8.11.3-1: "The time interval between successive metrics reports to be sent by the Media Session Handler. The value shall be greater
    // than zero. If not specified, a single final report shall be sent after the media delivery session has ended." The configuration has no reporting
    // interval: nothing is reported while the media plays and one report per configuration when the player is stopped
    @Test
    fun case_2052c825a19e_withoutAReportingIntervalASingleFinalReportIsSentWhenTheSessionHasEnded() {
        triggerPlayback { playbackRequest(listOf(qm10("qoe-1", 1))) }
        mediaRequests(2)
        // the user pauses the player for half a minute (a player that plays without decoders makes no progress, which Media3 takes for a stuck player after 10 s)
        exoPlayer().playWhenReady = false
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(30))
        assertEquals("the player has not failed", null, exoPlayer().playerError)
        assertTrue("no report while the session runs", harness.sent(SessionHandlerMessageTypes.REPORT_QOE_METRICS).isEmpty())
        harness.adapter.getExoPlayerAdapter().stop()
        assertEquals(1, harness.sent(SessionHandlerMessageTypes.REPORT_QOE_METRICS).size)
        harness.adapter.getExoPlayerAdapter().stop()
        assertEquals("nothing more is reported for the session that has ended", 1, harness.sent(SessionHandlerMessageTypes.REPORT_QOE_METRICS).size)
    }

    // TS 26.510 table 8.11.3-1: "The time interval the Media Client should wait between sampling the QoE metrics specified by this Metrics Reporting
    // Configuration. The value shall be greater than zero." The buffer level is sampled at that interval: three seconds of a configuration with a sampling
    // period of one second give a sample for each second, a period of zero gives no periodic sample (only the one at the end of the report)
    @Test
    fun case_2db1862887bb_df5613d9f3c8_theBufferLevelIsSampledAtTheSamplingPeriodOfTheConfiguration() {
        triggerPlayback { playbackRequest(listOf(qm10("sampled", 1, null, Metrics.BUFFER_LEVEL), qm10("unsampled", 0, null, Metrics.BUFFER_LEVEL))) }
        playAndStop(3)
        val reports = reports()
        assertTrue(reports.getValue("sampled"), count(reports.getValue("sampled"), "BufferLevelEntry") >= 4)
        assertEquals(reports.getValue("unsampled"), 1, count(reports.getValue("unsampled"), "BufferLevelEntry"))
    }

    // The schema of the report types recordingSessionId as hexBinary, so the identifiers of the tests are hexadecimal (the identifier is chosen by the Media AF).
    // TS 26.512 clause 11.4.3.2: "In both cases, the QoEReport@recordingSessionId attribute shall be populated with the media delivery session identifier."
    // and TS 26.510 clause 9.5.3.1: "Metrics schemes specified by 3GPP shall make provision to convey the media delivery session identifier in their metrics
    // reports." The reports of the QM10 scheme and of the virtual reality scheme carry the identifier of the playback request
    @Test
    fun case_351b47c70ca5_c688987c5b97_theQoeReportsCarryTheMediaDeliverySessionIdentifierInRecordingSessionId() {
        triggerPlayback { playbackRequest(listOf(qm10("qoe-1", 1), vr("qoe-vr"))) }
        playAndStop()
        for ((id, xml) in reports()) {
            val ids = Regex("""<QoeReport [^>]*recordingSessionId="([^"]*)"""").findAll(xml).map { it.groupValues[1] }.toList()
            assertEquals("the report of $id", listOf("00ab12cd34ef"), ids)
        }
        assertEquals(2, reports().size)
    }

    // TS 26.510 clause 9.5.3.1: "Metrics reports shall be submitted by the metrics reporting entity in a format specified by the metrics scheme in
    // question." and TS 26.512 clause 11.4.3.1: "Metrics reports shall be submitted to the 5GMS AF in a format specified by the metrics reporting scheme in
    // question." The format of the scheme urn:3GPP:ns:PSS:DASH:QM10 is the quality reporting document of TS 26.247 (clause 11.4.3.2 of TS 26.512: "metrics
    // shall be reported by the Media Session Handler according to the quality reporting scheme specified in clause 10.5 of TS 26.247 [7]."), here the
    // report of a real session, checked against the XML schema of that document
    @Test
    fun case_49a6d841761b_641dba06b978_50bc392cb964_3bba5838049e_theReportOfTheQm10SchemeIsTheXmlDocumentOfTheReceptionReportSchema() {
        triggerPlayback { playbackRequest(listOf(qm10("qoe-all", 1))) }
        playAndStop(2)
        val xml = reports().getValue("qoe-all")
        assertTrue(xml, xml.startsWith("<?xml"))
        assertTrue(xml, xml.contains("<ReceptionReport "))
        assertTrue(xml, xml.contains("xmlns=\"urn:3gpp:metadata:2017:HSD:receptionreport\""))
        QoeSchemaValidator.validate(xml)
    }

    // TS 26.512 clause 4.7.5: "Metrics relating to Virtual Reality media, as specified in clause 9.3 of TS 26.118 [42], may be listed in a Client Metrics
    // Reporting Configuration." Clause 11.4.1 of the same specification has the Media Session Handler report them to the 5GMSd AF as clause 11.4.3.2 says.
    // The configuration of the virtual reality scheme gets a report in the extended format of TS 26.118, which validates against its schema; the device
    // information is the metric that the player can source
    @Test
    fun case_ff5e8bedd3a4_3bd17ebe72e1_aConfigurationOfTheVirtualRealitySchemeGetsAReportInTheExtendedFormat() {
        triggerPlayback { playbackRequest(listOf(vr("qoe-vr"))) }
        playAndStop()
        val xml = reports().getValue("qoe-vr")
        assertTrue(xml, xml.contains("xsi:type=\"vr:VrQoeReportType\""))
        assertTrue(xml, xml.contains("<vr:vrMetricSchemaVersion>1</vr:vrMetricSchemaVersion>"))
        assertTrue(xml, xml.contains("<vr:deviceIdentifier>"))
        QoeSchemaValidator.validateVr(xml)
    }
}
