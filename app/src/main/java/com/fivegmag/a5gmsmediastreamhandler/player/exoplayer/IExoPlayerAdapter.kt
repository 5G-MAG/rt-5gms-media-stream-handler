package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.content.Context
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

interface IExoPlayerAdapter {

    /** The event bus of this instance: the events of its player reach only the components of the same instance */
    val eventBus: org.greenrobot.eventbus.EventBus

    fun initialize(
        exoPlayerView: PlayerView,
        context: Context
    )

    /**
     * The methods after initialize() cite the media delivery session identifier as an input parameter (TS 26.512 V19.3.0 clause 13.2.3.2): a Media Player
     * instance serves one media delivery session, and a method that cites another identifier is refused with an IllegalArgumentException and changes
     * nothing. Omitting the identifier (null) means the session of the instance.
     */
    fun attach(url: String, contentType: String = "", mediaDeliverySessionId: String? = null)

    /**
     * CMCD (TS 26.512 V19.3.0 clause 10.5.1): only the classes of the CMCD metrics schemes in the client metrics reporting
     * configurations are reported, with the media delivery session identifier as sid; none without such a scheme. The default
     * transmission mode is HTTP request headers (clause 7.8, the Media Session Handler); the application may use query parameters.
     */
    fun configureCmcd(
        schemes: Collection<String>,
        sessionId: String?,
        contentId: String?,
        metricsByScheme: Map<String, List<String>> = emptyMap()
    )
    fun setCmcdUseQueryParameters(useQueryParameters: Boolean)

    /**
     * What the playback request carries for CMCD besides the configurations: the client-data-reporting-mode of the 3GPP Service URL and the client
     * data reporting of the Media Player Entry (clause 10.5.1). The mode of the URL takes precedence over the setting of the application, and that
     * over the entry.
     */
    fun configureCmcdMediaPlayerEntry(
        entries: List<com.fivegmag.a5gmscommonlibrary.session.ClientDataReportingEntry>,
        clientDataReportingMode: String?,
        context: com.fivegmag.a5gmscommonlibrary.session.MediaPlayerEntryContext? = null
    )

    /** serviceDescriptions[] of the settings API (clause 13.2.4): they define or modify service descriptions for the next playback */
    fun setServiceDescriptions(descriptions: List<ServiceDescriptionSettings>)

    /** mediaSettings[] of the settings API (clause 13.2.4): the Adaptation Set that is selected for each media type, from the available media options */
    fun setMediaSettings(settings: List<MediaSettingSelection>)

    /** serviceDescriptionId of the settings API (clause 13.2.4): the service description that applies to the next playback; null: none selected */
    fun setServiceDescriptionId(id: Long?)

    /**
     * The content delivery protocols of desiredContentDeliveryConfiguration (clause 13.2.4, table 13.2.4-4; the delivery-protocol parameters of the 3GPP
     * Service URL give the same), in decreasing order of preference. The Media Player uses the most preferred one that it supports (clause 4.9.1A);
     * the requests that are made from now on offer its protocols. null or an empty list: no preference.
     */
    fun setHostRecords(records: List<com.fivegmag.a5gmscommonlibrary.session.HostRecord>?)

    /**
     * Where the manifest of the media delivery session is served now (UPDATE_MANIFEST_LOCATION of the Media Session Handler; TS 26.512 V19.3.0 clause 4.14:
     * "If the 5GMSd service is currently available as an MBS User Service, the 5GMSd Client forwards the manifest request to the Media Server in the MBSTF
     * Client ...; otherwise, it forwards the request to the 5GMSd AS"): [manifestUrl] is the Media Entry Point as the 5GMSd AS serves it and
     * [hostedManifestUrl] the manifest on the Media Server in the MBSTF Client while the service is an MBS User Service (null otherwise). A request for either
     * URL goes to the hosted one when there is one, to [manifestUrl] otherwise. null for [manifestUrl]: no routing (a new playback starts so).
     */
    fun setManifestLocation(manifestUrl: String?, hostedManifestUrl: String?)

