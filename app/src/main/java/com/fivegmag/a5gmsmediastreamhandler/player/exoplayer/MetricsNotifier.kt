package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents

/**
 * The notifications of the Media Player about its metrics (TS 26.512 V19.3.0 table 13.2.5-1), told by the metrics collection of one metrics
 * reporting configuration. The metric identifier is the unqualified term identifier of the metric (table 13.2.4-3 names the metrics so).
 * - METRIC_ADDED: "Triggered every time a new metric is added.": the collection records a value of a metric for the first time;
 * - METRIC_CHANGED: "Triggered every time a metric value changes.": a value is recorded, with the metric identifier;
 * - METRIC_UPDATED: "Triggered when the configuration of a metric is updated.": the configuration of the metric changes, with the metric identifier;
 * - METRICS_CHANGED: "Triggered whenever there is a change to the overall metrics.": after each of the other three.
 * Implementation choice, text silent on what a metric, a value and a configuration are for the Media Player: a metric is one of the metrics of the
 * metrics scheme (TS 26.247 clause 10.2, TS 26.118 clause 9.3), a value is an entry of a list metric or the value of a single metric, the
 * configuration of a metric is what table 13.2.4-3 gives for it (whether it is selected, its sampling period and its crossing thresholds).
 */
class MetricsNotifier(private val emit: (event: String, metricIdentifier: String?) -> Unit) {
    private val known = HashSet<String>()

    /** A value of the metric was recorded */
    @Synchronized
    fun recorded(metric: String) {
        if (known.add(metric)) emit(MediaPlayerNotificationEvents.METRIC_ADDED, null)
        emit(MediaPlayerNotificationEvents.METRIC_CHANGED, metric)
        emit(MediaPlayerNotificationEvents.METRICS_CHANGED, null)
    }

    /** The configuration of these metrics was updated: one notification for each metric and one for the overall metrics */
    @Synchronized
    fun configurationUpdated(metrics: List<String>) {
        if (metrics.isEmpty()) return
        metrics.forEach { emit(MediaPlayerNotificationEvents.METRIC_UPDATED, it) }
        emit(MediaPlayerNotificationEvents.METRICS_CHANGED, null)
    }

    /** The collection is over (or starts again): the metrics are new again */
    @Synchronized
    fun reset() {
        known.clear()
    }
}
