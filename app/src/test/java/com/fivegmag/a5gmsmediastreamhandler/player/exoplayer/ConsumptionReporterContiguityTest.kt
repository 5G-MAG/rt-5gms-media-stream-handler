package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.Format
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.MediaLoadData
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.eventbus.DownstreamFormatChangedEvent
import io.mockk.every
import io.mockk.mockk
import org.greenrobot.eventbus.EventBus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/**
 * ProjectTrackers issue 177, cases f7d3ac21ebbd and f982bf7a216d: the consumption reporting units of a media type describe continuous periods
 * (a start time and a duration) and follow each other with no discontinuity, also when the Representation changes more than once between two
 * reports.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ConsumptionReporterContiguityTest {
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

    private fun selected(representationId: String, mimeType: String = "video/mp4") {
        val format = Format.Builder().setId(representationId).setContainerMimeType(mimeType).build()
        bus.post(DownstreamFormatChangedEvent(mockk<AnalyticsListener.EventTime>(relaxed = true), MediaLoadData(1, 2, format, 0, null, 0L, 0L)))
    }

    private fun units(): List<JsonNode> =
        ObjectMapper().readTree(reporter.getConsumptionReport("client", ConsumptionRequest())).get("consumptionReportingUnits").toList()

    // the start times have a resolution of a second: a pause of more than a second makes the start times of the units differ
    private fun pause() = Thread.sleep(1100)

    private fun start(unit: JsonNode): Long = Instant.parse(unit.get("startTime").asText()).epochSecond

    private fun assertContiguous(units: List<JsonNode>) {
        for (i in 0 until units.size - 1) {
            assertEquals(
                "unit ${i + 1} starts where unit $i ends",
                start(units[i]) + units[i].get("duration").asLong(),
                start(units[i + 1])
            )
        }
    }

    @Test
    fun f982bf7a216d_theUnitsAreContiguousAfterTwoChangesOfTheRepresentationBetweenTwoReports() {
        selected("v1")
        pause()
        selected("v2")
        pause()
        selected("v3")
        val reported = units()
        assertEquals(listOf("v1", "v2", "v3"), reported.map { it.get("mediaConsumed").asText() })
        assertContiguous(reported)
    }

    @Test
    fun f7d3ac21ebbd_aUnitThatEndedKeepsItsOwnPeriodWhenTheRepresentationChangesAgain() {
        selected("v1")
        pause()
        selected("v2")
        pause()
        selected("v3")
        val reported = units()
        // the first unit lasts from its start to the start of the second, one pause, and not to the start of the third
        assertEquals(start(reported[1]) - start(reported[0]), reported[0].get("duration").asLong())
        assertEquals(start(reported[2]) - start(reported[1]), reported[1].get("duration").asLong())
    }

    @Test
    fun f982bf7a216d_theUnitsOfEachMediaTypeAreContiguousWhenTwoMediaTypesAreConsumed() {
        selected("v1")
        selected("a1", "audio/mp4")
        pause()
        selected("v2")
        pause()
        selected("v3")
        val reported = units()
        assertContiguous(reported.filter { it.get("mediaConsumed").asText().startsWith("v") })
        assertEquals(listOf("v1", "a1", "v2", "v3"), reported.map { it.get("mediaConsumed").asText() })
    }
}
