package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.content.Context
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.upstream.CmcdConfiguration
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.CmcdConfiguration.MODE_QUERY_PARAMETER
import androidx.media3.exoplayer.upstream.CmcdConfiguration.MODE_REQUEST_HEADER
import com.fivegmag.a5gmscommonlibrary.helpers.CmcdSchemes
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import com.fivegmag.a5gmscommonlibrary.session.ClientDataReportingEntry
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.util.EventLogger
import androidx.media3.ui.PlayerView
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerErrorReasons
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMediaTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerStates
import com.fivegmag.a5gmscommonlibrary.helpers.PlayerStates
import com.fivegmag.a5gmscommonlibrary.helpers.StatusInformation
import com.fivegmag.a5gmscommonlibrary.helpers.UserAgentTokens
import java.util.UUID

@UnstableApi
class ExoPlayerAdapter: IExoPlayerAdapter {
    override val eventBus: org.greenrobot.eventbus.EventBus = org.greenrobot.eventbus.EventBus.builder().build()
    private lateinit var playerInstance: ExoPlayer
    private lateinit var playerView: PlayerView
    private lateinit var context: Context
    private var activeMediaItem: MediaItem? = null
    private lateinit var activeManifestUrl: String
    private lateinit var playerListener: ExoPlayerListener
    private lateinit var bandwidthMeter: DefaultBandwidthMeter

    // the state of the Media Player of TS 26.512 V19.3.0 table 13.2.2-1, that the methods of clause 13.2.3 change (table 13.2.3.1-1)
    // The state of table 13.2.2-1 is moved by the methods only (table 13.2.3.1-1). Implementation choice, text silent, see CR-042 (open item O-18):
    // buffering, the end of playback and an error define no state in the table, so none of them changes it (they are notifications, clause 13.2.5).
    @Volatile private var mediaPlayerState = MediaPlayerStates.IDLE
    private val notificationListeners = java.util.concurrent.CopyOnWriteArrayList<MediaPlayerNotificationListener>()
    private var notifier: MediaPlayerNotifier? = null

    // the end of the media that was loaded for each media type, for the status information bufferLength of one media type
    internal val mediaBufferLengths = MediaBufferLengths()

    // the transport connections of reference point M4d (table 13.2.6-3): a change is the notification TRANSPORT_CONNECTION_STATUS_CHANGED (table 13.2.5-1)
    private val transportConnections = TransportConnections { status ->
        notifier?.notify(MediaPlayerNotificationEvents.TRANSPORT_CONNECTION_STATUS_CHANGED, transportConnectionStatus = status)
    }

    // the Service Operation Points of the manifest and the one that is operative (table 13.2.6-2); a change is the notification OPERATION_POINT_CHANGED
    @Volatile private var callbackHandler: android.os.Handler? = null
    private fun onPlayerThread(block: () -> Unit) {
        val handler = callbackHandler
        if (handler != null) handler.post(block) else block()
    }

    private val serviceOperationPoints = ServiceOperationPoints(
        onServiceDescription = { event -> onPlayerThread { notifier?.notify(event) } },
        onChanged = { reference -> onPlayerThread { notifier?.notify(MediaPlayerNotificationEvents.OPERATION_POINT_CHANGED, serviceOperationPointReference = reference) } }
    )

    // the notifications about the media and the buffer (SOURCE_INITIALIZED, AVAILABLE_MEDIA_CHANGED, BUFFER_EMPTY, BUFFER_LOADED, AST_IN_FUTURE)
    private var mediaNotifier: MediaPlayerMediaNotifier? = null

    // the error of a presentation that has no Adaptation Set that the platform can play
    private var playableAdaptationSets: PlayableAdaptationSets? = null

    // attach() has the player read the MPD, the methods that initiate the streaming have it load the media (clauses 13.2.3.3 and 13.2.3.4)
    private val mediaLoadHold = MediaLoadHold()

    // SERVICE_DESCRIPTION_VIOLATED: the operative Service Operation Point is compared with what the player does
    private var serviceDescriptionMonitor: ServiceDescriptionMonitor? = null

    // mediaSettings[] of the settings API: the Adaptation Sets that the application selected
    private var mediaSettingsSelector: MediaSettingsSelector? = null
    @Volatile private var mediaSettings: List<MediaSettingSelection> = emptyList()

    // the download and store function (clause 13.2.3.7A); the executors are those of the downloads of this instance
    private var downloads: MediaDownloads? = null
    private var downloadWorker: java.util.concurrent.ExecutorService? = null
    private var downloadScheduler: java.util.concurrent.ScheduledExecutorService? = null

    // the end of a download is the transition to IDLE (clause 13.2.3.7A) and a notification; the state is left alone if the application has moved it since
    private val downloadListener = object : DownloadListener {
        override fun onStarted() {
            notifier?.notify(MediaPlayerNotificationEvents.DOWNLOAD_STARTED)
        }

        override fun onCompleted(download: StoredDownload) {
            if (mediaPlayerState == MediaPlayerStates.DOWNLOADING) mediaPlayerState = MediaPlayerStates.IDLE
            notifier?.notify(MediaPlayerNotificationEvents.DOWNLOAD_COMPLETED)
        }

        override fun onFailed(reason: String) {
            if (mediaPlayerState == MediaPlayerStates.DOWNLOADING) mediaPlayerState = MediaPlayerStates.IDLE
            notifier?.notify(MediaPlayerNotificationEvents.DOWNLOAD_ERROR, reason)
        }
    }

