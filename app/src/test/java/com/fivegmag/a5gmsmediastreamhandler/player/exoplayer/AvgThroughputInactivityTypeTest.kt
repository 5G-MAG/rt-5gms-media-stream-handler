package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.C
import com.fivegmag.a5gmscommonlibrary.helpers.Metrics
import com.fivegmag.a5gmscommonlibrary.helpers.PlayerStates
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The inactivityType of an AvgThroughput entry in a QM10 report, as the player events of a media delivery session produce it.
 *
 * TS 26.247 clause 10.2.4: "Type of the inactivity, if known and consistent throughout the reporting period: User request (e.g. pause) Client measure to control the buffer Error case"
 * The reception report schema of the same specification (clause 10.6.2, simple type InactivityType) names the three reasons Pause, BufferControl and
 * Error, and TS 26.510 clause 9.5.3.1 asks for the reports to be submitted "in a format specified by the metrics scheme in question", so a report that
 * carries another spelling is not a report of the scheme.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AvgThroughputInactivityTypeTest {

    private lateinit var reporter: QoeMetricsReporterExoplayer
    private val adapter = mockk<IExoPlayerAdapter>(relaxed = true)

    @Before
    fun setUp() {
        every { adapter.eventBus } returns org.greenrobot.eventbus.EventBus.getDefault()
        every { adapter.getCurrentPeriodId() } returns "Period1"
        reporter = QoeMetricsReporterExoplayer(adapter)
    }

    @After
    fun tearDown() {
        reporter.reset()
    }

    private fun request(): QoeMetricsRequest {
        val request = mockk<QoeMetricsRequest>(relaxed = true)
        every { request.metrics } returns arrayListOf(Metrics.AVG_THROUGHPUT)
        every { request.reportingInterval } returns 5000L
        return request
    }

    /** One media request that finishes while the player is in the given state, so that the idle time after it has that reason */
    private fun reportWhenTheLastRequestEndsIn(state: String): String {
        val request = request()
        reporter.initialize(request)
        PlaybackSessionSimulator.simulatePlaybackStateChanged(state)
        PlaybackSessionSimulator.simulateLoadStarted("http://example.com/seg-1.m4s", 1000L, C.DATA_TYPE_MEDIA, 7L)
        PlaybackSessionSimulator.simulateBytesTransferred(250000)
        PlaybackSessionSimulator.simulateLoadCompleted("http://example.com/seg-1.m4s", 1200L, 200L, 250000L, C.DATA_TYPE_MEDIA, 7L)
        return reporter.getQoeMetricsReport(request, "client-1", "00ab12")
    }

    private fun inactivityTypeOf(xml: String): String? =
        Regex("<AvgThroughput[^>]*\\sinactivityType=\"([^\"]*)\"").find(xml)?.groupValues?.get(1)

    @Test
    fun case_49a6d841761b_641dba06b978_aPauseIsReportedAsPause() {
        val xml = reportWhenTheLastRequestEndsIn(PlayerStates.PAUSED)

        assertEquals("Pause", inactivityTypeOf(xml))
        QoeSchemaValidator.validate(xml)
    }

    @Test
    fun case_49a6d841761b_641dba06b978_aBufferThatIsFullEnoughIsReportedAsBufferControl() {
        val xml = reportWhenTheLastRequestEndsIn(PlayerStates.READY)

        assertEquals("BufferControl", inactivityTypeOf(xml))
        QoeSchemaValidator.validate(xml)
    }

    @Test
    fun case_49a6d841761b_641dba06b978_noRequestWhileTheBufferEmptiesIsReportedAsError() {
        val xml = reportWhenTheLastRequestEndsIn(PlayerStates.BUFFERING)

        assertEquals("Error", inactivityTypeOf(xml))
        QoeSchemaValidator.validate(xml)
    }

    @Test
    fun case_49a6d841761b_641dba06b978_theAttributeIsLeftOutWhenTheReasonIsNotKnown() {
        // the reason is only reported when it is known (clause 10.2.4 of TS 26.247, see above): a player that plays gives no reason
        val xml = reportWhenTheLastRequestEndsIn(PlayerStates.PLAYING)

        assertFalse(xml.contains("inactivityType"))
        QoeSchemaValidator.validate(xml)
    }
}
