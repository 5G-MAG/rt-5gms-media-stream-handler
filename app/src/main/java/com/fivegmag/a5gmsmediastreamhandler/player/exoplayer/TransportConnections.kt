package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import com.fivegmag.a5gmscommonlibrary.helpers.TransportProtocols

/** The status information of a transport connection of reference point M4d (TS 26.512 V19.3.0 table 13.2.6-3) */
data class TransportConnectionStatus(
    /** The media presentation components that the connection conveys: DASH Representation identifiers */
    val componentIds: List<String>,
    /** One of table 13.2.6-4 */
    val transportProtocol: String,
    val numberOfActivePaths: Int
)

/**
 * The transport connections that the Media Player has to the servers of reference point M4d. Media3 gives no access to the connections of the platform
 * HTTP stack, so a connection is identified by the origin (scheme, host and port) that media is requested from: the first request to an origin is
 * its establishment, and a Representation that is first requested from it changes the components that it conveys. The Media Player uses the HTTP stack
 * of the platform, which is TCP, with one path (it has no multipath transport and no QUIC). A change of the status is reported to [onChanged]
 * (TRANSPORT_CONNECTION_STATUS_CHANGED, table 13.2.5-1: "including its initial establishment"). Implementation choice, text silent on what a
 * connection is for an HTTP client: componentIds accumulate the Representations conveyed so far in the presentation.
 */
@UnstableApi
class TransportConnections(private val onChanged: (TransportConnectionStatus) -> Unit) : AnalyticsListener {
    private val components = LinkedHashMap<String, LinkedHashSet<String>>()

    override fun onLoadStarted(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData) {
        requestStarted(loadEventInfo.dataSpec.uri.toString(), mediaLoadData.trackFormat?.id)
    }

    /** A request for [url] is started; [componentId] is the Representation that it is for, if it is for one (not for the manifest) */
    fun requestStarted(url: String, componentId: String?) {
        val origin = originOf(url) ?: return
        val changed = synchronized(this) {
            val ids = components[origin]
            when {
                ids == null -> {
                    components[origin] = LinkedHashSet<String>().also { set -> componentId?.let { set.add(it) } }
                    true
                }
                componentId != null -> ids.add(componentId)
                else -> false
            }
        }
        if (changed) onChanged(statusOf(origin))
    }

    @Synchronized
    fun statuses(): List<TransportConnectionStatus> = components.keys.map { statusOf(it) }

    /** The presentation ends or another is set: the connections of the previous one are not the Media Player's any more */
    @Synchronized
    fun clear() = components.clear()

    @Synchronized
    private fun statusOf(origin: String) = TransportConnectionStatus(components[origin].orEmpty().toList(), TransportProtocols.TCP, 1)

    companion object {
        /** scheme://host (and the port, unless it is the default one) of an http or https URL; null for any other (a file of the local storage is no connection) */
        fun originOf(url: String): String? = try {
            val uri = java.net.URI(url)
            val scheme = uri.scheme?.lowercase()
            val host = uri.host?.lowercase()
            val defaultPort = if (scheme == "https") 443 else 80
            if ((scheme != "http" && scheme != "https") || host == null) null
            else "$scheme://$host" + (if (uri.port >= 0 && uri.port != defaultPort) ":${uri.port}" else "")
        } catch (e: java.net.URISyntaxException) {
            null
        }
    }
}
