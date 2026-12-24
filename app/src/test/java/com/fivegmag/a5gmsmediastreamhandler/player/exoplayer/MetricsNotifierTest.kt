package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents as Events
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmsmediastreamhandler.service.MediaPlayerNotificationPayloads
import com.fivegmag.a5gmsmediastreamhandler.service.toBundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The notifications of the Media Player about its metrics (TS 26.512 V19.3.0 table 13.2.5-1: METRIC_ADDED, METRIC_CHANGED, METRIC_UPDATED,
 * METRICS_CHANGED), and the metric identifier that two of them carry
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MetricsNotifierTest {
    private val events = ArrayList<Pair<String, String?>>()
    private val notifier = MetricsNotifier { event, metric -> events.add(event to metric) }

    // "Triggered every time a new metric is added.", "Triggered every time a metric value changes." (with the metric identifier) and "Triggered whenever
    // there is a change to the overall metrics."
    @Test
    fun case_fbf33b7a4eb4_aMetricThatIsRecordedForTheFirstTimeIsAddedAndChanged() {
        notifier.recorded("BufferLevel")
        assertEquals(
            listOf(Events.METRIC_ADDED to null, Events.METRIC_CHANGED to "BufferLevel", Events.METRICS_CHANGED to null),
            events
        )
    }

    @Test
    fun case_fbf33b7a4eb4_aMetricThatIsRecordedAgainIsChangedButNotAddedAgain() {
        notifier.recorded("BufferLevel")
        events.clear()
        notifier.recorded("BufferLevel")
        assertEquals(listOf(Events.METRIC_CHANGED to "BufferLevel", Events.METRICS_CHANGED to null), events)
        events.clear()
        notifier.recorded("InitialPlayoutDelay")
        assertEquals(
            listOf(Events.METRIC_ADDED to null, Events.METRIC_CHANGED to "InitialPlayoutDelay", Events.METRICS_CHANGED to null),
            events
        )
    }

    // "Triggered when the configuration of a metric is updated." (with the metric identifier): one for each metric, one change of the overall metrics
    @Test
    fun case_fbf33b7a4eb4_anUpdateOfTheConfigurationOfSeveralMetricsIsOneChangeOfTheOverallMetrics() {
        notifier.configurationUpdated(listOf("BufferLevel", "AvgThroughput"))
        assertEquals(
            listOf(Events.METRIC_UPDATED to "BufferLevel", Events.METRIC_UPDATED to "AvgThroughput", Events.METRICS_CHANGED to null),
            events
        )
        events.clear()
        notifier.configurationUpdated(emptyList())
        assertTrue(events.isEmpty())
    }

    // the metrics of the next collection are new again
    @Test
    fun case_fbf33b7a4eb4_afterAResetTheMetricsAreAddedAgain() {
        notifier.recorded("BufferLevel")
        notifier.reset()
        events.clear()
        notifier.recorded("BufferLevel")
        assertEquals(Events.METRIC_ADDED, events.first().first)
    }

    // the payload: the media delivery session identifier of every notification, and the metric identifier of METRIC_CHANGED and METRIC_UPDATED
    @Test
    fun case_fbf33b7a4eb4_theMetricIdentifierIsInThePayloadForTheMediaSessionHandler() {
        val payload = MediaPlayerNotificationPayloads.of(
            MediaPlayerNotification(Events.METRIC_CHANGED, "sid-1", metricIdentifier = "BufferLevel")
        )
        assertEquals("METRIC_CHANGED", payload[SessionHandlerBundleKeys.EVENT])
        assertEquals("sid-1", payload[SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER])
        assertEquals("BufferLevel", payload[SessionHandlerBundleKeys.METRIC_IDENTIFIER])
        assertEquals("BufferLevel", payload.toBundle().getString(SessionHandlerBundleKeys.METRIC_IDENTIFIER))
        val added = MediaPlayerNotificationPayloads.of(MediaPlayerNotification(Events.METRIC_ADDED, "sid-1"))
        assertEquals(false, added.toBundle().containsKey(SessionHandlerBundleKeys.METRIC_IDENTIFIER))
    }
}
