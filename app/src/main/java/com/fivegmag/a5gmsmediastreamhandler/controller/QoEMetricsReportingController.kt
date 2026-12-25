package com.fivegmag.a5gmsmediastreamhandler.controller

import android.os.Bundle
import android.os.Message
import android.util.Log
import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.eventbus.PlaybackStateChangedEvent
import com.fivegmag.a5gmscommonlibrary.helpers.PlayerStates
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsResponse
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
import com.fivegmag.a5gmsmediastreamhandler.MediaSessionHandlerAdapter
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.IExoPlayerAdapter
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.QmcJobConfiguration
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.QoeMetricsReporterExoplayer
import com.fivegmag.a5gmsmediastreamhandler.service.OutgoingMessageHandler
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import kotlin.reflect.KClass
import kotlin.reflect.full.primaryConstructor

@UnstableApi
class QoEMetricsReportingController(
    private val exoPlayerAdapter: IExoPlayerAdapter,
    private val outgoingMessageHandler: OutgoingMessageHandler
) : IQoEMetricsReportingController {

    companion object {
        const val TAG = "5GMS-QoEMetricsReportingController"

        // QoEReport@recordingSessionId is the media delivery session identifier (TS 26.512 clause 11.4.3.2)
        fun getRecordingSessionId(playbackRequest: PlaybackRequest): String {
            return playbackRequest.mediaDeliverySessionIdentifier
                ?: playbackRequest.mediaStreamingSessionIdentifier
        }
    }

    lateinit var reportingClientId: String
    private lateinit var recordingSessionId: String
    private val availableQoeMetricsReporterExoplayerByScheme =
        mutableMapOf<String, KClass<QoeMetricsReporterExoplayer>>()
    private val activeQoeMetricsReporterById = mutableMapOf<String, QoeMetricsReporterExoplayer>()
    private var lastQoeMetricsRequestsById = mutableMapOf<String, QoeMetricsRequest>()

    // the configurations whose locationFilter the UE is outside of now
    private val outsideLocationFilter = mutableSetOf<String>()

    override fun initialize() {
        exoPlayerAdapter.eventBus.register(this)
        exoPlayerAdapter.setPathMetricsProvider { pathMetrics() }
        registerExoplayerQoeMetricsReporter()
    }

    /**
     * The status information pathmetrics of the Media Player (table 13.2.6-1 of TS 26.512 V19.3.0): "A data blob of metrics for each configured metrics
     * collecting scheme." Implementation choice (the specification is silent): one member of the outer array for each scheme that a metrics reporting
     * configuration of the media delivery session configures, in the order of the configurations; its members are the reports (the XML of the scheme)
     * that the metrics collection of each configuration of that scheme gives now. A configuration whose metrics cannot be read now is left out and
     * nothing is reset by reading.
     */
    private fun pathMetrics(): List<List<String>> =
        lastQoeMetricsRequestsById.values.groupBy { it.scheme }.values.map { requests ->
            requests.mapNotNull { request ->
                val reporter = activeQoeMetricsReporterById[request.metricsReportingConfigurationId] ?: return@mapNotNull null
                try {
                    reporter.getQoeMetricsReport(request, reportingClientId, recordingSessionId)
                } catch (e: Exception) {
                    null
                }
            }
        }

    private fun registerExoplayerQoeMetricsReporter() {
        availableQoeMetricsReporterExoplayerByScheme[QoeMetricsReporterExoplayer.SCHEME] = QoeMetricsReporterExoplayer::class
        // the report of the virtual reality metrics is the QoE report extended (TS 26.118 V19.0.0 clause 9.4.2): the same reporter makes it
        availableQoeMetricsReporterExoplayerByScheme[QoeMetricsReporterExoplayer.VR_SCHEME] = QoeMetricsReporterExoplayer::class
    }

    override fun handleTriggerPlayback(playbackRequest: PlaybackRequest) {
        resetState()
        recordingSessionId = getRecordingSessionId(playbackRequest)
        val requests = ArrayList(playbackRequest.qoeMetricsRequests.map { QmcJobConfiguration.effective(it) })
        setLastQoeMetricsRequests(requests)
        initializeQoeMetricsReporter(requests)
    }

    private fun initializeQoeMetricsReporter(qoeMetricsRequests: ArrayList<QoeMetricsRequest>) {
        for (qoeMetricsRequest in qoeMetricsRequests) {
            initializeQoeMetricsReporterForConfigurationId(qoeMetricsRequest)
        }
    }

    private fun initializeQoeMetricsReporterForConfigurationId(qoeMetricsRequest: QoeMetricsRequest) {
        val qoeMetricsReporterForConfigurationId =
            activeQoeMetricsReporterById[qoeMetricsRequest.metricsReportingConfigurationId]

        if (qoeMetricsReporterForConfigurationId != null) {
            return
        }

        val qoeMetricsReporterExoplayerForScheme =
            availableQoeMetricsReporterExoplayerByScheme[qoeMetricsRequest.scheme] ?: return
        val instance =
            qoeMetricsReporterExoplayerForScheme.primaryConstructor?.call(exoPlayerAdapter)
        instance?.initialize(qoeMetricsRequest)
        if (qoeMetricsRequest.metricsReportingConfigurationId in outsideLocationFilter) instance?.setLocated(false)

        if (instance != null) {
            activeQoeMetricsReporterById[qoeMetricsRequest.metricsReportingConfigurationId] =
                instance
        }
    }

    override fun triggerQoeMetricsReports() {
        try {
            if (lastQoeMetricsRequestsById.isEmpty()) {
                return
            }
            for (qoeMetricsRequest in lastQoeMetricsRequestsById.values) {
                triggerSingleQoeMetricsReport(qoeMetricsRequest)
            }
        } catch (e: Exception) {
            Log.d(TAG, e.message.toString())
        }
    }

    private fun triggerSingleQoeMetricsReport(qoeMetricsRequest: QoeMetricsRequest) {
        try {
            val qoeMetricsReport = getQoeMetricsReport(qoeMetricsRequest)
            // no report when there is nothing to report (CR-050, open item O-3)
            if (qoeMetricsReport.isEmpty()) return
            sendQoeMetricsReport(
                qoeMetricsReport,
                qoeMetricsRequest.metricsReportingConfigurationId
            )
        } catch (e: Exception) {
            Log.d(TAG, e.message.toString())
        }
    }

    private fun setLastQoeMetricsRequests(qoeMetricsRequests: ArrayList<QoeMetricsRequest>) {
        for (qoeMetricsRequest in qoeMetricsRequests) {
            lastQoeMetricsRequestsById[qoeMetricsRequest.metricsReportingConfigurationId] =
                qoeMetricsRequest
        }
    }

    private fun setLastQoeMetricsRequestForConfigurationId(qoeMetricsRequest: QoeMetricsRequest) {
        lastQoeMetricsRequestsById[qoeMetricsRequest.metricsReportingConfigurationId] =
            qoeMetricsRequest
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    @UnstableApi
    override fun onPlaybackStateChangedEvent(event: PlaybackStateChangedEvent) {
        when (event.playbackState) {
            PlayerStates.READY, PlayerStates.PLAYING, PlayerStates.BUFFERING -> played = true
            // the media delivery session ends when the media ends and when the player is stopped: the final report is sent then
            PlayerStates.ENDED, PlayerStates.IDLE -> if (played || event.playbackState == PlayerStates.ENDED) {
                played = false
                triggerQoeMetricsReports()
            }
        }
    }

    // A metric crossed a threshold: tell the Media Session Handler, which asks for the report (TS 26.510 V19.2.0 clause 5.2.11.1)
    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onMetricThresholdCrossedEvent(event: MetricThresholdCrossedEvent) {
        val bundle = Bundle()
        bundle.putString(SessionHandlerBundleKeys.METRICS_REPORTING_CONFIGURATION_ID, event.metricsReportingConfigurationId)
        bundle.putString(SessionHandlerBundleKeys.THRESHOLD_METRIC, event.crossing.metric)
        bundle.putDouble(SessionHandlerBundleKeys.THRESHOLD_VALUE, event.crossing.value)
        bundle.putBoolean(SessionHandlerBundleKeys.THRESHOLD_POSITIVE, event.crossing.positive)
        outgoingMessageHandler.sendMessageByTypeAndBundle(SessionHandlerMessageTypes.METRIC_THRESHOLD_CROSSED, bundle)
    }

    // whether media has been played since the last final report
    private var played = false

    private fun getQoeMetricsReport(qoeMetricsRequest: QoeMetricsRequest?): String {
        if (qoeMetricsRequest == null) {
            throw Exception("qoeMetricsRequest can not be null")
        }

        val qoeMetricsReporterForConfigurationId =
            activeQoeMetricsReporterById[qoeMetricsRequest.metricsReportingConfigurationId]
                ?: throw Exception("No valid QoE Metrics Reporter for configuration ID ${qoeMetricsRequest.metricsReportingConfigurationId}")

        qoeMetricsReporterForConfigurationId.setLastQoeMetricsRequest(qoeMetricsRequest)
        val qoeMetricsReport =
            qoeMetricsReporterForConfigurationId.getQoeMetricsReport(
                qoeMetricsRequest,
                reportingClientId,
                recordingSessionId
            )
        qoeMetricsReporterForConfigurationId.resetState()

        return qoeMetricsReport
    }

    private fun sendQoeMetricsReport(
        qoeMetricsReport: String,
        metricsReportingConfigurationId: String
    ) {
        val bundle = Bundle()
        val playbackMetricsResponse = QoeMetricsResponse(
            qoeMetricsReport,
            metricsReportingConfigurationId
        )
        bundle.putParcelable("qoeMetricsResponse", playbackMetricsResponse)

        outgoingMessageHandler.sendMessageByTypeAndBundle(
            SessionHandlerMessageTypes.REPORT_QOE_METRICS,
            bundle
        )
    }

    override fun handleGetQoeMetricsReport(msg: Message) {
        val bundle: Bundle = msg.data
        bundle.classLoader = QoeMetricsRequest::class.java.classLoader
        // the configuration of the job in the format of clause L.2 decides the metrics (TS 26.510 V19.2.0 clause 5.6.3)
        val qoeMetricsRequest: QoeMetricsRequest? = bundle.getParcelable<QoeMetricsRequest>("qoeMetricsRequest")?.let { QmcJobConfiguration.effective(it) }
        val scheme = qoeMetricsRequest?.scheme

        Log.d(
            MediaSessionHandlerAdapter.TAG,
            "Media Session Handler requested QoE metrics for scheme $scheme"
        )

        if (qoeMetricsRequest != null) {
            // a configuration that the Media Session Handler activated after the playback request has no reporter yet
            initializeQoeMetricsReporterForConfigurationId(qoeMetricsRequest)
            triggerSingleQoeMetricsReport(qoeMetricsRequest)
            setLastQoeMetricsRequestForConfigurationId(qoeMetricsRequest)
        }
    }

    // The metrics of a configuration are collected only while the UE is inside its locationFilter (TS 26.510 V19.2.0 clause 8.11.3.1). The answer of
    // the Media Session Handler is kept, because a reporter may be made after it (handleGetQoeMetricsReport).
    override fun handleLocationUpdate(configurationId: String, located: Boolean) {
        if (located) outsideLocationFilter.remove(configurationId) else outsideLocationFilter.add(configurationId)
        activeQoeMetricsReporterById[configurationId]?.setLocated(located)
    }

    // The Media Session Handler deletes the metrics collection job of a metrics reporting configuration when the media delivery session is finished
    // (TS 26.510 V19.2.0 clause 5.6.3): the job is the reporter of the configuration, named by the configuration identifier
    override fun handleDestroyMetricsCollectionJob(msg: Message) {
        val metricsReportingConfigurationId = msg.data.getString(SessionHandlerBundleKeys.METRICS_REPORTING_CONFIGURATION_ID) ?: return
        activeQoeMetricsReporterById.remove(metricsReportingConfigurationId)?.reset()
        lastQoeMetricsRequestsById.remove(metricsReportingConfigurationId)
        outsideLocationFilter.remove(metricsReportingConfigurationId)
    }

    override fun reset() {
        resetState()
    }

    override fun resetState() {
        for (reporter in activeQoeMetricsReporterById.values) {
            reporter.reset()
        }
        activeQoeMetricsReporterById.clear()
        lastQoeMetricsRequestsById.clear()
        outsideLocationFilter.clear()
    }

}