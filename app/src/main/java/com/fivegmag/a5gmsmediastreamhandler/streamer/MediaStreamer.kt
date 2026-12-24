package com.fivegmag.a5gmsmediastreamhandler.streamer

import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents
import com.fivegmag.a5gmscommonlibrary.helpers.UserAgentTokens
import com.fivegmag.a5gmscommonlibrary.session.StreamingRequest
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.MediaPlayerNotification
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.MediaPlayerNotificationListener
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.ProtocolSelectingCallFactory
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.TransportConnectionStatus
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.TransportConnections
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** The states of the uplink media streaming session of the Media Streamer */
enum class MediaStreamerState {
    /** No session */
    IDLE,

    /** The Media Streamer Entry is being requested from the 5GMSu AS */
    ESTABLISHING,

    /** The 5GMSu AS gave the Media Streamer Entry: the uplink media streaming session is established at reference point M4u */
    ESTABLISHED,

    /** The session could not be established; the notification STREAMING_ERROR told why */
    ERRORED
}

/**
 * The notification events of the Media Streamer at reference points M7u and M11u. TS 26.512 V19.3.0 names one of them: changes to the status of the
 * reference point M4u transport connections (clause 5.9.2), for which the event of the Media Player is used (TRANSPORT_CONNECTION_STATUS_CHANGED,
 * table 13.2.5-1, with the status information of table 13.2.6-3). The others are an implementation choice: the text defines no M7u API ("Additional
 * details of procedures at this reference point are for further study"), and the Media Streamer needs to tell its session ended in an error.
 */
object MediaStreamerNotificationEvents {
    const val TRANSPORT_CONNECTION_STATUS_CHANGED = MediaPlayerNotificationEvents.TRANSPORT_CONNECTION_STATUS_CHANGED
    const val STREAMING_ERROR = "STREAMING_ERROR"
}

/**
 * The error reasons of STREAMING_ERROR. Implementation choice, text silent: the names follow those of table 13.2.5-2 of TS 26.512 V19.3.0 for the Media
 * Player (the Media Entry Point resource not located, not valid, a profile not supported).
 */
object MediaStreamerErrorReasons {
    /** The 5GMSu AS has no Media Streamer Entry at the URL (404 or 410) */
    const val ERROR_MEDIA_STREAMER_ENTRY_NOT_FOUND = "ERROR_MEDIA_STREAMER_ENTRY_NOT_FOUND"

    /** None of the Media Streamer Entries is one that the Media Streamer can use (its protocol, content type or profiles are not handled) */
    const val ERROR_UNSUPPORTED_MEDIA_STREAMER_ENTRY = "ERROR_UNSUPPORTED_MEDIA_STREAMER_ENTRY"

    /** The URL of the Media Streamer Entry is not valid */
    const val ERROR_INVALID_MEDIA_STREAMER_ENTRY = "ERROR_INVALID_MEDIA_STREAMER_ENTRY"

    /** The transfer at reference point M4u failed: no connection, or an answer that is neither 200 nor "not found" */
    const val ERROR_M4U_TRANSFER = "ERROR_M4U_TRANSFER"
}

/** The Media Streamer Entry resource that the 5GMSu AS answered with (clause 5.6.1 of TS 26.512 V19.3.0) */
class MediaStreamerEntryResource(val url: String, val contentType: String?, val body: ByteArray)

/**
 * The Media Streamer of the 5GMSu Client (TS 26.501 V19.4.0 clause 4.3.1: "A function on the UE that communicates with the 5GMSu AS in order to perform
 * real-time or non-real-time uplink streaming of media content"): the Media Stream Handler of uplink media streaming, next to the Media Player of
 * downlink streaming. The Media Session Handler triggers it with a [StreamingRequest] (the message TRIGGER_STREAMING, TS 26.512 V19.3.0 clause 5.1) after
 * it has set up the media delivery session; the Media Streamer then establishes the uplink media streaming session at reference point M4u
 * (clause 5.6.1): it selects the Media Streamer Entry that it can use and sends an HTTP GET for it to the 5GMSu AS, which answers 200 (OK) with the
 * Media Streamer Entry resource. Every request cites the media delivery session identifier in the CMCD-Session header (clause 10.1A, clause 6.2.3.6)
 * and identifies the Media Stream Handler in the User-Agent (clause 6.2.3.2.1). The changes of the status of the M4u transport connection are
 * notified to the listeners (the 5GMSu-Aware Application at M7u, the Media Session Handler at M11u, clause 5.9.2).
 *
 * The requests are made by [executor]; the listeners are called on its thread.
 */