    companion object {
        private const val SERVICE_DESCRIPTION_TAG = "ServiceDescription"
        private const val ENTRY_TAG = "CmcdMediaPlayerEntry"
        private const val DOWNLOADS_DIRECTORY = "5gms-downloads"

        // the transmission mode of CMCD: HTTP request headers by default, the URL query when asked (TS 26.512 V19.3.0 clause 4.9.2)
        fun getCmcdMode(useQueryParameters: Boolean): Int =
            if (useQueryParameters) MODE_QUERY_PARAMETER else MODE_REQUEST_HEADER

        // the transmission mode of one playback (TS 26.512 V19.3.0 clauses 10.5.1 and 12.4): the client-data-reporting-mode of the 3GPP Service URL
        // takes precedence over the Media Player Entry; so does the setting of the application, which the URL has not overridden; the entry is
        // honoured only when neither gave a mode
        fun getCmcdUsesQueryParameters(urlMode: String?, applicationSetting: Boolean?, entries: List<ClientDataReportingEntry>): Boolean =
            CmcdMediaPlayerEntry.usesQueryParameters(urlMode) ?: applicationSetting
                ?: entries.firstNotNullOfOrNull { CmcdMediaPlayerEntry.usesQueryParameters(it.mode) } ?: false

        // clause 10.1A: all media requests cite the media delivery session identifier in the CMCD-Session header (clause 6.2.3.6); in header mode
        // the player has put it there already. In query mode a request that carries the CMCD query argument has the identifier in it: CTA-5004-B
        // clause 3 says a report uses only one data transmission mode and clause 6 has a server ignore the query argument when a CMCD header is
        // present, so the header would discard the other keys. Implementation choice, texts conflicting, see CR-034 (open item O-27): clause 10.1A (the
        // header on all media requests) against clause 10.5.1 (the mode follows the configuration), the more specific, and CTA-5004-B. Other requests get the header.
        // CMCD data is in the headers CMCD-Object, CMCD-Request, CMCD-Session and CMCD-Status or in the CMCD query argument of the request (CTA-5004-B)
        fun carriesCmcdData(dataSpec: androidx.media3.datasource.DataSpec): Boolean =
            dataSpec.httpRequestHeaders.keys.any { key -> CMCD_HEADERS.any { it.equals(key, ignoreCase = true) } } ||
                dataSpec.uri.getQueryParameter(CmcdMediaPlayerEntry.QUERY_PARAMETER) != null
        private val CMCD_HEADERS = listOf("CMCD-Object", "CMCD-Request", "CMCD-Session", "CMCD-Status")

        fun withSessionIdentifierHeader(dataSpec: androidx.media3.datasource.DataSpec, sessionId: String?, useQueryParameters: Boolean): androidx.media3.datasource.DataSpec {
            if (sessionId == null || !useQueryParameters) return dataSpec
            if (dataSpec.httpRequestHeaders.keys.any { it.equals("CMCD-Session", ignoreCase = true) }) return dataSpec
            if (dataSpec.uri.getQueryParameter(CmcdMediaPlayerEntry.QUERY_PARAMETER) != null) return dataSpec
            return dataSpec.withAdditionalHeaders(mapOf("CMCD-Session" to "sid=\"$sessionId\""))
        }

        // clause 10.1A: every media request of a download cites the media delivery session identifier in the CMCD-Session header (clause 6.2.3.6); the
        // player produces no CMCD data for a download, so the header is always added here
        fun withSessionIdentifierOnDownload(dataSpec: androidx.media3.datasource.DataSpec, sessionId: String?): androidx.media3.datasource.DataSpec =
            if (sessionId == null) dataSpec else dataSpec.withAdditionalHeaders(mapOf("CMCD-Session" to "sid=\"$sessionId\""))

        // the keys of the provisioned schemes, plus sid: every M4d request cites the media delivery session identifier
        // in the CMCD-Session header (TS 26.512 clauses 10.1A and 6.2.3.6), also when no CMCD scheme is provisioned;
        // plus cid whenever a CMCD report is made (clause 10.5.1: the content identifier is in every report, if available)
        fun getCmcdAllowedKeys(
            schemes: Collection<String>,
            sessionId: String?,
            metricsByScheme: Map<String, List<String>> = emptyMap()
        ): Set<String> {
            val keys = HashSet<String>()
            for (scheme in schemes) {
                val classKeys = CmcdSchemes.KEYS[scheme] ?: continue
                keys.addAll(selectCmcdKeys(scheme, classKeys, metricsByScheme[scheme]))
            }
            if (keys.isNotEmpty()) keys.add("cid")
            if (keys.isNotEmpty() || sessionId != null) keys.add("sid")
            return keys
        }

        /** The CMCD keys of one configuration and the part of the session (ms from its start) in which they are reported */
        data class CmcdRule(val configurationId: String, val keys: Set<String>, val startMs: Long, val endMs: Long?, val locationFiltered: Boolean)

        fun getCmcdRules(requests: List<QoeMetricsRequest>): List<CmcdRule> =
            requests.mapNotNull { request ->
                val scheme = request.scheme ?: return@mapNotNull null
                val classKeys = CmcdSchemes.KEYS[scheme] ?: return@mapNotNull null
                val startMs = (request.reportingStartOffset ?: 0L).coerceAtLeast(0L) * 1000L
                CmcdRule(
                    request.metricsReportingConfigurationId,
                    withContentId(selectCmcdKeys(scheme, classKeys, request.metrics)),
                    startMs,
                    request.reportingDuration?.coerceAtLeast(0L)?.let { startMs + it * 1000L },
                    request.locationFiltered
                )
            }

        // a key other than sid is sent only while a configuration that names it has its reporting window open and, if it has a locationFilter,
        // the UE is inside it (not before the Media Session Handler has said so); no rules, no restriction
        fun isCmcdKeyInWindow(rules: List<CmcdRule>, key: String, elapsedMs: Long, located: (String) -> Boolean = { true }): Boolean =
            key == "sid" || rules.isEmpty() ||
                rules.any {
                    key in it.keys && elapsedMs >= it.startMs && (it.endMs == null || elapsedMs <= it.endMs) &&
                        (!it.locationFiltered || located(it.configurationId))
                }

        // clause 10.5.1: the content identifier is in every CMCD report, whatever class the configuration selects (the player leaves it out
        // when there is none); a configuration that selects no key makes no report
        private fun withContentId(keys: Set<String>): Set<String> = if (keys.isEmpty()) keys else keys + "cid"

        // TS 26.512 V19.3.0 clause E.2.5: a term is #<class> or #<class>/<key>, the class being the one of the scheme; no term selects the
        // whole class (clause E.2.1: the terminal path elements are pruned to select all below a common branch)
        private fun selectCmcdKeys(scheme: String, classKeys: Set<String>, terms: List<String>?): Set<String> {
            if (terms.isNullOrEmpty()) return classKeys
            val cmcdClass = scheme.substringAfterLast(':')
            val selected = HashSet<String>()
            for (term in terms) {
                val path = term.substringAfter('#', "")
                if (path == cmcdClass) selected.addAll(classKeys)
                else if (path.startsWith("$cmcdClass/") && path.substringAfter('/') in classKeys) selected.add(path.substringAfter('/'))
            }
            return selected
        }
    }

