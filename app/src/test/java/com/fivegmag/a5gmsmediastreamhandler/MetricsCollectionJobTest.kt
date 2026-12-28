package com.fivegmag.a5gmsmediastreamhandler

import android.os.Bundle
import android.os.Looper
import android.os.Message
import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.MetricReportingSchemes
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsResponse
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
import com.fivegmag.a5gmsmediastreamhandler.controller.IConsumptionReportingController
import com.fivegmag.a5gmsmediastreamhandler.controller.IQoEMetricsReportingController
import com.fivegmag.a5gmsmediastreamhandler.controller.ISessionController
import com.fivegmag.a5gmsmediastreamhandler.controller.QoEMetricsReportingController
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.IExoPlayerAdapter
import com.fivegmag.a5gmsmediastreamhandler.service.IncomingMessageHandler
import com.fivegmag.a5gmsmediastreamhandler.service.OutgoingMessageHandler
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.greenrobot.eventbus.EventBus
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The Media Session Handler deletes the metrics collection job when the media delivery session is finished (TS 26.510 V19.2.0 clause 5.6.3: "When
 * the media delivery session is finished the Media Session Handler shall destroy the metrics collection job." and TS 26.512 V19.3.0 clause 4.9.2:
 * "When the session is finished the Media Session Handler shall delete the metrics collection job."; cases d58859a2de07 and 707d52791c38). In the
 * Media Stream Handler the job of a metrics reporting configuration is its reporter; the job is named by the configuration identifier.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class MetricsCollectionJobTest {
    private val adapter = mockk<IExoPlayerAdapter>(relaxed = true).also { every { it.eventBus } returns EventBus.builder().build() }
    private val outgoing = mockk<OutgoingMessageHandler>(relaxed = true)
    private val controller = QoEMetricsReportingController(adapter, outgoing).also { it.reportingClientId = "client" }

    private fun requestOf(configurationId: String): QoeMetricsRequest {
        val request = mockk<QoeMetricsRequest>(relaxed = true)
        every { request.scheme } returns MetricReportingSchemes.THREE_GPP_DASH_METRIC_REPORTING
        every { request.metricsReportingConfigurationId } returns configurationId
        every { request.metrics } returns ArrayList()
        return request
    }

    private fun startPlayback(vararg requests: QoeMetricsRequest) {
        val playbackRequest = mockk<PlaybackRequest>(relaxed = true)
        every { playbackRequest.mediaStreamingSessionIdentifier } returns "session-1"
        every { playbackRequest.qoeMetricsRequests } returns arrayListOf(*requests)
        controller.initialize()
        controller.handleTriggerPlayback(playbackRequest)
    }

    private fun destroyMessage(configurationId: String): Message {
        val message = Message.obtain(null, SessionHandlerMessageTypes.DESTROY_METRICS_COLLECTION_JOB)
        message.data = Bundle().also { it.putString(SessionHandlerBundleKeys.METRICS_REPORTING_CONFIGURATION_ID, configurationId) }
        return message
    }

    private fun reportsSent(count: Int) = verify(exactly = count) {
        outgoing.sendMessageByTypeAndBundle(SessionHandlerMessageTypes.REPORT_QOE_METRICS, any())
    }

    @Test
    fun case_d58859a2de07_707d52791c38_aDestroyedJobMakesNoReportAtTheEndOfThePlayback() {
        startPlayback(requestOf("c1"))
        controller.handleDestroyMetricsCollectionJob(destroyMessage("c1"))
        controller.triggerQoeMetricsReports()
        reportsSent(0)
    }

    @Test
    fun case_d58859a2de07_707d52791c38_theJobsOfTheOtherConfigurationsStay() {
        startPlayback(requestOf("c1"), requestOf("c2"))
        controller.handleDestroyMetricsCollectionJob(destroyMessage("c1"))
        controller.triggerQoeMetricsReports()
        reportsSent(1)
    }

    @Test
    fun case_d58859a2de07_707d52791c38_theDestroyOfAJobThatDoesNotExistChangesNothing() {
        startPlayback(requestOf("c1"))
        controller.handleDestroyMetricsCollectionJob(destroyMessage("unknown"))
        controller.triggerQoeMetricsReports()
        reportsSent(1)
    }

    @Test
    fun case_d58859a2de07_707d52791c38_theMessageOfTheMediaSessionHandlerReachesTheController() {
        val qoe = mockk<IQoEMetricsReportingController>(relaxed = true)
        val handler = IncomingMessageHandler()
        handler.initialize(mockk<IConsumptionReportingController>(relaxed = true), qoe, mockk<ISessionController>(relaxed = true))
        handler.getIncomingMessenger().send(destroyMessage("c1"))
        shadowOf(Looper.getMainLooper()).idle()
        verify(exactly = 1) { qoe.handleDestroyMetricsCollectionJob(any()) }
    }

    private fun reportMessage(request: QoeMetricsRequest): Message {
        val message = Message.obtain(null, SessionHandlerMessageTypes.GET_QOE_METRICS_REPORT)
        message.data = Bundle().also { it.putParcelable("qoeMetricsRequest", request) }
        return message
    }

    // TS 26.510 clause 5.6.3 (the job of the Media Access Function) and TS 26.512 clause 4.9.2 (the job of the Media Player): "shall return a reference to the created job, which
    // the Media Session Handler shall use in all subsequent actions related to this job". In the Media Stream Handler the reference of a job is the identifier of its
    // metrics reporting configuration (implementation choice, the specification is silent on the form of the reference): the Media Session Handler cites it when it asks for
    // the report of one job, which reaches that job only, and every report that a job makes returns the reference, so that the Media Session Handler relates it to the job
    @Test
    fun case_40b6674beeb3_a263446dba35_eachJobIsAddressedByItsReferenceAndTheReportsOfAJobReturnIt() {
        val reports = ArrayList<Bundle>()
        every { outgoing.sendMessageByTypeAndBundle(SessionHandlerMessageTypes.REPORT_QOE_METRICS, any()) } answers { reports.add(secondArg()); Unit }
        fun referenceOf(bundle: Bundle): String = bundle.getParcelable<QoeMetricsResponse>("qoeMetricsResponse")!!.metricsReportingConfigurationId!!
        startPlayback(requestOf("c1"), requestOf("c2"))
        controller.handleGetQoeMetricsReport(reportMessage(requestOf("c2")))
        assertEquals(listOf("c2"), reports.map { referenceOf(it) })
        reports.clear()
        controller.triggerQoeMetricsReports()
        assertEquals(listOf("c1", "c2"), reports.map { referenceOf(it) }.sorted())
    }
}
