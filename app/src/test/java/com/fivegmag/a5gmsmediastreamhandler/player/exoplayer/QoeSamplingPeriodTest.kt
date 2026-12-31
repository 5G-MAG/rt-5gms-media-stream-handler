package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.MetricReportingSchemes
import com.fivegmag.a5gmscommonlibrary.helpers.Metrics
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import com.fivegmag.a5gmsmediastreamhandler.controller.MetricThresholdCrossedEvent
import io.mockk.every
import io.mockk.mockk
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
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

    // the moments (ms after the start of the collection) at which the Media Player asked the player for the buffer length, with no report asked for. More
    // than 200 asks in the time of the test is a sampling that does not wait for a period: the answer fails the test instead of looping at one moment
    private fun bufferAskedAt(request: QoeMetricsRequest, passedMs: Long): List<Long> {
        val asked = ArrayList<Long>()
        val reporter = QoeMetricsReporterExoplayer(adapter)
        try {
            val start = SystemClock.uptimeMillis()
            every { adapter.getBufferLength() } answers {
                check(asked.size < 200) { "the buffer was asked for more than 200 times in $passedMs ms: the sampling does not wait" }
                asked.add(SystemClock.uptimeMillis() - start)
                1500L
            }
            reporter.initialize(request)
            ShadowLooper.idleMainLooper(passedMs, TimeUnit.MILLISECONDS)
            return asked
        } finally {
            reporter.reset()
        }
    }

    class Collector {
        var start = 0L
        val crossedAt = ArrayList<Long>()
        @Subscribe fun on(event: MetricThresholdCrossedEvent) { crossedAt.add(SystemClock.uptimeMillis() - start) }
    }

    // the moments (ms after the start of the collection) at which a positive crossing threshold of the buffer level (1000 ms) was reported. A sample sees
    // the buffer at 500 ms when it is taken an even number of whole periods after the start (0, 2, 4 periods) and at 2000 ms at any other moment, so
    // samples that are one period apart report a crossing at each odd period (1, 3, 5) and a sample taken at any other moment reports one more
    private fun crossingsAt(samplingPeriodSeconds: Long, passedMs: Long): List<Long> {
        val collector = Collector()
        bus.register(collector)
        val reporter = QoeMetricsReporterExoplayer(adapter)
        try {
            val start = SystemClock.uptimeMillis()
            collector.start = start
            var asks = 0
            every { adapter.getBufferLength() } answers {
                check(++asks < 400) { "the buffer was asked for more than 400 times in $passedMs ms: the sampling does not wait" }
                if (samplingPeriodSeconds <= 0 || (SystemClock.uptimeMillis() - start) % (2000 * samplingPeriodSeconds) != 0L) 2000L else 500L
            }
            val request = QoeMetricsRequest(
                MetricReportingSchemes.THREE_GPP_DASH_METRIC_REPORTING, samplingPeriodSeconds, 0, arrayListOf(Metrics.BUFFER_LEVEL), "c1",
                hashMapOf(Metrics.BUFFER_LEVEL to arrayListOf(1000f)), null
            )
            reporter.initialize(request)
            ShadowLooper.idleMainLooper(passedMs, TimeUnit.MILLISECONDS)
            return collector.crossedAt
        } finally {
            reporter.reset()
            bus.unregister(collector)
        }
    }

    private fun request(samplingPeriodSeconds: Long) =
        QoeMetricsRequest(MetricReportingSchemes.THREE_GPP_DASH_METRIC_REPORTING, samplingPeriodSeconds, 0, arrayListOf(Metrics.BUFFER_LEVEL), "c1")

    // table 9.2.3.1-1 of the Service Access Information, samplingPeriod (seconds): "The time interval the Media Client is required to wait between
    // sampling the QoE metrics specified by this metrics reporting configuration." Two samples of the buffer level are separated by exactly the sampling
    // period of the configuration, in seconds (the first is taken when the collection starts), and another period gives another spacing
    @Test
    fun case_a51e7fa3c3e4_twoSamplesOfTheBufferLevelAreSeparatedByTheSamplingPeriodOfTheConfiguration() {
        assertEquals(listOf(0L, 3000L, 6000L, 9000L), bufferAskedAt(request(3), 10_000))
        assertEquals(listOf(0L, 4000L, 8000L), bufferAskedAt(request(4), 10_000))
        assertEquals((0L..10_000L step 1000L).toList(), bufferAskedAt(request(1), 10_000))
        // just short of the period nothing more has been sampled
        assertEquals(listOf(0L), bufferAskedAt(request(3), 2_999))
    }

    // the crossing thresholds of the configuration (TS 26.510 clause 5.2.11.1) are compared with the values that are sampled, and the property that sets the
    // time between two samples is the same samplingPeriod: a sample is taken every sampling period, the first one after the first period, and a crossing is
    // reported at the sample that sees it
    @Test
    fun case_a51e7fa3c3e4_theThresholdsOfTheConfigurationAreSampledAtTheSamplingPeriod() {
        assertEquals(listOf(2000L, 6000L, 10_000L), crossingsAt(2, 10_500))
        assertEquals(listOf(3000L, 9000L), crossingsAt(3, 10_500))
        // 1999 ms after the start no sample of the thresholds has been taken yet
        assertEquals(emptyList<Long>(), crossingsAt(2, 1_999))
    }

    // Table 8.11.3-1 of the Metrics Reporting Configuration says of samplingPeriod "The value shall be greater than zero." What a Media Client does with
    // a value that is not is not specified (implementation choice, no obligation invented): the Media Stream Handler takes no sample, neither of the buffer
    // level nor of the thresholds, and does not loop on a period of no time
    @Test
    fun case_a51e7fa3c3e4_aSamplingPeriodThatIsNotPositiveGivesNoSampling() {
        for (period in listOf(0L, -5L)) {
            val withThresholds = QoeMetricsRequest(
                MetricReportingSchemes.THREE_GPP_DASH_METRIC_REPORTING, period, 0, arrayListOf(Metrics.BUFFER_LEVEL), "c1",
                hashMapOf(Metrics.BUFFER_LEVEL to arrayListOf(1000f)), null
            )
            assertEquals("period $period", emptyList<Long>(), bufferAskedAt(request(period), 10_000))
            assertEquals("period $period with thresholds", emptyList<Long>(), bufferAskedAt(withThresholds, 10_000))
            assertEquals("period $period crossings", emptyList<Long>(), crossingsAt(period, 10_000))
        }
    }
}