    fun setDeliveryProtocols(protocols: List<String>?)

    /**
     * The DRM configuration of the next playback (TS 26.501 V19.4.0 clause 5.14.2): the DRM system and the license server that the Media Access Client
     * requests licenses from via reference point M13d. null: the next playback is not protected (as before). Takes effect for the next attach().
     */
    fun setDrmConfiguration(configuration: DrmConfiguration?)

    /**
     * The authorization tokens that the application provides to the Media Access Client and the DRM Client (clause 5.14.2, step 18): the license
     * requests of the next playback carry them. The key is the HTTP header of the license request and the value the token. Implementation choice (the
     * specification is silent): how a token reaches the license server is not defined, M13d has no specific procedures (TS 26.512 clause 4.10B). The
     * tokens are used only for a playback that has a DRM configuration. Takes effect for the next attach().
     */
    fun setDrmAuthorizationTokens(tokens: Map<String, String>)

    /**
     * The cmcdReporting setting of the configuration and settings API (TS 26.512 V19.3.0 clause 13.2.4): keys that are reported in addition to
     * those of the client metrics reporting configurations (clause 10.5.1: the Media Player reports the union), the content identifier and
     * the transmission mode. The sid is that of the media delivery session. Null values leave the setting out.
     */
    fun setCmcdReporting(keys: List<String>?, contentId: String?, useQueryParameters: Boolean?)

    /**
     * The part of the media delivery session for which each provisioned CMCD configuration reports (TS 26.510 V19.2.0 table 8.7.3.1-1:
     * reportingStartOffset and reportingDuration), counted from this call. The sid is sent in every request regardless.
     */
    /** Whether the UE is inside the locationFilter of a CMCD configuration; the keys of such a configuration are sent only while it is */
    fun setCmcdLocated(configurationId: String, located: Boolean)

    /**
     * The client metrics reporting configurations changed during the session (TS 26.510 V19.2.0 clause 5.3.5.1): the keys, the windows and the
     * locationFilters follow them from the next request on. The media delivery session identifier, the content identifier, the start of the
     * session and what is known of the location stay.
     */
    fun updateCmcdConfiguration(
        schemes: Collection<String>,
        metricsByScheme: Map<String, List<String>>,
        requests: List<com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest>
    )

    fun configureCmcdReportingWindows(requests: List<com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest>)
    /** The content identifier that the 5GMS Client knows for the media being consumed, if any (the one that populates the CMCD cid key) */
    fun getContentIdentifier(): String?
    fun hasActiveMediaItem() : Boolean
    fun getCurrentManifestUri(): String
    fun getCurrentManifestUrl(): String

    /**
     * preload(), play() and seek() have the input parameter urlOrMPD of clauses 13.2.3.4, 13.2.3.5 and 13.2.3.7 (here a URL of an MPD): when the Media Player is
     * INITIALIZED the method invokes attach() internally with it; in any other state it is not used. Without it the Media Player has to be attached already.
     */
    fun preload(mediaDeliverySessionId: String? = null, urlOrMPD: String? = null)
    fun play(mediaDeliverySessionId: String? = null, urlOrMPD: String? = null)
    fun pause(mediaDeliverySessionId: String? = null)
    fun seek(time: Long, mediaDeliverySessionId: String? = null, urlOrMPD: String? = null)

    /**
     * downloadAndStore() of the Media Player API (TS 26.512 V19.3.0 clause 13.2.3.7A): downloads the media of the Media Entry Point [url] (an MPD),
     * the Adaptation Sets and Representations named by [serviceComponents] (all when empty), and stores it for later playback; the state is
     * DOWNLOADING until the download completes, successfully or not, when it is IDLE again. DOWNLOAD_STARTED, DOWNLOAD_COMPLETED and DOWNLOAD_ERROR
     * are notified. [background]: the content is acquired under the Background Data Transfer that the Media Session Handler arranged (clause 5.7.8
     * of TS 26.501). A download that is not complete at [deadline] is removed (ERROR_DOWNLOAD_DEADLINE_MISSED); what is complete is removed at
     * [expiry], which shall be after the deadline (IllegalArgumentException otherwise). Returns the Media Entry Point in local storage, which
     * attach(), preload() and play() play; it is there when DOWNLOAD_COMPLETED has been notified. The Media Player has to be INITIALIZED or READY
     * (IllegalStateException otherwise); if INITIALIZED, attach() is invoked with the URL. reset() and destroy() give up a download in progress.
     */
    fun downloadAndStore(
        url: String,
        serviceComponents: List<String> = emptyList(),
        background: Boolean = false,
        deadline: java.time.Instant? = null,
        expiry: java.time.Instant? = null,
        mediaDeliverySessionId: String? = null
    ): String
    fun stop()