@OptIn(UnstableApi::class)
class MediaStreamer(
    client: OkHttpClient = OkHttpClient(),
    /** What the Media Streamer can use at reference point M4u: it chooses the Media Streamer Entry by it */
    @Volatile var capabilities: StreamerCapabilities = StreamerCapabilities(),
    private val executor: Executor = Executors.newSingleThreadExecutor { Thread(it, "5gms-media-streamer").also { thread -> thread.isDaemon = true } },
    /** The vendor-specific comment of the User-Agent (clause 6.2.3.2.1: "may additionally supply a comment element"); null: none */
    userAgentComment: String? = null
) {
    private val listeners = CopyOnWriteArrayList<MediaPlayerNotificationListener>()
    private val userAgent = UserAgentTokens.FIVE_G_MS_MEDIA_STREAM_HANDLER + (userAgentComment?.let { " ($it)" } ?: "")

    // the session that the Media Streamer is serving; an outcome of a request that was made for an earlier one is dropped
    @Volatile private var generation = 0

    @Volatile var state: MediaStreamerState = MediaStreamerState.IDLE
        private set

    /** The media delivery session that the Media Streamer is serving (assigned by the Media Session Handler, TS 26.501 V19.4.0 clause 4.1.3); null if none */
    @Volatile var mediaDeliverySessionIdentifier: String? = null
        private set

    /** The Media Streamer Entry resource that the 5GMSu AS answered with; null until the session is established */
    @Volatile var entryResource: MediaStreamerEntryResource? = null
        private set

    // the content delivery protocols that the 3GPP Service URL suggested for this session (clause 5.9.2)
    @Volatile private var deliveryProtocols: List<String>? = null

    private val connections = TransportConnections { status -> notify(MediaStreamerNotificationEvents.TRANSPORT_CONNECTION_STATUS_CHANGED, transportConnectionStatus = status) }

    // the transport connections are the Media Streamer's own (a pool of its own), so that releasing them leaves those of the application alone
    private val transport: OkHttpClient = client.newBuilder().connectionPool(ConnectionPool()).addInterceptor { chain ->
        // every request to the 5GMSu AS cites the media delivery session and identifies the Media Stream Handler
        val builder = chain.request().newBuilder().header("User-Agent", userAgent)
        mediaDeliverySessionIdentifier?.let { builder.header("CMCD-Session", "sid=\"$it\"") }
        chain.proceed(builder.build())
    }.build()

    private val http: Call.Factory = ProtocolSelectingCallFactory(transport) { deliveryProtocols }

    // the request of the Media Streamer Entry that is on its way
    @Volatile private var inFlight: Call? = null

    /** Subscribes to the notifications of the Media Streamer (reference points M7u and M11u) */
    fun addNotificationListener(listener: MediaPlayerNotificationListener) {
        listeners.addIfAbsent(listener)
    }

    fun removeNotificationListener(listener: MediaPlayerNotificationListener) {
        listeners.remove(listener)
    }

    /**
     * The Media Session Handler triggers uplink media streaming (clause 5.1): the Media Streamer selects the Media Streamer Entry that it can use from
     * the request and establishes the uplink media streaming session with the 5GMSu AS at reference point M4u (clause 5.6.1). A session that the
     * Media Streamer still serves is replaced.
     */
    fun handleStreamingRequest(request: StreamingRequest) {
        val mine = synchronized(this) {
            generation += 1
            connections.clear()
            entryResource = null
            mediaDeliverySessionIdentifier = request.mediaDeliverySessionIdentifier
            deliveryProtocols = request.deliveryProtocols?.toList()
            generation
        }
        val entry = MediaStreamerEntries.select(request.entryPoints, capabilities)
        if (entry == null) {
            fail(mine, MediaStreamerErrorReasons.ERROR_UNSUPPORTED_MEDIA_STREAMER_ENTRY)
            return
        }
        state = MediaStreamerState.ESTABLISHING
        executor.execute { establish(mine, entry.locator) }
    }

    // clause 5.6.1: "The Media Streamer shall send an HTTP GET message to the 5GMSu AS including the URL of the Media Streamer Entry resource. On success,
    // the 5GMSu AS shall respond with a 200 (OK) message that includes the requested Media Streamer Entry resource."
    private fun establish(mine: Int, url: String) {
        val request = try {
            Request.Builder().url(url).get().build()
        } catch (e: IllegalArgumentException) {
            fail(mine, MediaStreamerErrorReasons.ERROR_INVALID_MEDIA_STREAMER_ENTRY)
            return
        }
        try {
            val call = http.newCall(request)
            inFlight = call
            call.execute().use { response ->
                // an answer of any kind means that the connection to the 5GMSu AS is established
                if (mine != generation) return
                when (response.code) {
                    200 -> {
                        val resource = MediaStreamerEntryResource(url, response.header("Content-Type"), response.body?.bytes() ?: ByteArray(0))
                        synchronized(this) {
                            if (mine != generation) return
                            entryResource = resource
                            state = MediaStreamerState.ESTABLISHED
                        }
                        connections.requestStarted(response.request.url.toString(), null)
                    }
                    404, 410 -> fail(mine, MediaStreamerErrorReasons.ERROR_MEDIA_STREAMER_ENTRY_NOT_FOUND)
                    else -> fail(mine, MediaStreamerErrorReasons.ERROR_M4U_TRANSFER)
                }
            }
        } catch (e: IOException) {
            fail(mine, MediaStreamerErrorReasons.ERROR_M4U_TRANSFER)
        }
    }

    private fun fail(mine: Int, reason: String) {
        synchronized(this) {
            if (mine != generation) return
            state = MediaStreamerState.ERRORED
        }
        notify(MediaStreamerNotificationEvents.STREAMING_ERROR, reason)
    }

    /**
     * Ends the session that the Media Streamer serves, when the application sends its Stop command or the Media Session Handler ends the media delivery
     * session (TS 26.501 V19.4.0 clause 6.4, steps 3 and 4: the client stops, and the uplink transport session is released): the request that is on its
     * way is cancelled, the transport connections are closed and each is reported with no active path (TRANSPORT_CONNECTION_STATUS_CHANGED, clause 5.9.2
     * of TS 26.512 V19.3.0; implementation choice, text silent on the release: numberOfActivePaths is 0). A stop for another media delivery session
     * than the one served (or for none) is not for this Media Streamer.
     */
    fun stop(mediaDeliverySessionIdentifier: String? = null) {
        val ended: String
        val released: List<TransportConnectionStatus>
        synchronized(this) {
            ended = this.mediaDeliverySessionIdentifier ?: return
            if (mediaDeliverySessionIdentifier != null && mediaDeliverySessionIdentifier != ended) return
            generation += 1
            inFlight?.cancel()
            inFlight = null
            released = connections.statuses()
            connections.clear()
            entryResource = null
            state = MediaStreamerState.IDLE
            this.mediaDeliverySessionIdentifier = null
        }
        transport.connectionPool.evictAll()
        released.forEach { notify(MediaStreamerNotificationEvents.TRANSPORT_CONNECTION_STATUS_CHANGED, transportConnectionStatus = it.copy(numberOfActivePaths = 0), sessionId = ended) }
    }

    private fun notify(
        event: String,
        errorReason: String? = null,
        transportConnectionStatus: TransportConnectionStatus? = null,
        sessionId: String? = mediaDeliverySessionIdentifier
    ) {
        val notification = MediaPlayerNotification(event, sessionId, errorReason, transportConnectionStatus)
        listeners.forEach { it.onNotification(notification) }
    }
}
