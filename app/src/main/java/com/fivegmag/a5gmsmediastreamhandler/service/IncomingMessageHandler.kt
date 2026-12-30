package com.fivegmag.a5gmsmediastreamhandler.service

import android.os.Bundle
import android.os.Handler
import android.os.Message
import android.os.Messenger
import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.PlayerStatusRequest
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerEvents
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.models.StreamingAccess
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
import com.fivegmag.a5gmscommonlibrary.session.StreamingRequest
import com.fivegmag.a5gmsmediastreamhandler.controller.IConsumptionReportingController
import com.fivegmag.a5gmsmediastreamhandler.controller.IQoEMetricsReportingController
import com.fivegmag.a5gmsmediastreamhandler.controller.ISessionController

class IncomingMessageHandler() {

    private lateinit var consumptionReportingController: IConsumptionReportingController
    private lateinit var qoeMetricsReportingController: IQoEMetricsReportingController
    private lateinit var sessionController: ISessionController

    var generalSessionListener: GeneralSessionListener? = null
    var dynamicPolicyListener: DynamicPolicyListener? = null
    var networkAssistanceListener: NetworkAssistanceListener? = null

    /** Answers the interrogation of the Media Player capabilities of the Media Session Handler for the media delivery session (null: not known) */
    var onPlayerCapabilitiesRequest: ((String?) -> Unit)? = null

    /** Answers the query of the status of the Media Player that the Media Session Handler makes at M11d (GET_PLAYER_STATUS) */
    var onPlayerStatusRequest: ((PlayerStatusRequest) -> Unit)? = null

    /** The QoS monitoring results of the Media Session Handler (QOS_MONITORING_RESULTS): the media delivery session and the results */
    var onQosMonitoringResults: ((String?, com.fivegmag.a5gmscommonlibrary.models.QosMonitoringReport?) -> Unit)? = null

    /** The L4S_ENABLED notification of the Media Session Handler (TS 26.510 V19.2.0 clause 5.4.3): the media delivery session for which ECN marking for L4S is enabled */
    var onL4sEnabled: ((String?) -> Unit)? = null
    /** The media delivery session has started (the SESSION_HANDLING_ACTIVATED notification, TS 26.510 V19.2.0 table 11.2.3-2): its identifier */
    var onSessionHandlingActivated: ((String?) -> Unit)? = null

    /** The Media Session Handler ended the media delivery session (the SESSION_HANDLING_TERMINATED notification, table 11.2.3-2): its identifier */
    var onSessionHandlingTerminated: ((String?) -> Unit)? = null

    /** The Media Session Handler triggers uplink media streaming (TRIGGER_STREAMING, TS 26.512 V19.3.0 clause 5.1): the request for the Media Streamer */
    var onStreamingRequest: ((StreamingRequest) -> Unit)? = null

    @UnstableApi
    private val incomingMessenger = Messenger(IncomingHandler())

    @UnstableApi
    inner class IncomingHandler() : Handler() {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                SessionHandlerMessageTypes.TRIGGER_PLAYBACK -> handleTriggerPlayback(msg)

                SessionHandlerMessageTypes.TRIGGER_STREAMING -> handleTriggerStreaming(msg)

                SessionHandlerMessageTypes.UPDATE_MANIFEST_LOCATION -> handleUpdateManifestLocation(msg)

                SessionHandlerMessageTypes.CMCD_LOCATION_UPDATE -> handleLocationUpdate(msg)

                SessionHandlerMessageTypes.CMCD_CONFIGURATION_UPDATE -> handleCmcdConfigurationUpdate(msg)

                SessionHandlerMessageTypes.GET_PLAYER_CAPABILITIES -> onPlayerCapabilitiesRequest?.invoke(
                    msg.data.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER)
                )

                SessionHandlerMessageTypes.GET_PLAYER_STATUS -> onPlayerStatusRequest?.invoke(
                    PlayerStatusRequest.read({ msg.data.getString(it) }, { msg.data.getStringArrayList(it) })
                )

                SessionHandlerMessageTypes.GET_CONSUMPTION_REPORT -> handleGetConsumptionReport(msg)

                SessionHandlerMessageTypes.UPDATE_PLAYBACK_CONSUMPTION_REPORTING_CONFIGURATION -> handleUpdatePlaybackConsumptionReportingConfiguration(
                    msg
                )

                SessionHandlerMessageTypes.GET_QOE_METRICS_REPORT -> handleGetQoeMetricsReport(msg)

