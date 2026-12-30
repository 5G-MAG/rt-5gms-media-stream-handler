package com.fivegmag.a5gmsmediastreamhandler.service

import android.os.Bundle
import android.util.Log
import com.fivegmag.a5gmscommonlibrary.helpers.PlayerStatusItems
import com.fivegmag.a5gmscommonlibrary.helpers.PlayerStatusRequest
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys as Keys
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.IExoPlayerAdapter

/**
 * The answer to the query of the status of the Media Player that the Media Session Handler makes at reference point M11d (clause 12.2.1 of TS 26.512, item 1;
 * the information is that of table 13.2.6-1 of clause 13.2.6, "provided for each active downlink media streaming session, indexed by its media delivery session
 * identifier"). The items are those that the adapter API of M7d gives (IExoPlayerAdapter.getStatusInformation), so the Media Session Handler sees the status
 * that the application sees; the state is the state of table 13.2.2-1 that the Media Player keeps. An item for which the Media Player has no value in its state, or
 * that it cannot read, is named in the reply and the others are delivered; a query for a media delivery session that this Media Player does not serve is refused.
 */
class PlayerStatusResponder(private val player: IExoPlayerAdapter) {
    companion object {
        const val TAG = "5GMS-PlayerStatusResponder"
    }

    /** The payload of the reply to [request] (GET_PLAYER_STATUS_REPLY) */
    fun answer(request: PlayerStatusRequest): Map<String, Any?> {
        val sessionId = request.mediaDeliverySessionId
        if (sessionId == null || sessionId != player.getMediaDeliverySessionId()) {
            return mapOf(
                Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER to sessionId,
                Keys.SUCCEEDED to false,
                Keys.ERROR_REASON to "no media delivery session [$sessionId]"
            )
        }
        val status = Bundle()
        val unavailable = ArrayList<String>()
        for (name in PlayerStatusItems.known(request.items)) {
            if (!put(status, name, request.mediaType)) unavailable.add(name)
        }
        unavailable.addAll(PlayerStatusItems.unknown(request.items))
        return mapOf(
            Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER to sessionId,
            Keys.SUCCEEDED to true,
            Keys.PLAYER_STATUS to status,
            Keys.PLAYER_STATUS_UNAVAILABLE_ITEMS to unavailable.takeIf { it.isNotEmpty() }
        )
    }

    // false when the Media Player has no value for the item, cannot read it in its state, or gives one that the item does not have
    private fun put(status: Bundle, name: String, mediaType: String?): Boolean = try {
        val value = player.getStatusInformation(name, mediaType)
        if (value == null) {
            false
        } else {
            when (PlayerStatusItems.WIRE_TYPES.getValue(name)) {
                PlayerStatusItems.WireType.TEXT -> status.putString(name, value as String)
                PlayerStatusItems.WireType.WHOLE_NUMBER -> status.putLong(name, (value as Number).toLong())
                PlayerStatusItems.WireType.DECIMAL_NUMBER -> status.putDouble(name, (value as Number).toDouble())
                PlayerStatusItems.WireType.JSON -> status.putString(name, PlayerStatusJson.of(name, value))
            }
            true
        }
    } catch (e: Exception) {
        Log.w(TAG, "the status item $name is not available: ${e.javaClass.simpleName} ${e.message}")
        false
    }
}