    /**
     * reset() of the Media Player API (clause 13.2.3.8): the playback and the requests end, the current MPD is removed, the media that this Media Player instance
     * downloaded and stored is discarded, and the Media Player is INITIALIZED again. The end of a media delivery session stops the playback the same way but keeps
     * the stored media for later playback ([discardStoredMedia] false): it goes at its expiry.
     */
    fun reset(mediaDeliverySessionId: String? = null, discardStoredMedia: Boolean = true)
    fun destroy(mediaDeliverySessionId: String? = null)
    fun getPlayerInstance(): ExoPlayer
    fun getPlaybackState(): Int
    fun getCurrentPosition(): Long
    /** The buffer length in milliseconds, the unit of the BufferLevel metric; getStatusInformation(BUFFER_LENGTH) gives seconds */
    fun getBufferLength(): Long
    fun getAverageThroughput(): Long
    fun getCurrentPeriodId(): String
    fun getStatusInformation(status: String): Any?

    /**
     * The status information of table 13.2.6-1 that has a media type as parameter (mediaSetting, availableMediaOptions): video, audio, subtitle or
     * all (null is all); the others as getStatusInformation(status)
     */
    fun getStatusInformation(status: String, mediaType: String?): Any?
    fun getPlayerState(): String

    /** The state of the Media Player of TS 26.512 V19.3.0 table 13.2.2-1 (the method getPlayerState gives the state of the playback of the library) */
    fun getMediaPlayerState(): String

    /** The media delivery session that this Media Player serves (TS 26.512 clause 13.2.3.2); null until one is given. Its status information is provided for that session */
    fun getMediaDeliverySessionId(): String?

    /** The notifications of the Media Player (clause 13.2.5) go to the listeners, with the media delivery session identifier */
    fun addNotificationListener(listener: MediaPlayerNotificationListener)
    fun removeNotificationListener(listener: MediaPlayerNotificationListener)

    /**
     * A notification about the metrics of the Media Player (METRIC_ADDED, METRIC_CHANGED, METRIC_UPDATED, METRICS_CHANGED of clause 13.2.5) from the
     * metrics collection; the metric identifier is the one of METRIC_CHANGED and METRIC_UPDATED. The adapter adds the media delivery session identifier.
     */
    fun notifyMetricEvent(event: String, metricIdentifier: String?) {}

    /**
     * Where the status information pathmetrics of table 13.2.6-1 of TS 26.512 V19.3.0 comes from: the metrics collection of the media delivery session
     * gives, for each configured metrics collecting scheme, the data blobs of the metrics at the time of the query. null: no metrics are collected.
     */
    fun setPathMetricsProvider(provider: (() -> List<List<String>>)?) {}

    // Device information for QoE metrics
    fun getVideoWidth(): Int
    fun getVideoHeight(): Int
    fun getScreenWidth(): Int
    fun getScreenHeight(): Int
    fun getPixelDensityX(): Float
    fun getPixelDensityY(): Float

    /** The refresh rate of the display in Hz, 0 if the platform gives none (VrDeviceInformation, TS 26.118 V19.0.0 clause 9.3.4) */
    fun getDisplayRefreshRate(): Float

    /** Calls the listener when the display changes (refresh rate, size); returns the function that removes it. The default adapter has no display to watch. */
    fun addDisplayChangedListener(listener: () -> Unit): () -> Unit = {}
}