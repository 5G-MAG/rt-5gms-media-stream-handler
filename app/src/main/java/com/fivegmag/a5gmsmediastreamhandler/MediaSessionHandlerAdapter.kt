/*
License: 5G-MAG Public License (v1.0)
Author: Daniel Silhavy
Copyright: (C) 2023 Fraunhofer FOKUS
For full license terms please see the LICENSE file distributed with this
program. If this file is missing then the license can be retrieved from
https://drive.google.com/file/d/1cinCiA778IErENZ3JN52VFW-1ffHpx7Z/view
*/

package com.fivegmag.a5gmsmediastreamhandler

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.*
import android.util.Log
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import androidx.core.app.ActivityCompat
import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.helpers.Utils
import com.fivegmag.a5gmscommonlibrary.models.*
import com.fivegmag.a5gmsmediastreamhandler.controller.ConsumptionReportingController
import com.fivegmag.a5gmsmediastreamhandler.controller.QoEMetricsReportingController
import com.fivegmag.a5gmsmediastreamhandler.controller.SessionController
import com.fivegmag.a5gmsmediastreamhandler.player.L4sEcnMarkingEnabler
import com.fivegmag.a5gmsmediastreamhandler.player.PlayerCapabilities
import com.fivegmag.a5gmsmediastreamhandler.player.QosMonitoringResultsConsumer
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.ExoPlayerAdapter
import com.fivegmag.a5gmsmediastreamhandler.service.DynamicPolicyListener
import com.fivegmag.a5gmsmediastreamhandler.service.DynamicPolicyPayloads
import com.fivegmag.a5gmsmediastreamhandler.service.GeneralSessionListener
import com.fivegmag.a5gmsmediastreamhandler.service.SessionTerminationStopsMediaPlayer
import com.fivegmag.a5gmsmediastreamhandler.service.InitialBitRateRecommendation
import com.fivegmag.a5gmsmediastreamhandler.service.MediaPlayerNotificationForwarder
import com.fivegmag.a5gmsmediastreamhandler.service.NetworkAssistanceListener
import com.fivegmag.a5gmsmediastreamhandler.service.NetworkAssistancePayloads
import com.fivegmag.a5gmsmediastreamhandler.service.PlayerCapabilityPayloads
import com.fivegmag.a5gmsmediastreamhandler.service.PlayerStatusResponder
import com.fivegmag.a5gmsmediastreamhandler.service.MediaSessionHandlerPackage
import com.fivegmag.a5gmsmediastreamhandler.service.ServiceUrlIntents
import com.fivegmag.a5gmsmediastreamhandler.service.ServiceUrlPayloads
import com.fivegmag.a5gmsmediastreamhandler.service.UserPreferencePayloads
import com.fivegmag.a5gmsmediastreamhandler.service.IncomingMessageHandler
import com.fivegmag.a5gmsmediastreamhandler.service.MessengerService
import com.fivegmag.a5gmsmediastreamhandler.service.OutgoingMessageHandler
import com.fivegmag.a5gmsmediastreamhandler.streamer.MediaStreamer
import com.fivegmag.a5gmsmediastreamhandler.streamer.MediaStreamerLink

@UnstableApi
class MediaSessionHandlerAdapter() {
    companion object {
        const val TAG = "5GMS-MediaSessionHandlerAdapter"
    }

    private lateinit var context: Context
    private var resolvedMediaSessionHandlerPackage = MediaSessionHandlerPackage.STANDALONE_PACKAGE
    private lateinit var messengerService: MessengerService
    private lateinit var consumptionReportingController: ConsumptionReportingController
    private lateinit var qoeMetricsReportingController: QoEMetricsReportingController
    private lateinit var sessionController: SessionController
    private lateinit var outgoingMessageHandler: OutgoingMessageHandler
    private lateinit var incomingMessageHandler: IncomingMessageHandler
    private val utils = Utils()
    private val exoPlayerAdapter = ExoPlayerAdapter()
    private val playerCapabilities = PlayerCapabilities()
    private val initialBitRateRecommendation = InitialBitRateRecommendation { sessionId, componentReference ->
        requestBitRateRecommendation(sessionId, componentReference)
    }

    // the notifications of the Media Player go to the Media Session Handler at M11d as well as to the application (TS 26.512 V19.3.0 clause 13.2.5)
    private val notificationForwarder = MediaPlayerNotificationForwarder { messageType, payload ->
        outgoingMessageHandler.sendClientApiRequest(messageType, payload)
    }