    // the CMCD keys that the provisioned schemes allow, the sid and cid of the media delivery session and the transmission mode
    @Volatile private var cmcdAllowedKeys: Set<String> = emptySet()
    @Volatile private var cmcdSessionId: String? = null
    @Volatile private var cmcdContentId: String? = null
    @Volatile private var cmcdApplicationSetting: Boolean? = null
    @Volatile private var cmcdUrlMode: String? = null
    @Volatile private var cmcdEntries: List<ClientDataReportingEntry> = emptyList()
    @Volatile private var cmcdApplicationReporting: ClientDataReportingEntry? = null
    // the entries that an Event can activate (clause K.6 of the ISO text) and what has been activated so far
    @Volatile private var cmcdEventEntries: List<ClientDataReportingEntry> = emptyList()
    private val serviceDescriptionActivation = ServiceDescriptionActivation()
    private val adaptationSetOfRequests = AdaptationSetOfRequests()
    @Volatile private var serviceDescriptions: List<ServiceDescriptionSettings> = emptyList()
    @Volatile private var serviceDescriptionId: Long? = null
    @Volatile private var cmcdRules: List<CmcdRule> = emptyList()
    @Volatile private var cmcdStartMs = 0L
    private val cmcdLocated = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    override fun configureCmcd(schemes: Collection<String>, sessionId: String?, contentId: String?, metricsByScheme: Map<String, List<String>>) {
        cmcdAllowedKeys = getCmcdAllowedKeys(schemes, sessionId, metricsByScheme)
        cmcdSessionId = sessionId
        cmcdContentId = contentId
    }

    override fun updateCmcdConfiguration(schemes: Collection<String>, metricsByScheme: Map<String, List<String>>, requests: List<QoeMetricsRequest>) {
        cmcdAllowedKeys = getCmcdAllowedKeys(schemes, cmcdSessionId, metricsByScheme)
        cmcdRules = getCmcdRules(requests)
    }

    override fun configureCmcdReportingWindows(requests: List<QoeMetricsRequest>) {
        cmcdRules = getCmcdRules(requests)
        cmcdLocated.clear()
        cmcdStartMs = android.os.SystemClock.elapsedRealtime()
    }

    override fun setCmcdLocated(configurationId: String, located: Boolean) {
        cmcdLocated[configurationId] = located
    }

    override fun setCmcdUseQueryParameters(useQueryParameters: Boolean) {
        cmcdApplicationSetting = useQueryParameters
    }

    override fun configureCmcdMediaPlayerEntry(
        entries: List<ClientDataReportingEntry>,
        clientDataReportingMode: String?,
        context: com.fivegmag.a5gmscommonlibrary.session.MediaPlayerEntryContext?
    ) {
        cmcdEntries = ServiceDescriptionSelection.effective(entries, serviceDescriptions, serviceDescriptionId, context)
        cmcdEventEntries = ServiceDescriptionSelection.activatable(entries, serviceDescriptions, serviceDescriptionId, context)
        serviceDescriptionActivation.reset()
        cmcdUrlMode = clientDataReportingMode
    }

    override fun setServiceDescriptions(descriptions: List<ServiceDescriptionSettings>) {
        serviceDescriptions = descriptions
    }

    override fun setMediaSettings(settings: List<MediaSettingSelection>) {
        mediaSettings = settings
        mediaSettingsSelector?.let { selector -> onPlayerThread { selector.select(settings) } }
    }

    // the content delivery protocols that the playback requests offer (see ContentDelivery); read when a request is made
    @Volatile private var deliveryProtocols: List<String>? = null

    override fun setDeliveryProtocols(protocols: List<String>?) {
        deliveryProtocols = protocols
    }

    // the records of the Media Session Handler that resolve a host name to the selected EAS instance (see RecordedDns); read when a connection is made
    @Volatile private var hostRecords: List<com.fivegmag.a5gmscommonlibrary.session.HostRecord>? = null
    private var httpClient: OkHttpClient? = null

    /** The connections that were made by the resolution of another playback are not reused: the host name may now resolve elsewhere */
    override fun setHostRecords(records: List<com.fivegmag.a5gmscommonlibrary.session.HostRecord>?) {
        if (records == hostRecords) return
        hostRecords = records
        httpClient?.connectionPool?.evictAll()
    }

    // the manifest of the media delivery session and where it is served now (see IExoPlayerAdapter.setManifestLocation); read when a request is made
    @Volatile private var manifestLocation: Pair<String, String?>? = null

    // the URL that the player was given to play: the manifest of the 5GMSd AS or the one that the Media Server in the MBSTF Client hosts, as the session started
    @Volatile private var attachedUrl: String? = null

    // every URL that the manifest had during this playback: the player may still aim at one that it was started with or that the service left
    private val manifestAliases = java.util.concurrent.CopyOnWriteArraySet<String>()

    override fun setManifestLocation(manifestUrl: String?, hostedManifestUrl: String?) {
        if (manifestUrl == null) manifestAliases.clear() else {
            manifestAliases.add(manifestUrl)
            hostedManifestUrl?.let { manifestAliases.add(it) }
        }
        manifestLocation = manifestUrl?.let { Pair(it, hostedManifestUrl) }
    }

    // a request for the manifest goes to where the manifest is served now; any other request is left alone
    private fun routeManifest(dataSpec: androidx.media3.datasource.DataSpec): androidx.media3.datasource.DataSpec {
        val (manifestUrl, hostedManifestUrl) = manifestLocation ?: return dataSpec
        val aimed = dataSpec.uri.toString()
        if (aimed != attachedUrl && !manifestAliases.contains(aimed)) return dataSpec
        val target = hostedManifestUrl ?: manifestUrl
        return if (target == aimed) dataSpec else dataSpec.withUri(android.net.Uri.parse(target))
    }

