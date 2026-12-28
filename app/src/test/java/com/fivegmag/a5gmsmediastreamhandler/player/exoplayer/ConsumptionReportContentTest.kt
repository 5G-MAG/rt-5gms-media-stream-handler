package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.source.MediaLoadData
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.eventbus.DownstreamFormatChangedEvent
import com.fivegmag.a5gmscommonlibrary.models.CellIdentifierType
import com.fivegmag.a5gmscommonlibrary.models.Snssai
import com.fivegmag.a5gmscommonlibrary.models.TypedLocation
import io.mockk.every
import io.mockk.mockk
import org.greenrobot.eventbus.EventBus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What a consumption report says about the media that the Media Player consumes (TS 26.510 clause 9.6.3 and clause 5.3.6.1): the report of the Media
 * Stream Handler is the ConsumptionReport JSON that the Media Session Handler submits to the Media AF, made here from the events that the real
 * player raises when it selects a Representation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class ConsumptionReportContentTest {
    private val bus = EventBus.builder().build()
    private val adapter = mockk<IExoPlayerAdapter>(relaxed = true)
    private val reporter: ConsumptionReporterExoplayer

    init {
        every { adapter.eventBus } returns bus
        every { adapter.getContentIdentifier() } returns null
        reporter = ConsumptionReporterExoplayer(adapter)
        reporter.initialize()
    }

    @After
    fun tearDown() = reporter.reset()

    private fun selected(format: Format) {
        bus.post(DownstreamFormatChangedEvent(mockk<AnalyticsListener.EventTime>(relaxed = true), MediaLoadData(1, 2, format, 0, null, 0L, 0L)))
    }

    private fun selected(representationId: String, mimeType: String) = selected(Format.Builder().setId(representationId).setContainerMimeType(mimeType).build())

    private fun report(request: ConsumptionRequest = ConsumptionRequest()): JsonNode = ObjectMapper().readTree(reporter.getConsumptionReport("client", request))

    private fun units(request: ConsumptionRequest = ConsumptionRequest()): List<JsonNode> = report(request).get("consumptionReportingUnits").toList()

    private val mpd = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011" mediaPresentationDuration="PT10S">
  <Period id="p1">
    <AdaptationSet id="1" contentType="video" mimeType="video/mp4">
      <SegmentTemplate timescale="1" duration="2" startNumber="1" initialization="${'$'}RepresentationID${'$'}/init.mp4" media="${'$'}RepresentationID${'$'}/s${'$'}Number${'$'}.m4s"/>
      <Representation id="video-720p-avc" bandwidth="2500000" width="1280" height="720" codecs="avc1.4d401f"/>
    </AdaptationSet>
    <AdaptationSet id="2" contentType="audio" mimeType="audio/mp4" lang="en">
      <SegmentTemplate timescale="1" duration="2" startNumber="1" initialization="${'$'}RepresentationID${'$'}/init.mp4" media="${'$'}RepresentationID${'$'}/s${'$'}Number${'$'}.m4s"/>
      <Representation id="audio-en-aac" bandwidth="128000" codecs="mp4a.40.2" audioSamplingRate="48000"/>
    </AdaptationSet>
  </Period>
</MPD>""".toByteArray()

    // TS 26.512 clause 11.3.3.2: "The mediaConsumed property shall indicate the content identifier currently being consumed (if known to the 5GMS Client)
    // and which DASH Representation is currently selected by the Media Player for the DASH Adaptation Set in question by citing the value of its
    // Representation@id from the DASH MPD." The Media Player of the Media Stream Handler selects the Representations of the manifest that it parsed: the Representation of the unit is the id that the MPD gives
    @Test
    fun case_b28b80a67723_ef3ee58c58a4_e3cc32a67f71_theMediaConsumedIsTheRepresentationIdOfTheDashManifestThatThePlayerSelected() {
        val manifest = DashManifestParser().parse(android.net.Uri.parse("http://5gmsd.example/live/manifest.mpd"), mpd.inputStream())
        val representations = manifest.getPeriod(0).adaptationSets.flatMap { it.representations }
        assertEquals(listOf("video-720p-avc", "audio-en-aac"), representations.map { it.format.id })
        selected(representations[0].format)
        selected(representations[1].format)
        assertEquals(listOf("video-720p-avc", "audio-en-aac"), units().map { it.get("mediaConsumed").asText() })
        // with the content identifier, which clause 11.3.3.2 puts in front, the Representation@id is still the last element of the value
        every { adapter.getContentIdentifier() } returns "movie-42"
        selected(representations[0].format.buildUpon().setId("video-1080p-avc").build())
        assertEquals("movie-42|video-1080p-avc", units().last().get("mediaConsumed").asText())
    }

    // TS 26.512 clause 11.3.3.1: "A separate Consumption Reporting Unit shall be reported in the consumptionReportingUnits array for each DASH Adaptation Set
    // currently selected for presentation by the Media Player." The selected video and audio Adaptation Sets each have their own unit, and the change of
    // the Representation of one does not end the unit of the other
    @Test
    fun case_6eec5658cbc1_0f1883a0b694_everyAdaptationSetThatIsSelectedHasItsOwnUnitAndTheChangeOfOneDoesNotEndTheOther() {
        selected("video-720p", "video/mp4")
        selected("audio-en", "audio/mp4")
        val first = units()
        assertEquals(listOf("video-720p", "audio-en"), first.map { it.get("mediaConsumed").asText() })
        reporter.resetState()
        selected("video-1080p", "video/mp4")
        val second = units()
        // the video has a new unit after the one of the Representation that it left; the unit of the audio is still the one in progress
        assertEquals(listOf("video-720p", "audio-en", "video-1080p"), second.map { it.get("mediaConsumed").asText() })
        assertEquals(first[1].get("startTime").asText(), second[1].get("startTime").asText())
    }

    // Table 9.6.3.1-1: "A list of consumption reporting units, ordered by start time." The units are in the order in which their media started to be
    // consumed, also when the media of another type changes in between and in the report that follows
    @Test
    fun case_a6c7b8585b98_39f5e999acd2_theUnitsAreOrderedByStartTime() {
        selected("video-720p", "video/mp4")
        Thread.sleep(1100)
        selected("audio-en", "audio/mp4")
        Thread.sleep(1100)
        selected("video-1080p", "video/mp4")
        val startTimes = units().map { it.get("startTime").asText() }
        assertEquals(listOf("video-720p", "audio-en", "video-1080p"), units().map { it.get("mediaConsumed").asText() })
        assertTrue("the start times increase: $startTimes", startTimes[0] < startTimes[1] && startTimes[1] < startTimes[2])
        reporter.resetState()
        val next = units().map { it.get("startTime").asText() }
        assertEquals(next.sorted(), next)
    }

    // Table 9.6.3.2-1, startTime (DateTime, 1..1): "The time when this consumption reporting unit started." with the data type of clause 7.3.2: "An absolute date
    // and time expressed using the OpenAPI date-time string format." The start time of the unit is that of the moment at which the player selected the
    // Representation, in the date-time format of the OpenAPI (RFC 3339), and the unit that starts later does not start before it
    @Test
    fun case_d2866fb6dcdd_theStartTimeIsTheMomentOfTheSelectionInTheOpenApiDateTimeFormat() {
        val before = System.currentTimeMillis()
        selected("video-720p", "video/mp4")
        selected("audio-en", "audio/mp4")
        val after = System.currentTimeMillis()
        val startTimes = units().map { it.get("startTime").asText() }
        assertEquals(2, startTimes.size)
        for (startTime in startTimes) {
            assertTrue("$startTime is a date-time", Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?(Z|[+-]\d{2}:\d{2})""").matches(startTime))
            val at = java.time.OffsetDateTime.parse(startTime).toInstant().toEpochMilli()
            // the time of the unit has whole seconds, so it can be up to a second before the moment of the selection
            assertTrue("$startTime is not at the selection ($before to $after)", at >= before / 1000 * 1000 && at <= after)
        }
        assertTrue(startTimes[0] <= startTimes[1])
    }

    // the start times and the durations have whole seconds: begin the test just after a second has begun, so that a few milliseconds do not cross a boundary
    private fun awaitStartOfASecond() {
        while (System.currentTimeMillis() % 1000 !in 20..300) Thread.sleep(10)
    }

    // Table 9.6.3.2-1, duration: "The value shall not be negative. Media consumed for less than 1 second should be reported with duration = 0. For
    // consumption reporting units describing the currently consumed media, this shall indicate the duration so far." A unit that was consumed for more than
    // two seconds has the whole seconds as its duration, and the unit in progress shows the duration so far in each report
    @Test
    fun case_a6c866050d40_theDurationIsTheWholeSecondsSoFarForTheCurrentMediaAndNeverNegative() {
        awaitStartOfASecond()
        selected("video-720p", "video/mp4")
        assertEquals("less than a second: 0", 0, units().single().get("duration").asInt())
        Thread.sleep(2100)
        val soFar = units().single().get("duration").asInt()
        assertTrue("the duration so far is 2 seconds, it is $soFar", soFar in 2..3)
        selected("video-1080p", "video/mp4")
        val all = units()
        assertEquals(listOf("video-720p", "video-1080p"), all.map { it.get("mediaConsumed").asText() })
        assertTrue("the unit that ended keeps the period that it lasted", all[0].get("duration").asInt() in 2..3)
        assertTrue(all.all { it.get("duration").asInt() >= 0 })
    }

    // TS 26.510 clause 5.3.6.2: "The location(s) of the UE (or remote peer outside the Media Delivery System) when the media was consumed shall be included
    // in every ConsumptionReportingUnit (see clause 9.6.3.2) if the locationReporting property in the Client Consumption Reporting Configuration is set to true."
    @Test
    fun case_0fe2bcb9ebfe_5ef53bd644b9_everyUnitHasTheLocationsWhenLocationReportingIsTrueAndNoUnitHasThemWhenItIsFalse() {
        // the first unit is under way when the UE is located; the second one starts after that and must have the location as well
        selected("video-720p", "video/mp4")
        reporter.onLocationsUpdated(listOf(TypedLocation(CellIdentifierType.NCGI, "001011000")))
        selected("audio-en", "audio/mp4")
        val withLocation = units(ConsumptionRequest(locationReporting = true))
        assertEquals(2, withLocation.size)
        for (unit in withLocation) {
            assertEquals(listOf("001011000"), unit.get("locations").map { it.get("location").asText() })
        }
        val without = units(ConsumptionRequest(locationReporting = false))
        assertEquals(2, without.size)
        assertTrue(without.none { it.has("locations") })
    }

    // Table 9.6.3.2-1, dataNetworkName (Dnn, 0..1): "The name of the Data Network in which the media was consumed."
    @Test
    fun case_3684194503d2_theUnitCarriesTheNameOfTheDataNetworkInWhichTheMediaWasConsumedWhenItIsKnown() {
        selected("video-720p", "video/mp4")
        assertFalse("0..1: a Data Network that is not known is left out", units().single().has("dataNetworkName"))
        reporter.setAccessNetworkIdentity(null, "internet")
        selected("video-1080p", "video/mp4")
        val unit = units().last()
        assertEquals("internet", unit.get("dataNetworkName").asText())
        assertFalse(unit.has("sliceInfo"))
    }

    // Table 9.6.3.2-1, sliceInfo (Snssai, 0..1): "Identifying the network slice in which the media was consumed." The slice of TS 29.571 has the slice/service
    // type and the optional slice differentiator
    @Test
    fun case_f255ec7123c2_theUnitCarriesTheNetworkSliceInWhichTheMediaWasConsumedWhenItIsKnown() {
        selected("video-720p", "video/mp4")
        assertFalse("0..1: a slice that is not known is left out", units().single().has("sliceInfo"))
        reporter.setAccessNetworkIdentity(Snssai(1, "00007B"), null)
        selected("video-1080p", "video/mp4")
        val unit = units().last()
        assertEquals(1, unit.get("sliceInfo").get("sst").asInt())
        assertEquals("00007B", unit.get("sliceInfo").get("sd").asText())
        assertFalse(unit.has("dataNetworkName"))
    }
}
