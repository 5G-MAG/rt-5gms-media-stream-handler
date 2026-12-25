package com.fivegmag.a5gmsmediastreamhandler.controller

import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.IExoPlayerAdapter
import com.fivegmag.a5gmsmediastreamhandler.service.OutgoingMessageHandler
import io.mockk.mockk
import org.greenrobot.eventbus.EventBus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class QoEMetricsReportingControllerTest {

    private lateinit var controller: QoEMetricsReportingController
    private val mockExoPlayerAdapter: IExoPlayerAdapter = mockk(relaxed = true)

    // the tests post the player events on the default bus: the adapter hands out that bus
    init {
        io.mockk.every { mockExoPlayerAdapter.eventBus } returns org.greenrobot.eventbus.EventBus.getDefault()
    }
    private val mockOutgoingMessageHandler: OutgoingMessageHandler = mockk(relaxed = true)

    @Before
    fun setUp() {
        controller = QoEMetricsReportingController(mockExoPlayerAdapter, mockOutgoingMessageHandler)
        controller.reportingClientId = "test-client-id"
    }

    @Test
    fun handleTriggerPlayback_initializesReporters() {
        // Given
        val scheme = "urn:3GPP:ns:PSS:DASH:QM10" // Hardcoded scheme from MetricReportingSchemes.THREE_GPP_DASH_METRIC_REPORTING
        val qoeMetricsRequest = mockk<com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest>(relaxed = true)
        io.mockk.every { qoeMetricsRequest.scheme } returns scheme
        io.mockk.every { qoeMetricsRequest.metricsReportingConfigurationId } returns "config-1"

        val playbackRequest = mockk<com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest>(relaxed = true)
        io.mockk.every { playbackRequest.mediaStreamingSessionIdentifier } returns "session-1"
        io.mockk.every { playbackRequest.qoeMetricsRequests } returns arrayListOf(qoeMetricsRequest)

        // When
        controller.initialize() // Registers the reporters
        controller.handleTriggerPlayback(playbackRequest)

        // Then
        // We can't see the private map, but we can verify it *tries* to report later.
        // Or we can verify no crash occurred.
    }

    @Test
    fun triggerQoeMetricsReports_sendsMessage() {
        // Given
        val scheme = "urn:3GPP:ns:PSS:DASH:QM10"
        val qoeMetricsRequest = mockk<com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest>(relaxed = true)
        io.mockk.every { qoeMetricsRequest.scheme } returns scheme
        io.mockk.every { qoeMetricsRequest.metricsReportingConfigurationId } returns "config-1"
        // Ensure getMpdInformation returns a list (empty or not) to avoid null pointer in reporter
        io.mockk.every { qoeMetricsRequest.metrics } returns ArrayList()
        io.mockk.every { qoeMetricsRequest.reportingInterval } returns 1000L

        val playbackRequest = mockk<com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest>(relaxed = true)
        io.mockk.every { playbackRequest.mediaStreamingSessionIdentifier } returns "session-1"
        io.mockk.every { playbackRequest.qoeMetricsRequests } returns arrayListOf(qoeMetricsRequest)

        controller.initialize()
        controller.handleTriggerPlayback(playbackRequest)

        // When
        controller.triggerQoeMetricsReports()

        // Then
        io.mockk.verify(exactly = 1) {
            mockOutgoingMessageHandler.sendMessageByTypeAndBundle(
                eq(com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes.REPORT_QOE_METRICS),
                any()
            )
        }
    }

    // TS 26.512 V19.3.0 clause 4.9.2: the report of the virtual reality metrics is made by the Media Player like that of QM10 (TS 26.118 clause 9.4.2)
    @Test
    fun theReportOfTheVrSchemeIsMadeAndSent() {
        val qoeMetricsRequest = mockk<com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest>(relaxed = true)
        io.mockk.every { qoeMetricsRequest.scheme } returns com.fivegmag.a5gmscommonlibrary.helpers.MetricReportingSchemes.THREE_GPP_VR_METRIC_REPORTING
        io.mockk.every { qoeMetricsRequest.metricsReportingConfigurationId } returns "vr-config"
        io.mockk.every { qoeMetricsRequest.metrics } returns ArrayList()
        val playbackRequest = mockk<com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest>(relaxed = true)
        io.mockk.every { playbackRequest.mediaStreamingSessionIdentifier } returns "session-1"
        io.mockk.every { playbackRequest.qoeMetricsRequests } returns arrayListOf()
        controller.initialize()
        controller.handleTriggerPlayback(playbackRequest)

        val message = android.os.Message.obtain()
        message.data = android.os.Bundle().apply { putParcelable("qoeMetricsRequest", qoeMetricsRequest) }
        controller.handleGetQoeMetricsReport(message)

        io.mockk.verify(exactly = 1) {
            mockOutgoingMessageHandler.sendMessageByTypeAndBundle(
                eq(com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes.REPORT_QOE_METRICS),
                any()
            )
        }
    }

    @Test
    fun recordingSessionId_isTheMediaDeliverySessionIdentifier() {
        val playbackRequest = mockk<com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest>(relaxed = true)
        io.mockk.every { playbackRequest.mediaDeliverySessionIdentifier } returns "delivery-1"
        io.mockk.every { playbackRequest.mediaStreamingSessionIdentifier } returns "streaming-1"

        assertEquals("delivery-1", QoEMetricsReportingController.getRecordingSessionId(playbackRequest))
    }

    @Test
    fun recordingSessionId_fallsBackToTheStreamingSessionIdentifier() {
        val playbackRequest = mockk<com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest>(relaxed = true)
        io.mockk.every { playbackRequest.mediaDeliverySessionIdentifier } returns null
        io.mockk.every { playbackRequest.mediaStreamingSessionIdentifier } returns "streaming-1"

        assertEquals("streaming-1", QoEMetricsReportingController.getRecordingSessionId(playbackRequest))
    }

    @Test
    fun handleGetQoeMetricsReport_createsTheReporterOfAConfigurationThatCameAfterThePlaybackRequest() {
        val qoeMetricsRequest = mockk<com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest>(relaxed = true)
        io.mockk.every { qoeMetricsRequest.scheme } returns "urn:3GPP:ns:PSS:DASH:QM10"
        io.mockk.every { qoeMetricsRequest.metricsReportingConfigurationId } returns "late-config"
        io.mockk.every { qoeMetricsRequest.metrics } returns ArrayList()
        val playbackRequest = mockk<com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest>(relaxed = true)
        io.mockk.every { playbackRequest.mediaStreamingSessionIdentifier } returns "session-1"
        io.mockk.every { playbackRequest.qoeMetricsRequests } returns arrayListOf()
        controller.initialize()
        controller.handleTriggerPlayback(playbackRequest)

        val message = android.os.Message.obtain()
        message.data = android.os.Bundle().apply { putParcelable("qoeMetricsRequest", qoeMetricsRequest) }
        controller.handleGetQoeMetricsReport(message)

        io.mockk.verify(exactly = 1) {
            mockOutgoingMessageHandler.sendMessageByTypeAndBundle(
                eq(com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes.REPORT_QOE_METRICS),
                any()
            )
        }
    }

    // CMCD is reported in-band at M4d: the Media Stream Handler has no QoE reporter for it and posts nothing to the Media Session Handler
    @Test
    fun aCmcdConfigurationPostsNoQoeReport() {
        val request = com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest(
            scheme = com.fivegmag.a5gmscommonlibrary.helpers.CmcdSchemes.REQUEST, samplingPeriod = 0, reportingInterval = 1, metricsReportingConfigurationId = "cmcd-1"
        )
        val playbackRequest = mockk<com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest>(relaxed = true)
        io.mockk.every { playbackRequest.mediaStreamingSessionIdentifier } returns "session-1"
        io.mockk.every { playbackRequest.qoeMetricsRequests } returns arrayListOf(request)
        controller.initialize()
        controller.handleTriggerPlayback(playbackRequest)

        // the end of the session, and a request of the Media Session Handler
        controller.triggerQoeMetricsReports()
        val message = android.os.Message.obtain()
        message.data = android.os.Bundle().apply { putParcelable("qoeMetricsRequest", request) }
        controller.handleGetQoeMetricsReport(message)

        io.mockk.verify(exactly = 0) { mockOutgoingMessageHandler.sendMessageByTypeAndBundle(any(), any()) }
    }

    // TS 26.510 V19.2.0 clause 5.6.3: the Media Session Handler configures the job with the set of metrics, in the format of clause L.2 of which only the
    // attribute metrics is used: the reporter of the job works with the metrics of the attribute
    @Test
    fun case_ddd125c4ae38_theReporterOfAJobWorksWithTheMetricsOfTheJobConfiguration() {
        val qm10 = "urn:3GPP:ns:PSS:DASH:QM10"
        val request = com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest(
            scheme = qm10, samplingPeriod = 1, reportingInterval = 30, metrics = arrayListOf("$qm10#HttpList"), metricsReportingConfigurationId = "ran-nr-1",
            jobConfiguration = """<QmcConfiguration xmlns="urn:3GPP:ns:PSS:DASH:QMC14" metrics="BufferLevel(1000)"/>"""
        )
        val playbackRequest = mockk<com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest>(relaxed = true)
        io.mockk.every { playbackRequest.mediaStreamingSessionIdentifier } returns "session-1"
        io.mockk.every { playbackRequest.qoeMetricsRequests } returns arrayListOf(request)
        controller.initialize()
        controller.handleTriggerPlayback(playbackRequest)

        val reporters = controller.javaClass.getDeclaredField("activeQoeMetricsReporterById").also { it.isAccessible = true }.get(controller) as Map<*, *>
        val reporter = reporters["ran-nr-1"]!!
        val last = reporter.javaClass.getDeclaredField("lastQoeMetricsRequest").also { it.isAccessible = true }.get(reporter) as com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
        assertEquals(listOf("$qm10#BufferLevel"), last.metrics)
    }
}
