package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.util.Xml
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMediaTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents
import com.fivegmag.a5gmscommonlibrary.helpers.ServiceOperationPointModes
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.InputStream

/** The latency parameters of a Service Operation Point (TS 26.512 V19.3.0 table 13.2.6-2), in milliseconds */
data class LatencyParameters(val targetMs: Int?, val maxMs: Int?, val minMs: Int?)

/** The playback rate parameters of a Service Operation Point, 1.0 being normal playback speed */
data class PlaybackRateParameters(val max: Double?, val min: Double?)

/** The operating bit rate parameters of a Service Operation Point for a media type or all of them, in bit/s */
data class BitRateParameters(val target: Long?, val max: Long?, val min: Long?)

/**
 * A Service Operation Point of the Media Player (TS 26.512 V19.3.0 table 13.2.6-2). A parameter that the presentation manifest does not declare is null
 * (maxBufferTime, switchBufferTime and the player specific parameters have no counterpart in a DASH ServiceDescription).
 */
data class ServiceOperationPoint(
    val externalIdentifier: String,
    /** One of ServiceOperationPointModes */
    val mode: String,
    val maxBufferTimeMs: Int? = null,
    val switchBufferTimeMs: Int? = null,
    val latency: LatencyParameters? = null,
    val playbackRate: PlaybackRateParameters? = null,
    /** By media type of MediaPlayerMediaTypes */
    val bitRates: Map<String, BitRateParameters> = emptyMap(),
    val playerSpecificParameters: Map<String, String> = emptyMap()
)

/** An entry of availableServiceDescriptions (table 13.2.6-1): the id to select it with, and the Service Operation Point that the manifest declares for it, null for a description that only the settings define */
data class AvailableServiceDescription(val id: Long, val serviceOperationPoint: ServiceOperationPoint?)

/** A ServiceDescription of the presentation manifest: its id as a number, whether it has a Scope (the player applies it only under that scope) and the point it declares */
data class DeclaredServiceDescription(val id: Long, val hasScope: Boolean, val point: ServiceOperationPoint)

/**
 * The Service Operation Points of the Media Player (TS 26.512 V19.3.0 clause 13.2.6): the ServiceDescription elements of the presentation manifest, the
 * one that is operative, and OPERATION_POINT_CHANGED (table 13.2.5-1) to [onChanged] with the external reference identifier of the point that is
 * operative then (null: none) whenever a parameter of a point changes or another point becomes operative, including the first determination.
 * The service description that becomes operative is SERVICE_DESCRIPTION_SELECTED (none was before) or SERVICE_DESCRIPTION_CHANGED (another was),
 * which the DASH client announces as it selects or changes a service description.
 *
 * The operative point is the one of the ServiceDescription that the application selected with serviceDescriptionId (clause 13.2.4) if the manifest
 * has it, else the first one that has no Scope (the player applies the descriptions without a Scope, as for client data reporting); none (-1) when
 * there is no such one. Implementation choice, text silent on which point is operative.
 */
class ServiceOperationPoints(
    /** SERVICE_DESCRIPTION_SELECTED when a service description becomes operative with none before, SERVICE_DESCRIPTION_CHANGED when another one does */
    private val onServiceDescription: (String) -> Unit = {},
    private val onChanged: (String?) -> Unit
) {
    private var declared: List<DeclaredServiceDescription> = emptyList()
    private var selectedId: Long? = null
    private var last: Pair<List<ServiceOperationPoint>, Int>? = null

    /** The ServiceDescriptions of the manifest that the player has just loaded (also when it is loaded again) */
    fun manifestLoaded(descriptions: List<DeclaredServiceDescription>) {
        declared = descriptions
        update()
    }

    /** serviceDescriptionId of the settings API; null: none */
    fun serviceDescriptionSelected(id: Long?) {
        selectedId = id
        update()
    }

    /** A new presentation: the points of the previous one are gone, and so is what was determined; the first determination is announced again */
    fun clear() {
        declared = emptyList()
        last = null
    }

    @Synchronized
    fun points(): List<ServiceOperationPoint> = declared.map { it.point }

    /** A zero-based index into points(); -1 if there is none operative */
    @Synchronized
    fun operative(): Int {
        val selected = selectedId?.let { id -> declared.indexOfFirst { it.id == id } } ?: -1
        return if (selected >= 0) selected else declared.indexOfFirst { !it.hasScope }
    }

    @Synchronized
    private fun update() {
        val now = points() to operative()
        if (now == last) return
        // nothing is announced for a presentation that declares no point, as long as it did not declare one before
        val before = last
        last = now
        if (before == null && now.first.isEmpty()) return
        val reference = now.first.getOrNull(now.second)?.externalIdentifier
        onChanged(reference)
        val previous = before?.let { it.first.getOrNull(it.second)?.externalIdentifier }
        if (reference != null && reference != previous) {
            onServiceDescription(
                if (previous == null) MediaPlayerNotificationEvents.SERVICE_DESCRIPTION_SELECTED else MediaPlayerNotificationEvents.SERVICE_DESCRIPTION_CHANGED
            )
        }
    }

    /** The ids of the ServiceDescriptions that the manifest declares */
    @Synchronized
    fun declaredIds(): List<Long> = declared.map { it.id }
}