                SessionHandlerMessageTypes.DESTROY_METRICS_COLLECTION_JOB -> qoeMetricsReportingController.handleDestroyMetricsCollectionJob(msg)

                SessionHandlerMessageTypes.CREATE_MEDIA_DELIVERY_SESSION_REPLY -> generalSessionListener?.onMediaDeliverySessionCreated(
                    msg.data.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER),
                    msg.data.getString(SessionHandlerBundleKeys.SESSION_HANDLING_STATE)
                )

                SessionHandlerMessageTypes.GET_SESSION_STATUS_REPLY -> generalSessionListener?.onSessionStatus(
                    msg.data.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER),
                    msg.data.getString(SessionHandlerBundleKeys.CONTENT_IDENTIFIER),
                    msg.data.getString(SessionHandlerBundleKeys.SESSION_HANDLING_STATE)
                )

                SessionHandlerMessageTypes.LAUNCH_SERVICE_URL_REPLY -> generalSessionListener?.onServiceUrlLaunched(
                    msg.data.getInt(SessionHandlerBundleKeys.HTTP_RESPONSE_CODE)
                )

                SessionHandlerMessageTypes.GET_CONSUMPTION_REPORTING_STATUS_REPLY -> generalSessionListener?.onConsumptionReportingStatus(
                    msg.data.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER),
                    msg.data.getString(SessionHandlerBundleKeys.CONSUMPTION_REPORT)
                )

                SessionHandlerMessageTypes.GET_METRICS_REPORTING_STATUS_REPLY -> generalSessionListener?.onMetricsReportingStatus(
                    msg.data.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER),
                    msg.data.getString(SessionHandlerBundleKeys.PROVISIONING_SESSION_ID),
                    msg.data.getString(SessionHandlerBundleKeys.METRICS_REPORTING_CONFIGURATION_ID),
                    msg.data.getString(SessionHandlerBundleKeys.SCHEME),
                    msg.data.getString(SessionHandlerBundleKeys.METRICS_REPORT)
                )

                SessionHandlerMessageTypes.GET_SERVICE_OPERATION_POINTS_REPLY -> BundleReader(msg.data).let {
                    dynamicPolicyListener?.onServiceOperationPoints(it.string(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER), DynamicPolicyPayloads.readServiceOperationPoints(it))
                }

                SessionHandlerMessageTypes.GET_BDT_INFO_REPLY -> dynamicPolicyListener?.onBdtInfo(DynamicPolicyPayloads.readBdtInfo(BundleReader(msg.data)))

                SessionHandlerMessageTypes.ACTIVATE_POLICY_REPLY -> dynamicPolicyListener?.onPolicyActivation(DynamicPolicyPayloads.readActivation(BundleReader(msg.data)))

                SessionHandlerMessageTypes.DEACTIVATE_POLICY_REPLY -> BundleReader(msg.data).let {
                    dynamicPolicyListener?.onPolicyDeactivation(
                        it.string(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER),
                        it.bool(SessionHandlerBundleKeys.SUCCEEDED),
                        it.string(SessionHandlerBundleKeys.ERROR_REASON)
                    )
                }

                SessionHandlerMessageTypes.GET_DYNAMIC_POLICY_STATUS_REPLY -> BundleReader(msg.data).let {
                    dynamicPolicyListener?.onDynamicPolicyStatus(it.string(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER), DynamicPolicyPayloads.readStatus(it))
                }

                SessionHandlerMessageTypes.REQUEST_BIT_RATE_RECOMMENDATION_REPLY ->
                    networkAssistanceListener?.onBitRateRecommendation(NetworkAssistancePayloads.readRecommendation(BundleReader(msg.data)))

                SessionHandlerMessageTypes.REQUEST_DELIVERY_BOOST_REPLY ->
                    networkAssistanceListener?.onDeliveryBoost(NetworkAssistancePayloads.readBoost(BundleReader(msg.data)))

                SessionHandlerMessageTypes.NOTIFICATION_EVENT -> {
                    msg.data.classLoader = StreamingAccess::class.java.classLoader
                    val event = msg.data.getString(SessionHandlerBundleKeys.EVENT)
                    if (event != null) generalSessionListener?.onNotification(event, msg.data)
                    if (event == SessionHandlerEvents.DynamicPolicy.L4S_ENABLED) {
                        onL4sEnabled?.invoke(msg.data.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
                    }
                    if (event == com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerEvents.Notification.SESSION_HANDLING_ACTIVATED) {
                        onSessionHandlingActivated?.invoke(msg.data.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
                    }
                    if (event == com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerEvents.Notification.SESSION_HANDLING_TERMINATED) {
                        onSessionHandlingTerminated?.invoke(msg.data.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
                    }
                    if (event == com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerEvents.DynamicPolicy.QOS_MONITORING_RESULTS) {
                        @Suppress("DEPRECATION")
                        val results = msg.data.getParcelable<com.fivegmag.a5gmscommonlibrary.models.QosMonitoringReport>(SessionHandlerBundleKeys.QOS_MONITORING_RESULTS)
                        onQosMonitoringResults?.invoke(msg.data.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER), results)
                    }
                }

                else -> super.handleMessage(msg)
            }
        }
    }

    @UnstableApi
    private fun handleTriggerPlayback(msg: Message) {
        val bundle: Bundle = msg.data
        bundle.classLoader = PlaybackRequest::class.java.classLoader
        val playbackRequest: PlaybackRequest? = bundle.getParcelable("playbackRequest")
        if (playbackRequest != null) {
            consumptionReportingController.handleTriggerPlayback(playbackRequest)
            qoeMetricsReportingController.handleTriggerPlayback(playbackRequest)
            sessionController.handleTriggerPlayback(playbackRequest)
        }
    }

    private fun handleTriggerStreaming(msg: Message) {
        val bundle: Bundle = msg.data
        bundle.classLoader = StreamingRequest::class.java.classLoader
        @Suppress("DEPRECATION")
        val streamingRequest: StreamingRequest? = bundle.getParcelable(SessionHandlerBundleKeys.STREAMING_REQUEST)
        if (streamingRequest != null) onStreamingRequest?.invoke(streamingRequest)
    }

    /** A client metrics reporting configuration changed (TS 26.510 V19.2.0 clause 5.3.5.1): the CMCD configurations in force now */
    // The Media Session Handler tells whether the UE is inside the locationFilter of a metrics reporting configuration: the configuration is a CMCD
    // one (the player adds the keys to its requests) or one of the reporters of QM10 and VR metrics, and the identifier names which
    private fun handleLocationUpdate(msg: Message) {
        val configurationId = msg.data.getString(SessionHandlerBundleKeys.METRICS_REPORTING_CONFIGURATION_ID) ?: ""
        val located = msg.data.getBoolean(SessionHandlerBundleKeys.LOCATED)
        sessionController.handleCmcdLocationUpdate(configurationId, located)
        qoeMetricsReportingController.handleLocationUpdate(configurationId, located)
    }

    // the Media Session Handler tells where the manifest of the media delivery session is served now (clause 4.14 of TS 26.512)
    private fun handleUpdateManifestLocation(msg: Message) {
        val manifestUrl = msg.data.getString(SessionHandlerBundleKeys.MANIFEST_URL) ?: return
        sessionController.handleManifestLocationUpdate(
            msg.data.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER),
            manifestUrl,
            msg.data.getString(SessionHandlerBundleKeys.HOSTED_MANIFEST_URL)
        )
    }

    private fun handleCmcdConfigurationUpdate(msg: Message) {
        val bundle: Bundle = msg.data
        bundle.classLoader = QoeMetricsRequest::class.java.classLoader
        val requests: List<QoeMetricsRequest> = bundle.getParcelableArrayList(SessionHandlerBundleKeys.CMCD_CONFIGURATIONS) ?: return
        sessionController.handleCmcdConfigurationUpdate(requests)
    }

    @UnstableApi
    private fun handleGetConsumptionReport(msg: Message) {
        consumptionReportingController.handleGetConsumptionReport(msg)
    }

    @UnstableApi
    private fun handleUpdatePlaybackConsumptionReportingConfiguration(msg: Message) {
        consumptionReportingController.updateLastConsumptionRequest(msg)
    }

    @UnstableApi
    private fun handleGetQoeMetricsReport(msg: Message) {
        qoeMetricsReportingController.handleGetQoeMetricsReport(msg)
    }

    @UnstableApi
    fun initialize(
        consumptionReportingController: IConsumptionReportingController,
        qoEMetricsReportingController: IQoEMetricsReportingController,
        sessionController: ISessionController
    ) {
        this.consumptionReportingController = consumptionReportingController
        this.qoeMetricsReportingController = qoEMetricsReportingController
        this.sessionController = sessionController
    }

    @UnstableApi
    fun getIncomingMessenger(): Messenger {
        return incomingMessenger
    }


    @UnstableApi
    fun reset() {
        consumptionReportingController.reset()
        sessionController.reset()
        qoeMetricsReportingController.reset()
    }

}