    /**
     * The Media Streamer of uplink media streaming (TS 26.512 V19.3.0 clause 5): the Media Session Handler triggers it when a media delivery session of
     * an uplink Provisioning Session starts, and ends it with the session. The application (reference point M7u) subscribes to its notifications with
     * addNotificationListener(), reads its state, and starts and stops streaming with createMediaDeliverySession() and stopMediaStreaming().
     */
    val mediaStreamer = MediaStreamer()
    private val mediaStreamerLink = MediaStreamerLink(
        mediaStreamer,
        { messageType, payload -> outgoingMessageHandler.sendClientApiRequest(messageType, payload) },
        { mediaDeliverySessionIdentifier -> destroyMediaDeliverySession(mediaDeliverySessionIdentifier) }
    )

    /**
     * The package that runs the Media Session Handler. Null (default): the package of the context given to initialize() when the Media Session
     * Handler library is embedded in it, else the standalone application (see MediaSessionHandlerPackage). Set before initialize() to address
     * a specific package, for example MediaSessionHandlerPackage.STANDALONE_PACKAGE to use the standalone application although one is embedded.
     */
    var mediaSessionHandlerPackage: String? = null

    /**
     * API endpoint to initialize Media Session handling. Connects to the Media Session Handler and calls the provided callback function afterwards
     *
     * @param ctxt
     * @param epa
     * @param onConnectionToMediaSessionHandlerEstablished
     */

    fun initialize(
        context: Context,
        onConnectionToMediaSessionHandlerEstablished: () -> (Unit)
    ) {
        this.context = context
        resolvedMediaSessionHandlerPackage = MediaSessionHandlerPackage.resolve(context, mediaSessionHandlerPackage)
        Log.i(TAG, "Media Session Handler package: $resolvedMediaSessionHandlerPackage")

        outgoingMessageHandler = OutgoingMessageHandler()
        incomingMessageHandler = IncomingMessageHandler()
        exoPlayerAdapter.addNotificationListener(notificationForwarder)

        val reportingClientId = generateReportingClientId()

        consumptionReportingController =
            ConsumptionReportingController(exoPlayerAdapter, outgoingMessageHandler)
        consumptionReportingController.reportingClientId = reportingClientId
        consumptionReportingController.initialize()

        qoeMetricsReportingController =
            QoEMetricsReportingController(exoPlayerAdapter, outgoingMessageHandler)
        qoeMetricsReportingController.reportingClientId = reportingClientId
        qoeMetricsReportingController.initialize()

        sessionController = SessionController(
            context,
            exoPlayerAdapter,
            outgoingMessageHandler
        )
        sessionController.initialize()

        incomingMessageHandler.initialize(
            consumptionReportingController,
            qoeMetricsReportingController,
            sessionController
        )
        // the Media Session Handler interrogates the capabilities of the Media Player (TS 26.512 V19.3.0 clause 4.7.3)
        incomingMessageHandler.onL4sEnabled = playerCapabilities::onL4sEnabled
        incomingMessageHandler.onQosMonitoringResults = { id, results ->
            playerCapabilities.qosMonitoringResultsConsumer?.onQosMonitoringResults(id, results)
        }
        // the start of a media delivery session (TS 26.510 V19.2.0 clause 5.4.4): the Media Access Function asks for the initial bit rate recommendation
        incomingMessageHandler.onSessionHandlingActivated = initialBitRateRecommendation::onSessionStarted
        // the end of a media delivery session (step 16 of clause 5.12.3 of TS 26.501): the Media Session Handler stops the Media Player
        incomingMessageHandler.onSessionHandlingTerminated = SessionTerminationStopsMediaPlayer(exoPlayerAdapter)::onSessionTerminated
        // the trigger of uplink media streaming (clause 5.1 of TS 26.512) and the end of the session (clause 6.4 of TS 26.501) reach the Media Streamer
        mediaStreamerLink.attachTo(incomingMessageHandler)
        incomingMessageHandler.onPlayerCapabilitiesRequest = { mediaDeliverySessionId ->
            outgoingMessageHandler.sendClientApiRequest(
                SessionHandlerMessageTypes.GET_PLAYER_CAPABILITIES_REPLY,
                PlayerCapabilityPayloads.reply(mediaDeliverySessionId, playerCapabilities.list())
            )
        }
        // the Media Session Handler queries the status of the Media Player at M11d (TS 26.512 clause 12.2.1, item 1)
        val playerStatusResponder = PlayerStatusResponder(exoPlayerAdapter)
        incomingMessageHandler.onPlayerStatusRequest = { request ->
            outgoingMessageHandler.sendClientApiRequest(SessionHandlerMessageTypes.GET_PLAYER_STATUS_REPLY, playerStatusResponder.answer(request))
        }

        registerAccessNetworkCallback()

        messengerService = MessengerService(this.context, resolvedMediaSessionHandlerPackage)
        messengerService.initialize(incomingMessageHandler, outgoingMessageHandler)
        messengerService.bind(onConnectionToMediaSessionHandlerEstablished)
    }

