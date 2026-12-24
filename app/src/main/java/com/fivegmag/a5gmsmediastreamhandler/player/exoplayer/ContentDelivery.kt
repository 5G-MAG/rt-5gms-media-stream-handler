package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import com.fivegmag.a5gmscommonlibrary.helpers.DeliveryProtocols
import com.fivegmag.a5gmscommonlibrary.session.HostRecord
import okhttp3.Call
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.net.InetAddress

/**
 * The content delivery protocols of the Media Player at reference point M4d. The desired protocols come as a list in decreasing order of
 * preference (the delivery-protocol parameters of the 3GPP Service URL, or deliveryProtocols of desiredContentDeliveryConfiguration in the Media
 * Player configuration); the Media Player uses the most preferred one that it supports. The HTTP stack of the Media Player supports HTTP/1.1 and
 * HTTP/2 (negotiated in the TLS handshake); it has no HTTP/3 and no multipath transport, so those preferences are not followed.
 */
object ContentDelivery {
    /**
     * The protocols that the Media Player offers for a connection: the most preferred protocol of the list that it supports. HTTP/2 is offered with
     * HTTP/1.1 as the fall back that the TLS handshake needs; it is not offered on a connection without TLS, where nothing negotiates it and a server
     * that does not speak it without would refuse the connection. Null when the list is empty or names nothing that is supported there: the
     * Media Player then negotiates as usual.
     */
    fun protocolsFor(preferred: List<String>?, secure: Boolean): List<Protocol>? {
        for (protocol in preferred.orEmpty()) {
            when (protocol) {
                DeliveryProtocols.HTTP_1_1 -> return listOf(Protocol.HTTP_1_1)
                DeliveryProtocols.HTTP_2 -> if (secure) return listOf(Protocol.HTTP_2, Protocol.HTTP_1_1)
            }
        }
        return null
    }
}

/**
 * The HTTP calls of the Media Player: each one offers the protocols that ContentDelivery.protocolsFor gives for the preference at that time and for
 * the scheme of the request. The clients that differ only in the protocols share their connection pool and dispatcher.
 */
class ProtocolSelectingCallFactory(
    private val client: OkHttpClient,
    private val preference: () -> List<String>?
) : Call.Factory {
    private val variants = HashMap<List<Protocol>, OkHttpClient>()

    override fun newCall(request: Request): Call {
        val protocols = ContentDelivery.protocolsFor(preference(), request.isHttps) ?: return client.newCall(request)
        val variant = synchronized(variants) { variants.getOrPut(protocols) { client.newBuilder().protocols(protocols).build() } }
        return variant.newCall(request)
    }
}

/**
 * The resolution of host names by the Media Player. The Media Session Handler gives, for the host name of the Media Entry Point, the IP addresses of the
 * "5GMS AS" EAS instance that it selected (a [HostRecord]); the Media Player resolves the host name to them, in their order, before connecting
 * (clause 8.1 of TS 26.501, step 24). Every other host name, and a host name whose record has no usable address, resolves as the system resolves it.
 */
class RecordedDns(
    private val records: () -> List<HostRecord>?,
    private val system: Dns = Dns.SYSTEM
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val record = records()?.firstOrNull { it.hostName.equals(hostname, ignoreCase = true) }
        val addresses = record?.addresses.orEmpty().mapNotNull { literal(hostname, it) }
        return addresses.ifEmpty { system.lookup(hostname) }
    }

    // only the text of an IP address is accepted: a name would be looked up, which is not what a record is for
    private fun literal(hostname: String, text: String): InetAddress? {
        val address = text.trim()
        val ipv4 = IPV4.matches(address) && address.split('.').all { it.toInt() in 0..255 }
        if (!ipv4 && !address.contains(':')) return null
        return try {
            InetAddress.getByAddress(hostname, InetAddress.getByName(address).address)
        } catch (_: java.net.UnknownHostException) {
            null
        }
    }

    private companion object {
        val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    }
}
