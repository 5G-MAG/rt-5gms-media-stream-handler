package com.fivegmag.a5gmsmediastreamhandler

import android.os.Bundle
import android.os.Looper
import android.os.Message
import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.MetricReportingSchemes
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
import com.fivegmag.a5gmsmediastreamhandler.controller.IConsumptionReportingController
import com.fivegmag.a5gmsmediastreamhandler.controller.IQoEMetricsReportingController
import com.fivegmag.a5gmsmediastreamhandler.controller.ISessionController
import com.fivegmag.a5gmsmediastreamhandler.controller.QoEMetricsReportingController
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.IExoPlayerAdapter
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.PlaybackSessionSimulator
import com.fivegmag.a5gmsmediastreamhandler.service.IncomingMessageHandler
import com.fivegmag.a5gmsmediastreamhandler.service.OutgoingMessageHandler
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.greenrobot.eventbus.EventBus
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The Media Session Handler tells the Media Stream Handler whether the UE is inside the locationFilter of a metrics reporting configuration, and the
 * metrics of QM10 and VR are collected only then: TS 26.510 V19.2.0 clause 8.11.3.1: "When present a Media Client shall collect the metrics only
 * when it is located in these locations and shall report them according to the other properties of the enclosing resource." (cases 83eef1cc6f6a and
 * 7bad0d1abb82).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class MetricsLocationFilterTest {
    private val adapter = mockk<IExoPlayerAdapter>(relaxed = true).also { every { it.eventBus } returns EventBus.getDefault() }
    private val outgoing = mockk<OutgoingMessageHandler>(relaxed = true)
    private val controller = QoEMetricsReportingController(adapter, outgoing).also { it.reportingClientId = "client" }

    @After
    fun tearDown() = controller.reset()

    private fun requestOf(configurationId: String, scheme: String = MetricReportingSchemes.THREE_GPP_DASH_METRIC_REPORTING): QoeMetricsRequest {
        val request = mockk<QoeMetricsRequest>(relaxed = true)
        every { request.scheme } returns scheme
        every { request.metricsReportingConfigurationId } returns configurationId
        every { request.metrics } returns arrayListOf("urn:3GPP:ns:PSS:DASH:QM10#InitialPlayoutDelay")
        return request
    }

    private fun startPlayback(vararg requests: QoeMetricsRequest) {
        val playbackRequest = mockk<PlaybackRequest>(relaxed = true)
        every { playbackRequest.mediaStreamingSessionIdentifier } returns "session-1"
        every { playbackRequest.qoeMetricsRequests } returns arrayListOf(*requests)
        controller.initialize()
        controller.handleTriggerPlayback(playbackRequest)
    }

    // the playback ends, which makes the final report of every configuration (the Media Stream Handler is subscribed to the player events)
    private fun reportOfTheEndOfThePlayback() = PlaybackSessionSimulator.simulateFullPlaybackSession()

    private fun askForTheReportOf(request: QoeMetricsRequest) {
        val message = Message.obtain()
        message.data = Bundle().apply { putParcelable("qoeMetricsRequest", request) }
        controller.handleGetQoeMetricsReport(message)
    }

    private fun reportsSent(count: Int) = verify(exactly = count) {
        outgoing.sendMessageByTypeAndBundle(SessionHandlerMessageTypes.REPORT_QOE_METRICS, any())
    }

    @Test
    fun case_83eef1cc6f6a_7bad0d1abb82_dac9c49f0daf_4a5665c360e6_aConfigurationOutsideTheLocationFilterCollectsNothing() {
        startPlayback(requestOf("c1"))
        controller.handleLocationUpdate("c1", false)
        reportOfTheEndOfThePlayback()
        reportsSent(0)
    }

    @Test
    fun case_83eef1cc6f6a_7bad0d1abb82_dac9c49f0daf_4a5665c360e6_aConfigurationInsideTheLocationFilterCollectsAndReports() {
        startPlayback(requestOf("c1"))
        controller.handleLocationUpdate("c1", true)
        reportOfTheEndOfThePlayback()
        reportsSent(1)
    }

    @Test
    fun case_83eef1cc6f6a_7bad0d1abb82_theAnswerForOneConfigurationDoesNotChangeTheOthers() {
        startPlayback(requestOf("c1"), requestOf("c2"))
        controller.handleLocationUpdate("c1", false)
        reportOfTheEndOfThePlayback()
        reportsSent(1)
    }

    @Test
    fun case_83eef1cc6f6a_7bad0d1abb82_theVrSchemeIsConfinedLikeQm10() {
        startPlayback(requestOf("vr", MetricReportingSchemes.THREE_GPP_VR_METRIC_REPORTING))
        controller.handleLocationUpdate("vr", false)
        reportOfTheEndOfThePlayback()
        reportsSent(0)
    }

    // a configuration that the Media Session Handler activates after the playback request gets its reporter when the first report is asked for
    @Test
    fun case_83eef1cc6f6a_7bad0d1abb82_aReporterMadeAfterTheAnswerStartsWhereTheAnswerSays() {
        startPlayback()
        controller.handleLocationUpdate("late", false)
        val late = requestOf("late")
        askForTheReportOf(late)
        PlaybackSessionSimulator.simulateFullPlaybackSession()
        askForTheReportOf(late)
        reportsSent(0)
    }

    @Test
    fun case_83eef1cc6f6a_7bad0d1abb82_theMessageOfTheMediaSessionHandlerReachesTheControllerAndTheSessionController() {
        val qoe = mockk<IQoEMetricsReportingController>(relaxed = true)
        val session = mockk<ISessionController>(relaxed = true)
        val handler = IncomingMessageHandler()
        handler.initialize(mockk<IConsumptionReportingController>(relaxed = true), qoe, session)
        val message = Message.obtain(null, SessionHandlerMessageTypes.CMCD_LOCATION_UPDATE)
        message.data = Bundle().apply {
            putString(SessionHandlerBundleKeys.METRICS_REPORTING_CONFIGURATION_ID, "c1")
            putBoolean(SessionHandlerBundleKeys.LOCATED, false)
        }
        handler.getIncomingMessenger().send(message)
        shadowOf(Looper.getMainLooper()).idle()
        verify(exactly = 1) { qoe.handleLocationUpdate("c1", false) }
        verify(exactly = 1) { session.handleCmcdLocationUpdate("c1", false) }
    }
}