    /** Where the answers and notification events of the general client API (TS 26.510 V19.2.0 clause 11.2) are delivered */
    var generalSessionListener: GeneralSessionListener?
        get() = incomingMessageHandler.generalSessionListener
        set(value) {
            incomingMessageHandler.generalSessionListener = value
        }

    /** Where the answers of the Dynamic Policy client API (TS 26.510 V19.2.0 clause 11.3) are delivered; its events arrive at the generalSessionListener */
    var dynamicPolicyListener: DynamicPolicyListener?
        get() = incomingMessageHandler.dynamicPolicyListener
        set(value) {
            incomingMessageHandler.dynamicPolicyListener = value
        }

    /**
     * The service component that the initial bit rate recommendation, which is requested when a media delivery session starts (clause 5.4.4), is for.
     * The answer arrives at the networkAssistanceListener. Empty (the default): the Media Session Handler decides which component the session cites.
     */
    var initialBitRateRecommendationComponent: String
        get() = initialBitRateRecommendation.componentReference
        set(value) {
            initialBitRateRecommendation.componentReference = value
        }

    /** Where the answers of the Network Assistance client API (clause 11.4) are delivered; its events arrive at the generalSessionListener */
    var networkAssistanceListener: NetworkAssistanceListener?
        get() = incomingMessageHandler.networkAssistanceListener
        set(value) {
            incomingMessageHandler.networkAssistanceListener = value
        }

    /**
     * capabilities of the Media Player configuration and settings API (TS 26.512 V19.3.0 table 13.2.4-1), a read-only list of table 13.2.4-2:
     * what the Media Session Handler gets when it interrogates the Media Player. Empty for the Media3 player as it is.
     */
    val capabilities: List<String> get() = playerCapabilities.list()

    /**
     * Declares that the Media Player has an L4S-capable transport stack (CAPABILITY_L4S, table 13.2.4-2): for the code that installs such a
     * stack in the player. With it the Media Session Handler may set l4SRequired in a Dynamic Policy request (clause 4.7.3).
     */
    fun setL4sTransportStackPresent(present: Boolean) {
        playerCapabilities.l4sTransportStackPresent = present
    }

    /**
     * Sets what enables ECN marking for L4S functionality in the L4S-capable transport stack of the Media Player: it is called with the media
     * delivery session when the Media Session Handler sends the L4S_ENABLED notification (TS 26.510 V19.2.0 clause 5.4.3). With it the Media
     * Player declares CAPABILITY_L4S, as with setL4sTransportStackPresent; the notification also arrives at the GeneralSessionListener.
     */
    fun setL4sEcnMarkingEnabler(enabler: L4sEcnMarkingEnabler?) {
        playerCapabilities.l4sEcnMarkingEnabler = enabler
    }

    /**
     * Sets what reacts to QoS monitoring results (for example the bit rate adaptation). With a consumer the Media Player declares CAPABILITY_QOS
     * (table 13.2.4-2), so that the Media Session Handler may set qoSMonitoringRequired (TS 26.512 V19.3.0 clause 4.7.3) and sends it the
     * QOS_MONITORING_ENABLED and QOS_MONITORING_RESULTS notifications (clause 4.9.3); the results are also given to the GeneralSessionListener.
     * Without one the Media Player does not declare it.
     */
    fun setQosMonitoringResultsConsumer(consumer: QosMonitoringResultsConsumer?) {
        playerCapabilities.qosMonitoringResultsConsumer = consumer
    }