    // the DRM configuration and the authorization tokens of the application (see IExoPlayerAdapter.setDrmConfiguration); read by attach()
    @Volatile private var drmConfiguration: DrmConfiguration? = null
    @Volatile private var drmAuthorizationTokens: Map<String, String> = emptyMap()

    override fun setDrmConfiguration(configuration: DrmConfiguration?) {
        drmConfiguration = configuration
    }

    override fun setDrmAuthorizationTokens(tokens: Map<String, String>) {
        drmAuthorizationTokens = tokens.toMap()
    }

    // the MediaItem of a playback: the manifest, its type, and the DRM configuration of the application when there is one; the tokens are sent
    // with the license requests, and override a header of the configuration that has the same name
    private fun mediaItemOf(url: String, mimeType: String?): MediaItem {
        val builder = MediaItem.Builder().setUri(url)
        mimeType?.let { builder.setMimeType(it) }
        drmConfiguration?.let { drm ->
            val drmBuilder = MediaItem.DrmConfiguration.Builder(drm.schemeUuid)
                .setLicenseRequestHeaders(drm.licenseRequestHeaders + drmAuthorizationTokens)
                .setMultiSession(drm.multiSession)
            drm.licenseUri?.let { drmBuilder.setLicenseUri(it) }
            builder.setDrmConfiguration(drmBuilder.build())
        }
        return builder.build()
    }

    override fun setServiceDescriptionId(id: Long?) {
        serviceDescriptionId = id
        serviceOperationPoints.serviceDescriptionSelected(id)
    }

    override fun setCmcdReporting(keys: List<String>?, contentId: String?, useQueryParameters: Boolean?) {
        cmcdApplicationReporting = if (keys == null && contentId == null) null else ClientDataReportingEntry(keys = keys?.let { ArrayList(it) }, contentId = contentId)
        useQueryParameters?.let { cmcdApplicationSetting = it }
    }

    // the content identifier of the configuration, or else the one that the application (cmcdReporting) or a Media Player Entry declares (clause 10.5.1)
    private fun cmcdEffectiveContentId(): String? =
        cmcdContentId ?: cmcdApplicationReporting?.contentId ?: (cmcdEntries + cmcdEventEntries).firstNotNullOfOrNull { it.contentId }

    /** The entries that apply to a request now: those of the Media Player Entry and the settings, and those that an Event has activated */
    private fun cmcdCurrentEntries(): List<ClientDataReportingEntry> {
        val events = cmcdEventEntries
        return if (events.isEmpty()) cmcdEntries else ServiceDescriptionSelection.current(cmcdEntries, events, serviceDescriptionActivation.activeIds())
    }

    override fun getContentIdentifier(): String? = cmcdEffectiveContentId()

    // a key that the client metrics reporting configurations allow now (their classes, reporting windows and locations)
    private fun isCmcdKeyConfigured(key: String): Boolean {
        // the content identifier of an entry reaches the request only through the entries that cover it (CmcdMediaPlayerEntry.apply)
        if (key == "cid" && (cmcdContentId ?: cmcdApplicationReporting?.contentId) == null) return false
        return cmcdAllowedKeys.contains(key) &&
            isCmcdKeyInWindow(cmcdRules, key, android.os.SystemClock.elapsedRealtime() - cmcdStartMs) { cmcdLocated[it] == true }
    }


    override fun initialize(
        exoPlayerView: PlayerView,
        context: Context
    ) {
        val defaultUserAgent = Util.getUserAgent(context, "A5GMSMediaStreamHandler")
        val deviceName = android.os.Build.MODEL
        val osVersion = android.os.Build.VERSION.RELEASE
        val modifiedUserAgent =
            "${UserAgentTokens.FIVE_G_MS_MEDIA_STREAM_HANDLER} $defaultUserAgent (Android $osVersion; $deviceName)"
        // the HTTP stack is OkHttp, whose protocols the Media Player chooses by the content delivery protocols that it was asked for (ContentDelivery);
        // the time-outs are those of the default data source (8 seconds), redirects between http and https are followed as before
        val httpClient = OkHttpClient.Builder()
            .dns(RecordedDns(records = { hostRecords }))
            .connectTimeout(DefaultHttpDataSource.DEFAULT_CONNECT_TIMEOUT_MILLIS.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(DefaultHttpDataSource.DEFAULT_READ_TIMEOUT_MILLIS.toLong(), TimeUnit.MILLISECONDS)
            .followSslRedirects(true)
            .build()
        this.httpClient = httpClient
        val httpDataSourceFactory: HttpDataSource.Factory = OkHttpDataSource.Factory(ProtocolSelectingCallFactory(httpClient) { deliveryProtocols })
            .setUserAgent(modifiedUserAgent)

        // the downloads go through M4d like the playback does, but do not count in the throughput of the playback; every request cites the
        // media delivery session identifier (clause 10.1A)
        val downloadUpstream = ResolvingDataSource.Factory(httpDataSourceFactory, ResolvingDataSource.Resolver { dataSpec ->
            withSessionIdentifierOnDownload(dataSpec, cmcdSessionId)
        })
        downloads?.release()
        downloadWorker?.shutdownNow()
        downloadScheduler?.shutdownNow()
        val handler = android.os.Handler(android.os.Looper.myLooper() ?: android.os.Looper.getMainLooper())
        callbackHandler = handler
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "5gms-download").also { thread -> thread.isDaemon = true } }
        val scheduler = java.util.concurrent.ScheduledThreadPoolExecutor(1) { Thread(it, "5gms-download-timer").also { thread -> thread.isDaemon = true } }
        downloadWorker = worker
        downloadScheduler = scheduler
        val downloadStore = MediaDownloads(
            java.io.File(context.filesDir, DOWNLOADS_DIRECTORY), DashDownloadEngine(downloadUpstream), scheduler, worker,
            { handler.post(it) }, downloadListener
        )
        downloads = downloadStore

        // transferListenerRef is captured by the factory lambda and set after playerListener is created.
        // DataSources are created lazily when media loads, so the listener is guaranteed to be set by then.
        var transferListenerRef: ExoPlayerListener? = null
        val listenedDataSourceFactory =
            DataSource.Factory {
                val dataSource = httpDataSourceFactory.createDataSource()
                transferListenerRef?.let { dataSource.addTransferListener(it) }
                dataSource
            }
        // the Media Player Entry restricts the CMCD data per request (clause 10.5.1): it is reduced here, where the request is known
        val dataSourceFactory = ResolvingDataSource.Factory(listenedDataSourceFactory, ResolvingDataSource.Resolver { dataSpec -> resolveMediaRequest(dataSpec) })

