package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.MediaLoadData
import com.fivegmag.a5gmscommonlibrary.eventbus.DownstreamFormatChangedEvent
import com.fivegmag.a5gmscommonlibrary.eventbus.FirstFrameRenderedEvent
import com.fivegmag.a5gmscommonlibrary.eventbus.FirstMediaSegmentRequestedEvent
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents as Events
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import io.mockk.every
import io.mockk.mockk
import org.greenrobot.eventbus.EventBus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * The QoE metrics trackers tell the notifications about the metrics of the Media Player (TS 26.512 V19.3.0 table 13.2.5-1: METRIC_ADDED,
 * METRIC_CHANGED, METRIC_UPDATED, METRICS_CHANGED). A metric that the metrics configuration does not select is not a metric of the Media Player.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MetricsNotificationsReporterTest {
    private val bus = EventBus.builder().build()
    private val adapter = mockk<IExoPlayerAdapter>(relaxed = true)
    private val events = ArrayList<Pair<String, String?>>()
    private val reporter: QoeMetricsReporterExoplayer

    init {
        every { adapter.eventBus } returns bus
        every { adapter.getBufferLength() } returns 4_000L
        every { adapter.notifyMetricEvent(any(), any()) } answers { events.add(firstArg<String>() to secondArg<String?>()) }
        reporter = QoeMetricsReporterExoplayer(adapter)
    }

    @After
    fun tearDown() = reporter.reset()

    private val bufferLevel = "urn:3GPP:ns:PSS:DASH:QM10#BufferLevel"
    private val initialPlayoutDelay = "urn:3GPP:ns:PSS:DASH:QM10#InitialPlayoutDelay"
    private val repSwitchList = "urn:3GPP:ns:PSS:DASH:QM10#RepSwitchList"

    private fun request(
        vararg metrics: String,
        samplingPeriod: Long = 1,
        positive: HashMap<String, ArrayList<Float>>? = null
    ) = QoeMetricsRequest("urn:3GPP:ns:PSS:DASH:QM10", samplingPeriod, 0, ArrayList(metrics.toList()), "c1", positive, null)

    private fun changed() = events.filter { it.first == Events.METRIC_CHANGED }.map { it.second }

    // "Triggered every time a metric value changes.": a sample of the buffer level is a new value of BufferLevel
    @Test
    fun case_fbf33b7a4eb4_aSampleOfTheBufferLevelAddsAndChangesTheMetric() {
        reporter.initialize(request(bufferLevel))
        ShadowLooper.idleMainLooper(2500, TimeUnit.MILLISECONDS)
        assertEquals(Events.METRIC_ADDED to null, events.first())
        assertEquals(1, events.count { it.first == Events.METRIC_ADDED })
        assertEquals(3, changed().size)
        assertTrue(changed().all { it == "BufferLevel" })
        assertEquals(3, events.count { it.first == Events.METRICS_CHANGED })
    }

    // the Media Player has the metrics that the configuration selects
    @Test
    fun case_fbf33b7a4eb4_aMetricThatTheConfigurationDoesNotSelectIsNotAnnounced() {
        reporter.initialize(request(initialPlayoutDelay))
        ShadowLooper.idleMainLooper(2500, TimeUnit.MILLISECONDS)
        assertTrue(events.isEmpty())
        bus.post(FirstMediaSegmentRequestedEvent(1000))
        bus.post(FirstFrameRenderedEvent(1800))
        assertEquals(listOf<String?>("InitialPlayoutDelay"), changed())
    }

    @Test
    fun case_fbf33b7a4eb4_aNewRepresentationIsARecordedValueOfTheSwitchList() {
        reporter.initialize(request(repSwitchList, samplingPeriod = 0))
        val format = Format.Builder().setId("video_720p").setContainerMimeType("video/mp4").setPeakBitrate(2_500_000).build()
        val loadData = MediaLoadData(C.DATA_TYPE_MEDIA, C.TRACK_TYPE_VIDEO, format, C.SELECTION_REASON_ADAPTIVE, null, 0L, 5000L)
        bus.post(DownstreamFormatChangedEvent(mockk<AnalyticsListener.EventTime>(relaxed = true), loadData))
        assertEquals(listOf<String?>("RepSwitchList"), changed())
    }

    // "Triggered when the configuration of a metric is updated.": an update of the configuration of a metrics reporting configuration changes
    // what the metric is collected with. The same configuration again changes nothing.
    @Test
    fun case_fbf33b7a4eb4_aChangeOfTheSelectedMetricsIsAnUpdateOfTheConfigurationOfThoseMetrics() {
        reporter.initialize(request(bufferLevel, initialPlayoutDelay, samplingPeriod = 0))
        reporter.setLastQoeMetricsRequest(request(bufferLevel, initialPlayoutDelay, samplingPeriod = 0))
        assertTrue(events.isEmpty())
        reporter.setLastQoeMetricsRequest(request(bufferLevel, repSwitchList, samplingPeriod = 0))
        assertEquals(
            listOf(
                Events.METRIC_UPDATED to "RepSwitchList", Events.METRIC_UPDATED to "InitialPlayoutDelay", Events.METRICS_CHANGED to null
            ),
            events
        )
    }

    @Test
    fun case_fbf33b7a4eb4_aChangeOfTheSamplingPeriodUpdatesTheMetricsThatAreSelectedAndTakesEffect() {
        reporter.initialize(request(bufferLevel, initialPlayoutDelay, samplingPeriod = 1))
        ShadowLooper.idleMainLooper(2500, TimeUnit.MILLISECONDS)
        events.clear()
        reporter.setLastQoeMetricsRequest(request(bufferLevel, initialPlayoutDelay, samplingPeriod = 10))
        assertEquals(
            listOf(Events.METRIC_UPDATED to "BufferLevel", Events.METRIC_UPDATED to "InitialPlayoutDelay", Events.METRICS_CHANGED to null),
            events.take(3)
        )
        events.clear()
        ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS)
        // one sample when the new sampling starts, the next one after the new period
        assertEquals(1, changed().size)
    }

    @Test
    fun case_fbf33b7a4eb4_aChangeOfTheThresholdsOfAMetricUpdatesThatMetric() {
        reporter.initialize(request(bufferLevel, initialPlayoutDelay, samplingPeriod = 0, positive = hashMapOf(bufferLevel to arrayListOf(10_000f))))
        reporter.setLastQoeMetricsRequest(
            request(bufferLevel, initialPlayoutDelay, samplingPeriod = 0, positive = hashMapOf(bufferLevel to arrayListOf(20_000f)))
        )
        assertEquals(listOf(Events.METRIC_UPDATED to "BufferLevel", Events.METRICS_CHANGED to null), events)
    }

    // a configuration without metrics has the whole set of its scheme: a change of the sampling period updates all of them
    @Test
    fun case_fbf33b7a4eb4_aConfigurationWithoutMetricsUpdatesTheWholeSetOfItsScheme() {
        reporter.initialize(request(samplingPeriod = 0))
        events.clear()
        reporter.setLastQoeMetricsRequest(request(samplingPeriod = 7))
        val updated = events.filter { it.first == Events.METRIC_UPDATED }.map { it.second }
        assertTrue(updated.containsAll(listOf("BufferLevel", "RepSwitchList", "MPDInformation", "InitialPlayoutDelay", "AvgThroughput", "PlayList")))
        assertEquals(1, events.count { it.first == Events.METRICS_CHANGED })
    }
}