    /**
     * OPERATION_POINT_CHANGED (TS 26.512 V19.3.0 table 13.2.5-1, TS 26.510 V19.2.0 clause 5.4.3): the Media Access Function tells the Media
     * Session Handler the Service Operation Point that is now selected, by its external reference, with its target QoS parameters (bit rates).
     * The Media Session Handler instantiates a Dynamic Policy for it if the one in force does not satisfy it.
     */
    fun notifyOperationPointChanged(
        mediaDeliverySessionIdentifier: String,
        serviceOperationPointReference: String,
        targetDownlinkBitRate: String? = null,
        targetUplinkBitRate: String? = null
    ) = outgoingMessageHandler.sendClientApiRequest(
        SessionHandlerMessageTypes.OPERATION_POINT_CHANGED,
        DynamicPolicyPayloads.operationPointChanged(mediaDeliverySessionIdentifier, serviceOperationPointReference, targetDownlinkBitRate, targetUplinkBitRate)
    )

    /** The Service Operation Points of a media delivery session (the policy template bindings of the Service Access Information), to the DynamicPolicyListener */
    fun getServiceOperationPoints(mediaDeliverySessionIdentifier: String) = outgoingMessageHandler.sendClientApiRequest(
        SessionHandlerMessageTypes.GET_SERVICE_OPERATION_POINTS, DynamicPolicyPayloads.serviceOperationPointsRequest(mediaDeliverySessionIdentifier)
    )

    /**
     * Hands a 3GPP Service URL to the Media Session Handler (TS 26.510 V19.2.0 clause 6.3). The Media Session Handler launches the media delivery
     * session and triggers playback in this Media Stream Handler; the HTTP status (TS 26.512 V19.3.0 clause 4.8.3.4) goes to the GeneralSessionListener.
     */
    fun launchServiceUrl(serviceUrl: String) = outgoingMessageHandler.sendClientApiRequest(
        SessionHandlerMessageTypes.LAUNCH_SERVICE_URL, ServiceUrlPayloads.launchRequest(serviceUrl)
    )

    /**
     * The intent that requests a 3GPP Service URL from the URL handler of the Media Session Handler (TS 26.512 V19.3.0 clause 4.8.3.1) for this
     * instance, after the connection to the Media Session Handler is established (the instance is its client). Start it for a result: the extra
     * HTTP_RESPONSE_CODE of the result is the HTTP status (clause 4.8.3.4), see ServiceUrlIntents.statusOf(). Playback is triggered in this instance.
     */
    fun serviceUrlIntent(serviceUrl: String): Intent =
        ServiceUrlIntents.request(serviceUrl, outgoingMessageHandler.clientMessenger(), resolvedMediaSessionHandlerPackage)

    /** getBDTInfo(), table 11.3.1.1-1; the return value (table 11.3.1.1-2) goes to the DynamicPolicyListener */
    fun getBDTInfo(sessionId: String, serviceOperationPointReference: String) = outgoingMessageHandler.sendClientApiRequest(
        SessionHandlerMessageTypes.GET_BDT_INFO, DynamicPolicyPayloads.bdtInfoRequest(sessionId, serviceOperationPointReference)
    )

    /**
     * activatePolicy(), table 11.3.1.2-1; the return value (table 11.3.1.2-2) goes to the DynamicPolicyListener. A Policy Template that is
     * QoS-related needs componentReference and the target bit rates, which are not parameters of the method (see the Media Session Handler).
     * mediaTransportParameters describes the media transport protocol of the application flow; the Media Session Handler conveys it to the Media AF.
     */
    fun activatePolicy(
        sessionId: String,
        serviceOperationPointReference: String,
        estimatedTransferVolume: Long? = null,
        componentReference: String? = null,
        targetDownlinkBitRate: String? = null,
        targetUplinkBitRate: String? = null,
        mediaTransportParameters: ProtocolDescription? = null
    ) = outgoingMessageHandler.sendClientApiRequest(
        SessionHandlerMessageTypes.ACTIVATE_POLICY,
        DynamicPolicyPayloads.activatePolicyRequest(
            sessionId, serviceOperationPointReference, estimatedTransferVolume, componentReference, targetDownlinkBitRate, targetUplinkBitRate,
            mediaTransportParameters
        )
    )

    /** deactivatePolicy(), table 11.3.1.3-1; the return value goes to the DynamicPolicyListener */
    fun deactivatePolicy(sessionId: String) = outgoingMessageHandler.sendClientApiRequest(
        SessionHandlerMessageTypes.DEACTIVATE_POLICY, DynamicPolicyPayloads.sessionRequest(sessionId)
    )

