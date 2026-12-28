package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.MetricReportingSchemes
import com.fivegmag.a5gmscommonlibrary.helpers.Metrics
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import io.mockk.every
import io.mockk.mockk
import org.greenrobot.eventbus.EventBus
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * The sampling period of a QoE metrics configuration, with the clock of the test: a metrics report of the buffer level lists the samples that the Media
 * Player took, and the report adds the level at the moment of the report.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class QoeSamplingPeriodTest {
    private val bus = EventBus.builder().build()
    private val adapter = mockk<IExoPlayerAdapter>(relaxed = true).also {
        every { it.eventBus } returns bus
        every { it.getBufferLength() } returns 1500L
        every { it.getCurrentPeriodId() } returns "p1"
    }

    // the number of buffer levels that the Media Player sampled in the time that passed, without the one that the report adds
    private fun samplesIn(samplingPeriodSeconds: Long, passedMs: Long): Int {
        val reporter = QoeMetricsReporterExoplayer(adapter)
        try {
            val request = QoeMetricsRequest(MetricReportingSchemes.THREE_GPP_DASH_METRIC_REPORTING, samplingPeriodSeconds, 0, arrayListOf(Metrics.BUFFER_LEVEL), "c1")
            reporter.initialize(request)
            ShadowLooper.idleMainLooper(passedMs, TimeUnit.MILLISECONDS)
            val xml = reporter.getQoeMetricsReport(request, "client-1", "session-1")
            return Regex("<BufferLevelEntry ").findAll(xml).count() - 1
        } finally {
            reporter.reset()
        }
    }

    // TS 26.512 clause 13.2.4: "The time interval the Media Player should wait between sampling the QoE metrics specified by this metrics
    // configuration object." The first sample is taken when the collection starts, and the next ones at the period: a period of 2 seconds gives the samples
    // at 0, 2 and 4 seconds in 4.5 seconds, a period of 5 seconds only the first one, and a shorter or a longer period gives another number
    @Test
    fun case_df5613d9f3c8_theMediaPlayerWaitsTheSamplingPeriodBetweenTwoSamples() {
        assertEquals(3, samplesIn(2, 4500))
        assertEquals(1, samplesIn(5, 4500))
        assertEquals(5, samplesIn(1, 4500))
    }
}
