package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import com.fivegmag.a5gmscommonlibrary.helpers.Metrics
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import io.mockk.every
import io.mockk.mockk
import org.greenrobot.eventbus.EventBus
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The reporter collects the metrics only while the UE is inside the locationFilter of its configuration. TS 26.510 V19.2.0 clause 8.11.3.1: "When
 * present a Media Client shall collect the metrics only when it is located in these locations and shall report them according to the other
 * properties of the enclosing resource." (cases 83eef1cc6f6a and 7bad0d1abb82). What was collected inside the locations stays for the report.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class QoeMetricsReporterLocationTest {
    private val adapter = mockk<IExoPlayerAdapter>(relaxed = true).also { every { it.eventBus } returns EventBus.getDefault() }
    private val reporter = QoeMetricsReporterExoplayer(adapter)
    private val request: QoeMetricsRequest = mockk<QoeMetricsRequest>(relaxed = true).also {
        every { it.metrics } returns arrayListOf(Metrics.INITIAL_PLAYOUT_DELAY)
        every { it.reportingInterval } returns 5000L
    }

    @After
    fun tearDown() = reporter.reset()

    private fun reportMentionsTheMetric() = reporter.getQoeMetricsReport(request, "client-1", "session-1").contains("InitialPlayoutDelay")

    @Test
    fun case_83eef1cc6f6a_7bad0d1abb82_nothingIsCollectedWhileTheUeIsOutsideTheLocationFilter() {
        reporter.initialize(request)
        reporter.setLocated(false)
        PlaybackSessionSimulator.simulateFullPlaybackSession()
        assertFalse(reportMentionsTheMetric())
    }

    @Test
    fun case_83eef1cc6f6a_7bad0d1abb82_theMetricsAreCollectedInsideTheLocationFilter() {
        reporter.initialize(request)
        reporter.setLocated(true)
        PlaybackSessionSimulator.simulateFullPlaybackSession()
        assertTrue(reportMentionsTheMetric())
    }

    @Test
    fun case_83eef1cc6f6a_7bad0d1abb82_collectionStartsAgainWhenTheUeEntersTheLocationFilter() {
        reporter.initialize(request)
        reporter.setLocated(false)
        reporter.setLocated(true)
        PlaybackSessionSimulator.simulateFullPlaybackSession()
        assertTrue(reportMentionsTheMetric())
    }

    @Test
    fun case_83eef1cc6f6a_7bad0d1abb82_whatWasCollectedInsideStaysWhenTheUeLeaves() {
        reporter.initialize(request)
        PlaybackSessionSimulator.simulateFullPlaybackSession()
        reporter.setLocated(false)
        assertTrue(reportMentionsTheMetric())
    }

    @Test
    fun case_83eef1cc6f6a_7bad0d1abb82_theSameAnswerTwiceChangesNothing() {
        reporter.initialize(request)
        reporter.setLocated(true)
        reporter.setLocated(true)
        reporter.setLocated(false)
        reporter.setLocated(false)
        reporter.setLocated(true)
        PlaybackSessionSimulator.simulateFullPlaybackSession()
        assertTrue(reportMentionsTheMetric())
    }
}