    /** The status currentDynamicPolicies of table 11.3.2-1, to the DynamicPolicyListener */
    fun getDynamicPolicyStatus(sessionId: String) = outgoingMessageHandler.sendClientApiRequest(
        SessionHandlerMessageTypes.GET_DYNAMIC_POLICY_STATUS, DynamicPolicyPayloads.sessionRequest(sessionId)
    )

    /**
     * How the Media Player reports CMCD to the Media AS at M4d: in HTTP request headers (the default, TS 26.512 V19.3.0 clause 4.9.2) or in
     * the query of the request URL. Takes effect for the next playback.
     */
    fun setCmcdUseQueryParameters(useQueryParameters: Boolean) = exoPlayerAdapter.setCmcdUseQueryParameters(useQueryParameters)

    /**
     * cmcdReporting of the Media Player configuration (TS 26.512 V19.3.0 clause 13.2.4): CMCD keys that are reported in addition to those of the
     * client metrics reporting configurations, the content identifier, and the transmission mode. Takes effect for the next playback.
     */
    fun setCmcdReporting(keys: List<String>? = null, contentId: String? = null, useQueryParameters: Boolean? = null) =
        exoPlayerAdapter.setCmcdReporting(keys, contentId, useQueryParameters)

    /**
     * serviceDescriptions[] of the Media Player configuration (clause 13.2.4), for client data reporting: each defines a service description
     * or, with the id of one in the manifest, modifies it; what it gives takes precedence over the Media Player Entry. Takes effect for the next playback.
     */
    fun setServiceDescriptions(descriptions: List<com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.ServiceDescriptionSettings>) =
        exoPlayerAdapter.setServiceDescriptions(descriptions)

    /**
     * mediaSettings[] of the Media Player configuration (clause 13.2.4): the Adaptation Set that is selected for each media type (video, audio, subtitle),
     * one of the availableMediaOptions of the status information. Takes effect as soon as the Adaptation Set is available.
     */
    fun setMediaSettings(settings: List<com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.MediaSettingSelection>) = exoPlayerAdapter.setMediaSettings(settings)

    /**
     * deliveryProtocols of desiredContentDeliveryConfiguration in the Media Player configuration (clause 13.2.4, table 13.2.4-4; values of
     * DeliveryProtocols), in decreasing order of preference: the Media Player uses the most preferred one that it supports (clause 4.9.1A). The
     * delivery-protocol parameters of a 3GPP Service URL take precedence. The multipath preference of the same object is not supported: the
     * Media Player has no multipath transport.
     */
    fun setDeliveryProtocols(protocols: List<String>?) = sessionController.setApplicationDeliveryProtocols(protocols)

    /**
     * The DRM system and the license server for protected content (TS 26.501 V19.4.0 clause 5.14.2): the Media Access Client requests the licenses
     * from the license server via reference point M13d. null: the content of the next playback is not protected. Takes effect for the next playback.
     */
    fun setDrmConfiguration(configuration: com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.DrmConfiguration?) =
        exoPlayerAdapter.setDrmConfiguration(configuration)

    /**
     * The authorization tokens that the application provides for the license requests (clause 5.14.2, step 18), by the HTTP header that carries each.
     * Takes effect for the next playback.
     */
    fun setDrmAuthorizationTokens(tokens: Map<String, String>) = exoPlayerAdapter.setDrmAuthorizationTokens(tokens)

    /** serviceDescriptionId of the Media Player configuration (clause 13.2.4): selects the service description that applies. Takes effect for the next playback. */
    fun setServiceDescriptionId(id: Long?) = exoPlayerAdapter.setServiceDescriptionId(id)

    /**
     * metricsConfiguration[] of the Media Player configuration (clause 13.2.4) for the CMCD metrics schemes (table 7.8.1-1): each is reported
     * together with the configurations of the Service Access Information. Other schemes are left out. Takes effect for the next playback.
     */
    fun setCmcdMetricsConfigurations(requests: List<com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest>) =
        sessionController.setApplicationMetricsConfigurations(requests)