        val cmcdConfigurationFactory = object : CmcdConfiguration.Factory {
            override fun createCmcdConfiguration(mediaItem: MediaItem): CmcdConfiguration {
                val cmcdConfig = object : CmcdConfiguration.RequestConfig {
                    // the keys that the player produces: those of the configurations and those that a Media Player Entry names (ot too, to tell the
                    // object types apart); the entries are applied to each request in the data source above
                    override fun isKeyAllowed(key: String): Boolean {
                        if (isCmcdKeyConfigured(key)) return true
                        // the keys of the descriptions that an Event can activate are produced too, so that a request has them once it is activated
                        val possible = cmcdEntries + cmcdEventEntries
                        return key in CmcdMediaPlayerEntry.keysOf(possible) || key in cmcdApplicationReporting?.keys.orEmpty() ||
                            (key == "ot" && CmcdMediaPlayerEntry.needsObjectType(possible))
                    }

                    override fun getRequestedMaximumThroughputKbps(throughputKbps: Int): Int {
                        return 5 * throughputKbps
                    }
                }

                // the media delivery session identifier is the CMCD sid (clause 10.5.1); the Media Session Handler gives it before playback
                val sessionId = cmcdSessionId ?: UUID.randomUUID().toString()
                val mode = getCmcdMode(getCmcdUsesQueryParameters(cmcdUrlMode, cmcdApplicationSetting, cmcdEntries))

                return CmcdConfiguration(sessionId, cmcdEffectiveContentId(), cmcdConfig, mode)
            }
        }

        // the throughput that the adaptive bit rate logic computes (the status information averageThroughput) is the estimate of the bandwidth meter
        // of the player, which the transfers of the player feed: the status reads the meter that the player is given, the one it has by default
        bandwidthMeter = DefaultBandwidthMeter.getSingletonInstance(context)

        // the media source factory records the AdaptationSet of each media request (the filter adaptationSets of the client data reporting)
        playerInstance = ExoPlayer.Builder(context)
            .setBandwidthMeter(bandwidthMeter)
            .setLoadControl(mediaLoadHold)
            .setMediaSourceFactory(
                RecordingMediaSourceFactory(
                    context, DownloadedContentDataSource.Factory(downloadStore, dataSourceFactory), adaptationSetOfRequests,
                    ServiceDescriptionManifestParser { serviceOperationPoints.manifestLoaded(it) }
                )
                    .setCmcdConfigurationFactory(cmcdConfigurationFactory)
            )
            .build()

