package com.fivegmag.a5gmsmediastreamhandler.service

import com.fivegmag.a5gmscommonlibrary.helpers.StatusInformation
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.AvailableServiceDescription
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.MediaSetting
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.ServiceOperationPoint
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.TransportConnectionStatus
import org.json.JSONArray
import org.json.JSONObject

/**
 * The items of the status of the Media Player that are arrays of objects, as text of the JSON format (PlayerStatusItems.WireType.JSON). The properties are those
 * of table 13.2.6-2 (Service Operation Point) and table 13.2.6-3 (transport connection status) of TS 26.512 where the table defines them; the table of the media
 * setting names none, so the properties are those of MediaSetting. A parameter that has no value is left out.
 */
internal object PlayerStatusJson {
    fun of(name: String, value: Any): String = when (name) {
        StatusInformation.MEDIA_SETTING -> array(value) { setting(it as MediaSetting) }
        StatusInformation.AVAILABLE_MEDIA_OPTIONS -> array(value) { it as String }
        StatusInformation.AVAILABLE_SERVICE_DESCRIPTIONS -> array(value) { description(it as AvailableServiceDescription) }
        StatusInformation.SERVICE_OPERATION_POINTS -> array(value) { point(it as ServiceOperationPoint) }
        StatusInformation.PATH_METRICS -> array(value) { blobs -> JSONArray((blobs as List<*>).map { it as String }) }
        StatusInformation.TRANSPORT_CONNECTION_STATUSES -> array(value) { connection(it as TransportConnectionStatus) }
        else -> throw IllegalArgumentException("$name is not a status item that travels as JSON")
    }

    private fun array(value: Any, member: (Any?) -> Any): String {
        val array = JSONArray()
        for (each in value as List<*>) array.put(member(each))
        return array.toString()
    }

    private fun setting(s: MediaSetting) = JSONObject()
        .put("mediaType", s.mediaType)
        .put("adaptationSetId", s.adaptationSetId)
        .put("representationId", s.representationId)
        .put("mimeType", s.mimeType)
        .put("codecs", s.codecs)
        .put("language", s.language)
        .put("bitrate", s.bitrate)
        .put("width", s.width)
        .put("height", s.height)
        .put("frameRate", s.frameRate?.toString()?.toDouble())
        .put("channelCount", s.channelCount)
        .put("sampleRate", s.sampleRate)

    private fun description(d: AvailableServiceDescription) = JSONObject()
        .put("id", d.id)
        .put("serviceOperationPoint", d.serviceOperationPoint?.let { point(it) })

    private fun point(p: ServiceOperationPoint) = JSONObject()
        .put("externalIdentifier", p.externalIdentifier)
        .put("mode", p.mode)
        .put("maxBufferTime", p.maxBufferTimeMs)
        .put("switchBufferTime", p.switchBufferTimeMs)
        .put("latency", p.latency?.let { JSONObject().put("target", it.targetMs).put("max", it.maxMs).put("min", it.minMs) })
        .put("playbackRate", p.playbackRate?.let { JSONObject().put("max", it.max).put("min", it.min) })
        .put("bitRate", p.bitRates.takeIf { it.isNotEmpty() }?.let { rates ->
            JSONObject().also { byType -> rates.forEach { (type, r) -> byType.put(type, JSONObject().put("target", r.target).put("max", r.max).put("min", r.min)) } }
        })
        .put("playerSpecificParameters", p.playerSpecificParameters.takeIf { it.isNotEmpty() }?.let { JSONObject(it) })

    private fun connection(c: TransportConnectionStatus) = JSONObject()
        .put("componentIds", JSONArray(c.componentIds))
        .put("transportProtocol", c.transportProtocol)
        .put("numberOfActivePaths", c.numberOfActivePaths)
}