    /** createMediaDeliverySession(), table 11.2.2.1-1: the media delivery session identifier is returned to the GeneralSessionListener */
    fun createMediaDeliverySession(
        serviceId: String,
        contentId: String? = null,
        entryPoint: String? = null,
        domainNames: List<String>? = null,
        accessToken: String? = null,
        serviceAccessInformation: com.fivegmag.a5gmscommonlibrary.models.ServiceAccessInformation? = null
    ) = outgoingMessageHandler.createMediaDeliverySession(serviceId, contentId, entryPoint, domainNames, accessToken, serviceAccessInformation)

    /**
     * The Stop command of the application to the Media Streamer (TS 26.501 V19.4.0 clause 6.4, step 2): the Media Streamer stops streaming and
     * releases the uplink transport session, and the media delivery session ends at the Media Session Handler, which releases what it holds for it.
     */
    fun stopMediaStreaming(mediaDeliverySessionIdentifier: String) = mediaStreamerLink.stop(mediaDeliverySessionIdentifier)

    /** destroyMediaDeliverySession(), table 11.2.2.2-1 */
    fun destroyMediaDeliverySession(mediaDeliverySessionIdentifier: String) =
        outgoingMessageHandler.destroyMediaDeliverySession(mediaDeliverySessionIdentifier)

    /** The general status of table 11.2.3-1, returned to the GeneralSessionListener */
    fun getSessionStatus(mediaDeliverySessionIdentifier: String) =
        outgoingMessageHandler.getSessionStatus(mediaDeliverySessionIdentifier)

    /** requestBitRateRecommendation(), table 11.4.1.1-1; the return value (table 11.4.1.1-2) goes to the NetworkAssistanceListener */
    fun requestBitRateRecommendation(sessionId: String, componentReference: String) = outgoingMessageHandler.sendClientApiRequest(
        SessionHandlerMessageTypes.REQUEST_BIT_RATE_RECOMMENDATION, NetworkAssistancePayloads.request(sessionId, componentReference)
    )

    /** requestDeliveryBoost(), table 11.4.1.2-1; the return value (table 11.4.1.2-2) goes to the NetworkAssistanceListener */
    fun requestDeliveryBoost(sessionId: String, componentReference: String) = outgoingMessageHandler.sendClientApiRequest(
        SessionHandlerMessageTypes.REQUEST_DELIVERY_BOOST, NetworkAssistancePayloads.request(sessionId, componentReference)
    )

    /**
     * The consumption reporting user preferences that the Media Player transmits to the Media Session Handler (step 8 of clause 5.6.1 and step 2 of clause
     * 5.12.3 of TS 26.501): whether the user allows consumption reports to be sent (implementation choice, the specification is silent)
     */
    fun setConsumptionReportingPreferences(enabled: Boolean) = outgoingMessageHandler.sendClientApiRequest(
        UserPreferencePayloads.CONSUMPTION_REPORTING_MESSAGE, UserPreferencePayloads.consumptionReporting(enabled)
    )

    /**
     * The user preference for the delivery network of a hybrid unicast and MBS service (clause 5.12.4.1 of TS 26.501): DeliveryNetworkPreferences.AUTOMATIC
     * (the default) or UNICAST; the Media Session Handler tells this instance where the manifest is requested when that changes (implementation choice)
     */
    fun setDeliveryNetworkPreference(preference: String) = outgoingMessageHandler.sendClientApiRequest(
        UserPreferencePayloads.DELIVERY_NETWORK_MESSAGE, UserPreferencePayloads.deliveryNetwork(preference)
    )

    /** The status of Consumption Reporting (table 11.5.2-1), returned to the GeneralSessionListener */
    fun getConsumptionReportingStatus(mediaDeliverySessionIdentifier: String) =
        outgoingMessageHandler.getConsumptionReportingStatus(mediaDeliverySessionIdentifier)

    /** The status of Metrics Reporting (table 11.6.2-1), returned to the GeneralSessionListener */
    fun getMetricsReportingStatus(mediaDeliverySessionIdentifier: String) =
        outgoingMessageHandler.getMetricsReportingStatus(mediaDeliverySessionIdentifier)

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /**
     * The network slice and the Data Network that the media is accessed through, null for what is not known (TS 26.510 V19.2.0 table 9.6.3.2-1).
     * Android does not tell an application either, so the caller is the one that knows them. Call it again when they change: with access
     * reporting, a new consumption reporting unit starts then (clause 5.3.6.1).
     */
    fun setAccessNetworkIdentity(sliceInfo: Snssai?, dataNetworkName: String?) {
        exoPlayerAdapter.eventBus.post(com.fivegmag.a5gmsmediastreamhandler.controller.AccessNetworkIdentityEvent(sliceInfo, dataNetworkName))
    }