/**
 * Reads the ServiceDescription elements of a DASH MPD (ISO/IEC 23009-1 annex K: id, Scope, Latency, PlaybackRate, OperatingBandwidth) as the Service
 * Operation Points that the manifest declares. A ServiceDescription without an id (it is optional in the MPD) has no external identifier and declares
 * no point. The mode is live for a dynamic presentation whose description has a Latency, else vod (table 13.2.6-2: live maintains configured target
 * latencies, vod has no latency requirements). Implementation choice, text silent on the mapping.
 */
object ServiceDescriptionParser {
    fun parse(bytes: ByteArray): List<DeclaredServiceDescription> = parse(ByteArrayInputStream(bytes))

    fun parse(input: InputStream): List<DeclaredServiceDescription> {
        val xpp = Xml.newPullParser()
        xpp.setInput(input, null)
        val result = ArrayList<DeclaredServiceDescription>()
        var dynamic = false
        var event = xpp.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (local(xpp.name)) {
                    "MPD" -> dynamic = xpp.getAttributeValue(null, "type") == "dynamic"
                    "ServiceDescription" -> readDescription(xpp, dynamic)?.let { result.add(it) }
                }
            }
            event = xpp.next()
        }
        return result
    }

    private fun local(name: String) = name.substringAfter(':')

    private fun readDescription(xpp: XmlPullParser, dynamic: Boolean): DeclaredServiceDescription? {
        val id = xpp.getAttributeValue(null, "id")?.toLongOrNull()
        var hasScope = false
        var latency: LatencyParameters? = null
        var playbackRate: PlaybackRateParameters? = null
        val bitRates = LinkedHashMap<String, BitRateParameters>()
        val depth = xpp.depth
        var event = xpp.next()
        while (!(event == XmlPullParser.END_TAG && xpp.depth == depth) && event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && xpp.depth == depth + 1) {
                when (local(xpp.name)) {
                    "Scope" -> hasScope = true
                    "Latency" -> latency = LatencyParameters(int(xpp, "target"), int(xpp, "max"), int(xpp, "min"))
                    "PlaybackRate" -> playbackRate = PlaybackRateParameters(double(xpp, "max"), double(xpp, "min"))
                    "OperatingBandwidth" -> bitRates[xpp.getAttributeValue(null, "mediaType") ?: MediaPlayerMediaTypes.ALL] =
                        BitRateParameters(long(xpp, "target"), long(xpp, "max"), long(xpp, "min"))
                }
            }
            event = xpp.next()
        }
        if (id == null) return null
        val mode = if (dynamic && latency != null) ServiceOperationPointModes.LIVE else ServiceOperationPointModes.VOD
        return DeclaredServiceDescription(id, hasScope, ServiceOperationPoint(id.toString(), mode, null, null, latency, playbackRate, bitRates))
    }

    private fun int(xpp: XmlPullParser, name: String) = xpp.getAttributeValue(null, name)?.toIntOrNull()
    private fun long(xpp: XmlPullParser, name: String) = xpp.getAttributeValue(null, name)?.toLongOrNull()
    private fun double(xpp: XmlPullParser, name: String) = xpp.getAttributeValue(null, name)?.toDoubleOrNull()
}

/** The manifest parser of the DASH player: what the player does with the manifest is that of Media3; the ServiceDescriptions are read from the same bytes */
@UnstableApi
class ServiceDescriptionManifestParser(private val onServiceDescriptions: (List<DeclaredServiceDescription>) -> Unit) : DashManifestParser() {
    override fun parse(uri: android.net.Uri, inputStream: InputStream): DashManifest {
        val bytes = inputStream.readBytes()
        val manifest = super.parse(uri, ByteArrayInputStream(bytes))
        try {
            onServiceDescriptions(ServiceDescriptionParser.parse(bytes))
        } catch (e: Exception) {
            android.util.Log.w("ServiceOperationPoints", "the ServiceDescriptions of the manifest could not be read: ${e.message}")
        }
        return manifest
    }
}
