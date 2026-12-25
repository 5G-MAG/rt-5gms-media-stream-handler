package com.fivegmag.a5gmsmediastreamhandler.controller

import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.StatusInformation
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.ExoPlayerAdapter
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.IExoPlayerAdapter
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.QoeMetricsReporterExoplayer
import com.fivegmag.a5gmsmediastreamhandler.service.OutgoingMessageHandler
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The status information pathmetrics of the Media Player (TS 26.512 V19.3.0 table 13.2.6-1, case 458dd4e5cc8e): "A data blob of metrics for each configured
 * metrics collecting scheme." Implementation choice (the specification is silent): the outer array has one member for each scheme that a metrics
 * reporting configuration of the media delivery session configures (in the order of the configurations), each member holds the report that the metrics
 * collection of each configuration of that scheme gives at the time of the query (a report is a data blob: the XML of the scheme), and reading it resets
 * no collected metric.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class PathMetricsStatusTest {
    private val adapter: IExoPlayerAdapter = mockk(relaxed = true)
    private val controller: QoEMetricsReportingController

    init {
        every { adapter.eventBus } returns org.greenrobot.eventbus.EventBus.getDefault()
        controller = QoEMetricsReportingController(adapter, mockk<OutgoingMessageHandler>(relaxed = true))
        controller.reportingClientId = "client"
        QoEMetricsReportingController::class.java.getDeclaredField("recordingSessionId").also { it.isAccessible = true }.set(controller, "session")
    }

    private fun request(id: String, scheme: String): QoeMetricsRequest = mockk<QoeMetricsRequest>(relaxed = true).also {
        every { it.metricsReportingConfigurationId } returns id
        every { it.scheme } returns scheme
    }

    private fun put(name: String, key: String, value: Any) {
        val field = QoEMetricsReportingController::class.java.getDeclaredField(name).also { it.isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(controller) as MutableMap<String, Any>)[key] = value
    }

    private fun reporting(id: String, scheme: String, report: String) {
        val reporter = mockk<QoeMetricsReporterExoplayer>(relaxed = true)
        val request = request(id, scheme)
        every { reporter.getQoeMetricsReport(request, any(), any()) } returns report
        put("lastQoeMetricsRequestsById", id, request)
        put("activeQoeMetricsReporterById", id, reporter)
    }

    private fun provider(): () -> List<List<String>> {
        val given = slot<(() -> List<List<String>>)?>()
        controller.initialize()
        verify { adapter.setPathMetricsProvider(captureNullable(given)) }
        return given.captured!!
    }

    @Test
    fun case_458dd4e5cc8e_theMetricsCollectionOffersItsMetricsToTheStatusInformation() {
        assertNotNull(provider())
    }

    @Test
    fun case_458dd4e5cc8e_withoutAConfiguredSchemeThereAreNoMetrics() {
        assertEquals(emptyList<List<String>>(), provider()())
    }

    @Test
    fun case_458dd4e5cc8e_eachConfiguredSchemeHasItsMembersInTheOrderOfTheConfigurations() {
        reporting("qoe-1", "urn:3GPP:ns:PSS:DASH:QM10", "<QoeReport id=\"1\"/>")
        reporting("vr-1", "urn:3GPP:ns:PSS:DASH:VRQM", "<QoeReport id=\"2\"/>")
        reporting("qoe-2", "urn:3GPP:ns:PSS:DASH:QM10", "<QoeReport id=\"3\"/>")
        assertEquals(
            listOf(listOf("<QoeReport id=\"1\"/>", "<QoeReport id=\"3\"/>"), listOf("<QoeReport id=\"2\"/>")),
            provider()()
        )
    }

    @Test
    fun case_458dd4e5cc8e_aConfigurationWhoseMetricsCannotBeReadIsLeftOut() {
        reporting("qoe-1", "urn:3GPP:ns:PSS:DASH:QM10", "<QoeReport/>")
        val failing = mockk<QoeMetricsReporterExoplayer>(relaxed = true)
        val request = request("qoe-2", "urn:3GPP:ns:PSS:DASH:QM10")
        every { failing.getQoeMetricsReport(request, any(), any()) } throws IllegalStateException("no player")
        put("lastQoeMetricsRequestsById", "qoe-2", request)
        put("activeQoeMetricsReporterById", "qoe-2", failing)
        assertEquals(listOf(listOf("<QoeReport/>")), provider()())
    }

    @Test
    fun case_458dd4e5cc8e_readingTheMetricsResetsNothing() {
        val reporter = mockk<QoeMetricsReporterExoplayer>(relaxed = true)
        val request = request("qoe-1", "urn:3GPP:ns:PSS:DASH:QM10")
        every { reporter.getQoeMetricsReport(request, any(), any()) } returns "<QoeReport/>"
        put("lastQoeMetricsRequestsById", "qoe-1", request)
        put("activeQoeMetricsReporterById", "qoe-1", reporter)
        provider()()
        verify(exactly = 0) { reporter.resetState() }
        verify(exactly = 0) { reporter.reset() }
    }

    @Test
    fun case_458dd4e5cc8e_theMediaPlayerGivesWhatTheMetricsCollectionOffers() {
        val player = ExoPlayerAdapter()
        assertEquals(emptyList<List<String>>(), player.getStatusInformation(StatusInformation.PATH_METRICS))
        player.setPathMetricsProvider { listOf(listOf("<QoeReport/>")) }
        assertEquals(listOf(listOf("<QoeReport/>")), player.getStatusInformation(StatusInformation.PATH_METRICS))
        player.setPathMetricsProvider(null)
        assertEquals(emptyList<List<String>>(), player.getStatusInformation(StatusInformation.PATH_METRICS))
    }
}