    /** An event when the default network of the UE changes (the access network of the media delivery session) */
    private fun registerAccessNetworkCallback() {
        val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var current: Network? = null

            override fun onAvailable(network: Network) {
                val changed = current != null && current != network
                current = network
                if (changed) {
                    exoPlayerAdapter.eventBus.post(
                        com.fivegmag.a5gmsmediastreamhandler.controller.AccessNetworkChangedEvent()
                    )
                }
            }
        }
        try {
            connectivityManager.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (_: SecurityException) {
            // without the permission an access network change is not seen
        }
    }

    /**
     * The GPSI is either a mobile subscriber ISDN number (MSISDN) or an external identifier
     *
     */
    @SuppressLint("Range")
    fun generateReportingClientId(): String {
        val strGpsi: String
        var strMsisdn = ""
        if (ReportingClientIdStore.msisdnIsAvailableOn(Build.VERSION.SDK_INT)) {
            strMsisdn = ReportingClientIdStore.msisdnOf(getMsisdn()).orEmpty()
        }
        strGpsi = if (strMsisdn != "") {
            strMsisdn
        } else {
            // a random identifier is kept, so that it is stable (TS 26.510 V19.2.0 clause 5.3.6.2)
            val preferences = context.getSharedPreferences("5gms-media-stream-handler", Context.MODE_PRIVATE)
            ReportingClientIdStore(
                { preferences.getString("reportingClientId", null) },
                { preferences.edit().putString("reportingClientId", it).apply() },
                { utils.generateUUID() }
            ).get()
        }

        return strGpsi
    }

    /**
     * MSISDN = CC + NDC + SN
     *
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun getMsisdn(): String {
        var strMsisdn = ""

        if (ActivityCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_PHONE_NUMBERS
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            val subscriptionManager: SubscriptionManager =
                context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager

            val subscriptionInfoList: MutableList<SubscriptionInfo>? =
                subscriptionManager.activeSubscriptionInfoList
            if (subscriptionInfoList != null) {
                for (subscriptionInfo in subscriptionInfoList) {
                    strMsisdn =
                        subscriptionManager.getPhoneNumber(getActiveSIMIdx(subscriptionInfoList))
                }
            }
        }

        return strMsisdn
    }

    /**
     * In case of multi SIM cards, get the the index of SIM which is used for the traffic
     * If none of them match, use the first as default
     *
     */
    private fun getActiveSIMIdx(subscriptionInfoList: List<SubscriptionInfo>): Int {
        val telephonyManager =
            context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        val simOPName: String = telephonyManager.simOperatorName

        var subscriptionIdx = 1
        for (subscriptionInfo in subscriptionInfoList) {
            val subscriptionId = subscriptionInfo.subscriptionId
            val subscriptionName: String = subscriptionInfo.carrierName as String

            if (subscriptionName == simOPName) {
                subscriptionIdx = subscriptionId
            }
        }

        return subscriptionIdx
    }

    /**
     * API endpoint to close the connection to the MediaSessionHandler
     *
     */
    fun reset() {
        networkCallback?.let {
            (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.unregisterNetworkCallback(it)
        }
        networkCallback = null
        mediaStreamer.stop()
        messengerService.reset()
    }

    /**
     * API endpoint for application to set the M5 endpoint in the MediaSessionHandler.
     * An IPC call is send by this function to the MediaSessionHandler to update the M5 URL.
     *
     * @param m5BaseUrl
     */
    fun setM5Endpoint(m5BaseUrl: String) {
        messengerService.setM5Endpoint(m5BaseUrl)
    }

    /**
     * API endpoint to send a ServiceListEntry to the MediaSessionHandler to trigger the playback process.
     *
     * @param serviceListEntry
     */
    fun initializePlaybackByServiceListEntry(serviceListEntry: ServiceListEntry) {
        if (exoPlayerAdapter.hasActiveMediaItem()) {
            consumptionReportingController.triggerConsumptionReport()
            qoeMetricsReportingController.triggerQoeMetricsReports()
        }
        messengerService.initializePlaybackByServiceListEntry(serviceListEntry)
    }

    /**
     * API endpoint to get the instance of ExoPlayerAdapter
     *
     */
    fun getExoPlayerAdapter(): ExoPlayerAdapter {
        return exoPlayerAdapter
    }
}