        playerInstance.addAnalyticsListener(EventLogger())
        notifier = MediaPlayerNotifier(playerInstance, { cmcdSessionId }) { notification -> notificationListeners.forEach { it.onNotification(notification) } }
            .also { playerInstance.addListener(it) }
        mediaNotifier = MediaPlayerMediaNotifier(playerInstance, { cmcdSessionId }, handler = handler) { notification -> notificationListeners.forEach { it.onNotification(notification) } }
            .also { playerInstance.addListener(it) }
        serviceDescriptionMonitor?.release()
        serviceDescriptionMonitor = ServiceDescriptionMonitor(
            playerInstance, { serviceOperationPoints.points().getOrNull(serviceOperationPoints.operative()) }, { cmcdSessionId }, handler
        ) { notification -> notificationListeners.forEach { it.onNotification(notification) } }
            .also { playerInstance.addListener(it) }
        // no Adaptation Set that the platform can play: the error of attach() (clause 13.2.3.3), the capability discovery by the playback initialization
        playableAdaptationSets = PlayableAdaptationSets {
            notifier?.notify(MediaPlayerNotificationEvents.PLAYBACK_ERROR, MediaPlayerErrorReasons.ERROR_UNSUPPORTED_PROFILE)
            playerInstance.stop()
        }.also { playerInstance.addListener(it) }
        mediaSettingsSelector = MediaSettingsSelector(playerInstance).also {
            playerInstance.addListener(it)
            if (mediaSettings.isNotEmpty()) it.select(mediaSettings)
        }
        playerInstance.addListener(serviceDescriptionEventListener())
        playerInstance.addAnalyticsListener(transportConnections)
        playerInstance.addAnalyticsListener(mediaBufferLengths)
        this.context = context
        playerView = exoPlayerView
        playerView.player = playerInstance
        mediaPlayerState = MediaPlayerStates.INITIALIZED
        playerListener =
            ExoPlayerListener(playerInstance, playerView, eventBus)
        playerInstance.addAnalyticsListener(playerListener)
        transferListenerRef = playerListener
    }

    // clause 13.2.3.2: the methods cite the media delivery session identifier; this instance serves the one that it was given (the CMCD sid)
    private fun requireSession(mediaDeliverySessionId: String?) {
        require(mediaDeliverySessionId == null || mediaDeliverySessionId == cmcdSessionId) {
            "the media delivery session $mediaDeliverySessionId is not the one of this Media Player"
        }
    }

    // a media request as it goes to M4d: restricted by the Media Player Entry, citing the session (clause 10.1A); CMCD_DATA_GENERATED when it carries CMCD data
    internal fun resolveMediaRequest(requested: androidx.media3.datasource.DataSpec): androidx.media3.datasource.DataSpec {
        val dataSpec = routeManifest(requested)
        val resolved = withSessionIdentifierHeader(
            CmcdMediaPlayerEntry.resolve(
                dataSpec, cmcdCurrentEntries(), { isCmcdKeyConfigured(it) }, cmcdApplicationReporting, cmcdContentId, adaptationSetOfRequests.idOf(dataSpec.uri.toString()),
                cmcdEventEntries.isNotEmpty()
            ),
            cmcdSessionId, getCmcdUsesQueryParameters(cmcdUrlMode, cmcdApplicationSetting, cmcdEntries)
        )
        if (carriesCmcdData(resolved)) onPlayerThread { notifier?.notify(MediaPlayerNotificationEvents.CMCD_DATA_GENERATED) }
        return resolved
    }

    // The playback position on the time of the period (see ServiceDescriptionActivation.periodPositionMs): the window of a live presentation slides
    private fun periodPositionMs(): Long {
        val timeline = playerInstance.currentTimeline
        if (timeline.isEmpty) return playerInstance.currentPosition
        val window = timeline.getWindow(playerInstance.currentMediaItemIndex, androidx.media3.common.Timeline.Window())
        return ServiceDescriptionActivation.periodPositionMs(playerInstance.currentPosition, window.positionInFirstPeriodMs)
    }

    // clause K.6 of ISO/IEC 23009-1:2026: Media3 hands the Events of the scheme to the player listener at their presentation time
    private fun serviceDescriptionEventListener() = object : androidx.media3.common.Player.Listener {
        private val handler = android.os.Handler(playerInstance.applicationLooper)
        private val expiry = object : Runnable {
            override fun run() {
                val position = periodPositionMs()
                val before = serviceDescriptionActivation.activeIds()
                if (serviceDescriptionActivation.expire(position)) {
                    Log.d(SERVICE_DESCRIPTION_TAG, "activation ended at $position ms")
                    Log.d(ENTRY_TAG, "activation ended at period position $position ms: ${before - serviceDescriptionActivation.activeIds()}, active now ${serviceDescriptionActivation.activeIds()}")
                }
                if (serviceDescriptionActivation.hasEnd()) handler.postDelayed(this, 500)
            }
        }

        override fun onMetadata(metadata: androidx.media3.common.Metadata) {
            for (i in 0 until metadata.length()) {
                val message = metadata.get(i) as? androidx.media3.extractor.metadata.emsg.EventMessage ?: continue
                Log.d(ENTRY_TAG, "onMetadata: scheme ${message.schemeIdUri}, value '${message.value}', id ${message.id}, presentation time ${metadata.presentationTimeUs} us, duration ${message.durationMs} ms")
                val id = ServiceDescriptionActivation.descriptionIdOf(message) ?: continue
                val position = periodPositionMs()
                val activated = serviceDescriptionActivation.onEvent(message.id, id, position, message.durationMs)
                Log.d(SERVICE_DESCRIPTION_TAG, "event ${message.id} at $position ms: description $id " + if (activated) "activated for ${message.durationMs} ms" else "ignored, the event id is known")
                if (activated) Log.d(ENTRY_TAG, "activation of description $id started at period position $position ms for ${message.durationMs} ms, active ${serviceDescriptionActivation.activeIds()}")
                if (activated && serviceDescriptionActivation.hasEnd()) {
                    handler.removeCallbacks(expiry)
                    handler.postDelayed(expiry, 500)
                }
            }
        }

        // the player has one renderer for metadata: it must select the EventStream of the scheme, not the first one
        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            Log.d(ENTRY_TAG, "tracks changed, metadata groups: " + tracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_METADATA }.map { group ->
                (0 until group.length).map { "id ${group.getTrackFormat(it).id}, selected ${group.isTrackSelected(it)}, supported ${group.isTrackSupported(it)}" }
            })
            if (cmcdEventEntries.isEmpty()) return
            ServiceDescriptionActivation.trackOverride(tracks)?.let {
                Log.d(SERVICE_DESCRIPTION_TAG, "selecting the metadata track of the service description EventStream")
                playerInstance.trackSelectionParameters = playerInstance.trackSelectionParameters.buildUpon().setOverrideForType(it).build()
            }
        }
    }

    // clause 13.2.3.3: the Media Player requests the MPD (the player reads it when it is prepared) and is READY; the media is not loaded before a method that
    // initiates the streaming releases the hold of the load control
    override fun attach(url: String, contentType: String, mediaDeliverySessionId: String?) {
        requireSession(mediaDeliverySessionId)
        attachSource(url, contentType, requestMpd = true)
    }

    private fun attachSource(url: String, contentType: String, requestMpd: Boolean) {
        attachedUrl = url
        // Reset listener state for new presentation
        playerListener.newPlaybackSession()
        transportConnections.clear()
        mediaBufferLengths.clear()
        serviceOperationPoints.clear()
        mediaNotifier?.mediaReset()
        playableAdaptationSets?.mediaReset()
        serviceDescriptionMonitor?.mediaReset()

        val mediaItem = mediaItemOf(
            url,
            when (contentType) {
                ContentTypes.DASH -> MimeTypes.APPLICATION_MPD
                ContentTypes.HLS -> MimeTypes.APPLICATION_M3U8
                else -> null
            }
        )

        if (requestMpd) {
            // the previous playback may have left the player told to play: READY is not playing
            playerInstance.playWhenReady = false
            mediaLoadHold.hold()
        }
        playerInstance.setMediaItem(mediaItem)
        activeMediaItem = mediaItem
        activeManifestUrl = url
        notifier?.mediaReset()
        if (requestMpd) playerInstance.prepare()
        mediaPlayerState = MediaPlayerStates.READY
    }

    override fun hasActiveMediaItem() : Boolean {
        return activeMediaItem != null
    }

    override fun getCurrentManifestUri(): String {
        return activeManifestUrl
    }

    override fun getCurrentManifestUrl(): String {
        return playerInstance.currentMediaItem?.localConfiguration?.uri.toString()
    }

    override fun preload(mediaDeliverySessionId: String?, urlOrMPD: String?) {
        requireSession(mediaDeliverySessionId)
        attachIfInitialized(urlOrMPD)
        mediaLoadHold.release()
        playerInstance.prepare()
        mediaPlayerState = MediaPlayerStates.PRELOADED
    }

    override fun play(mediaDeliverySessionId: String?, urlOrMPD: String?) {
        requireSession(mediaDeliverySessionId)
        attachIfInitialized(urlOrMPD)
        mediaLoadHold.release()
        prepareIfNotStreaming()
        playerInstance.play()
        mediaPlayerState = MediaPlayerStates.PLAYING
    }

    // clauses 13.2.3.4, 13.2.3.5 and 13.2.3.7: in the state INITIALIZED the method invokes attach() with the value of the urlOrMPD input parameter
    private fun attachIfInitialized(urlOrMPD: String?) {
        if (urlOrMPD != null && mediaPlayerState == MediaPlayerStates.INITIALIZED) attach(urlOrMPD, ContentTypes.DASH)
    }

    // the player streams once it is prepared: after attach() alone (READY) the method that begins the playback has the streaming begin (clauses 13.2.3.5 and
    // 13.2.3.7 allow READY); a player that is prepared already, or has no media, is left alone
    private fun prepareIfNotStreaming() {
        if (playerInstance.playbackState == Player.STATE_IDLE && playerInstance.mediaItemCount > 0) playerInstance.prepare()
    }

    override fun pause(mediaDeliverySessionId: String?) {
        requireSession(mediaDeliverySessionId)
        playerInstance.pause()
        mediaPlayerState = MediaPlayerStates.PAUSED
    }

    /**
     * Implementation choice, texts conflicting, see CR-042 (open item O-19): clause 13.2.3.7 names the error ERROR_MEDIA_TIME_NOT_ACCESSIBLE, which
     * table 13.2.5-2 does not have; the table, which the clause cites for the errors, is followed.
     * TS 26.512 V19.3.0 clause 13.2.3.7: a mediaTime (milliseconds) that is not accessible gives PLAYBACK_ERROR with ERROR_INACCESSIBLE_MEDIA_TIME
     * (table 13.2.5-2; the text of the method calls the error ERROR_MEDIA_TIME_NOT_ACCESSIBLE and refers to clause 13.2.5) and nothing else is done;
     * otherwise the earliest media time is the mediaTime and playback goes on from there
     */
    override fun seek(time: Long, mediaDeliverySessionId: String?, urlOrMPD: String?) {
        requireSession(mediaDeliverySessionId)
        attachIfInitialized(urlOrMPD)
        if (!isMediaTimeAccessible(time)) {
            notifier?.notify(MediaPlayerNotificationEvents.PLAYBACK_ERROR, MediaPlayerErrorReasons.ERROR_INACCESSIBLE_MEDIA_TIME)
            return
        }
        mediaLoadHold.release()
        playerInstance.seekTo(time)
        prepareIfNotStreaming()
        playerInstance.play()
        mediaPlayerState = MediaPlayerStates.PLAYING
    }

    // the media time is accessible within the window of the presentation; before the timeline is known any time is
    private fun isMediaTimeAccessible(time: Long): Boolean {
        if (time < 0) return false
        val timeline = playerInstance.currentTimeline
        if (timeline.isEmpty) return true
        val duration = timeline.getWindow(playerInstance.currentMediaItemIndex, androidx.media3.common.Timeline.Window()).durationMs
        return duration == C.TIME_UNSET || time <= duration
    }

    // Clause 13.2.3.7A: the pre-condition is INITIALIZED or READY; in INITIALIZED attach() is invoked internally with the URL; the state is DOWNLOADING
    // from here to the end of the download, when the listener moves it to IDLE
    override fun downloadAndStore(
        url: String, serviceComponents: List<String>, background: Boolean, deadline: java.time.Instant?, expiry: java.time.Instant?, mediaDeliverySessionId: String?
    ): String {
        requireSession(mediaDeliverySessionId)
        val before = mediaPlayerState
        check(before == MediaPlayerStates.INITIALIZED || before == MediaPlayerStates.READY) {
            "downloadAndStore() needs the Media Player in the state INITIALIZED or READY, it is $before"
        }
        val store = checkNotNull(downloads) { "the Media Player is not initialized" }
        val request = DownloadRequest(url, serviceComponents, background, deadline, expiry)
        if (before == MediaPlayerStates.INITIALIZED) attachSource(url, ContentTypes.DASH, requestMpd = false)
        mediaPlayerState = MediaPlayerStates.DOWNLOADING
        try {
            return store.start(request, cmcdSessionId)
        } catch (e: RuntimeException) {
            mediaPlayerState = before
            throw e
        }
    }

    override fun addNotificationListener(listener: MediaPlayerNotificationListener) {
        notificationListeners.addIfAbsent(listener)
    }

    override fun removeNotificationListener(listener: MediaPlayerNotificationListener) {
        notificationListeners.remove(listener)
    }

    override fun notifyMetricEvent(event: String, metricIdentifier: String?) {
        notifier?.notify(event, metricIdentifier = metricIdentifier)
    }

    override fun getMediaPlayerState(): String = mediaPlayerState

    override fun getMediaDeliverySessionId(): String? = cmcdSessionId

    override fun stop() {
        playerInstance.stop()
    }

    // clause 13.2.3.8: playback ends, its requests and the current MPD are removed, what this instance downloaded and stored is discarded, and the Media Player
    // is INITIALIZED again
    override fun reset(mediaDeliverySessionId: String?, discardStoredMedia: Boolean) {
        requireSession(mediaDeliverySessionId)
        downloads?.cancelActive()
        if (discardStoredMedia) downloads?.discardOwn()
        transportConnections.clear()
        mediaBufferLengths.clear()
        serviceOperationPoints.clear()
        mediaNotifier?.mediaReset()
        playableAdaptationSets?.mediaReset()
        serviceDescriptionMonitor?.mediaReset()
        playerInstance.stop()
        playerInstance.clearMediaItems()
        mediaLoadHold.release()
        activeMediaItem = null
        notifier?.mediaReset()
        mediaPlayerState = MediaPlayerStates.INITIALIZED
    }

    override fun destroy(mediaDeliverySessionId: String?) {
        requireSession(mediaDeliverySessionId)
        serviceDescriptionMonitor?.release()
        downloads?.release()
        downloadWorker?.shutdownNow()
        downloadScheduler?.shutdownNow()
        playerInstance.release()
        mediaPlayerState = MediaPlayerStates.IDLE
    }

    override fun getPlayerInstance(): ExoPlayer {
        return playerInstance
    }

    override fun getPlaybackState(): Int {
        return playerInstance.playbackState
    }

    override fun getCurrentPosition(): Long {
        return playerInstance.currentPosition
    }

    override fun getBufferLength(): Long {
        return playerInstance.totalBufferedDuration
    }
    override fun getAverageThroughput(): Long {
        return bandwidthMeter.bitrateEstimate
    }

    private fun getLiveLatency(): Long {
        return playerInstance.currentLiveOffset
    }

    override fun getCurrentPeriodId(): String {
        try {
            val manifest = playerInstance.currentManifest
            if (manifest is DashManifest) {
                val periodId = manifest.getPeriod(playerInstance.currentPeriodIndex).id
                if (periodId != null) {
                    return periodId
                }
            }
        } catch (e: Exception) {
            // Manifest not loaded yet or period index out of bounds
            return ""
        }
        return ""
    }

    private var pathMetricsProvider: (() -> List<List<String>>)? = null

    override fun setPathMetricsProvider(provider: (() -> List<List<String>>)?) {
        pathMetricsProvider = provider
    }

    // TS 26.512 V19.3.0 table 13.2.6-1: state is one of table 13.2.2-1, averageThroughput is in bit/s, bufferLength, liveLatency and mediaTime are floats in seconds,
    // playbackRate is 1.0 for normal speed
    override fun getStatusInformation(status: String): Any? = getStatusInformation(status, null)

    // mediaType: the parameter of mediaSetting and availableMediaOptions (video, audio, subtitle, all); null or all: every media type
    override fun getStatusInformation(status: String, mediaType: String?): Any? {
        when (status) {
            StatusInformation.MEDIA_SETTING -> return MediaTypes.settings(playerInstance.currentTracks).filter { mediaType == null || mediaType == MediaPlayerMediaTypes.ALL || it.mediaType == mediaType }
            StatusInformation.AVAILABLE_MEDIA_OPTIONS -> return MediaTypes.available(playerInstance.currentTracks)
                .filterKeys { mediaType == null || mediaType == MediaPlayerMediaTypes.ALL || it == mediaType }.values.flatten()
            StatusInformation.AVAILABLE_SERVICE_DESCRIPTIONS -> return availableServiceDescriptions()
            StatusInformation.STATE -> return getMediaPlayerState()
            StatusInformation.AVERAGE_THROUGHPUT -> return getAverageThroughput()
            StatusInformation.BUFFER_LENGTH -> return getBufferLengthInSeconds(mediaType)
            StatusInformation.LIVE_LATENCY -> return getLiveLatencyInSeconds()
            StatusInformation.MEDIA_TIME -> return playerInstance.currentPosition / 1000.0
            StatusInformation.PLAYBACK_RATE -> return playerInstance.playbackParameters.speed.toDouble()
            StatusInformation.TRANSPORT_CONNECTION_STATUSES -> return transportConnections.statuses()
            StatusInformation.SERVICE_OPERATION_POINTS -> return serviceOperationPoints.points()
            StatusInformation.OPERATIVE_SERVICE_OPERATION_POINT -> return serviceOperationPoints.operative()
            // implementation choice, text silent: no metrics collecting scheme configured, no data blobs
            StatusInformation.PATH_METRICS -> return pathMetricsProvider?.invoke() ?: emptyList<List<String>>()
            else -> {
                return null
            }
        }
    }

    // the service descriptions that the application can select with serviceDescriptionId: those of the manifest and those that the settings define
    private fun availableServiceDescriptions(): List<AvailableServiceDescription> {
        val declared = serviceOperationPoints.points().associateBy { it.externalIdentifier.toLong() }
        return (serviceOperationPoints.declaredIds() + serviceDescriptions.map { it.id }).distinct().map { AvailableServiceDescription(it, declared[it]) }
    }

    // Without a media type the minimum of the buffer lengths of the media types (what Media3 buffers); NaN if the presentation has no adaptation sets (no
    // tracks). With one: its own buffer length, NaN for a value that is not one of video, audio and subtitle (all is not a media type of this status) and for
    // a media type that the presentation does not contain (table 13.2.6-1)
    private fun getBufferLengthInSeconds(mediaType: String? = null): Double {
        val tracks = playerInstance.currentTracks
        if (tracks.isEmpty) return Double.NaN
        if (mediaType == null) return getBufferLength() / 1000.0
        if (mediaType !in MediaTypes.ORDER || tracks.groups.none { MediaTypes.of(it.type) == mediaType }) return Double.NaN
        return mediaBufferLengths.lengthMs(mediaType, MediaTypes.played(tracks), getBufferLength()) / 1000.0
    }

    // null while the player has no latency measurement (it is not playing a live stream). Implementation choice, text silent, see CR-042 (open item
    // O-36): table 13.2.6-1 gives no value for a stream that is not live; no value is made up (not NaN, not the raw unset value of Media3)
    private fun getLiveLatencyInSeconds(): Double? {
        val latency = getLiveLatency()
        return if (latency == C.TIME_UNSET) null else latency / 1000.0
    }

    override fun getPlayerState(): String {
        val state: String?
        if (playerInstance.isPlaying) {
            state = PlayerStates.PLAYING
        } else if (playerInstance.playbackState == Player.STATE_READY && !playerInstance.playWhenReady) {
            state = PlayerStates.PAUSED
        } else {
            state = mapStateToConstant(playerInstance.playbackState)
        }

        return state
    }

    override fun getVideoWidth(): Int {
        // Return displayed video width (rendered size), not encoded resolution
        return playerView.width
    }

    override fun getVideoHeight(): Int {
        // Return displayed video height (rendered size), not encoded resolution
        return playerView.height
    }

    override fun getScreenWidth(): Int {
        return context.resources.displayMetrics.widthPixels
    }

    override fun getScreenHeight(): Int {
        return context.resources.displayMetrics.heightPixels
    }

    override fun getPixelDensityX(): Float {
        return context.resources.displayMetrics.xdpi
    }

    override fun getPixelDensityY(): Float {
        return context.resources.displayMetrics.ydpi
    }

    override fun getDisplayRefreshRate(): Float {
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as? android.hardware.display.DisplayManager
        return displayManager?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate ?: 0f
    }

    override fun addDisplayChangedListener(listener: () -> Unit): () -> Unit {
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as? android.hardware.display.DisplayManager ?: return {}
        val displayListener = object : android.hardware.display.DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == android.view.Display.DEFAULT_DISPLAY) listener()
            }
        }
        displayManager.registerDisplayListener(displayListener, android.os.Handler(android.os.Looper.getMainLooper()))
        return { displayManager.unregisterDisplayListener(displayListener) }
    }
}