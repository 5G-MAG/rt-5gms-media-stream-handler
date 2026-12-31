package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import com.fivegmag.a5gmscommonlibrary.helpers.DeliveryProtocols
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * ProjectTrackers issues 154, 180, 200 and 404, cases 09c6e68dfd22, c1fbb3cc9138, b240ebae6490 and 93f0f1ce52c1: the Media Player takes the content
 * delivery protocols that the 3GPP Service URL (delivery-protocol) or the application (desiredContentDeliveryConfiguration) asks for, in decreasing
 * order of preference, and uses the most preferred one that it supports.
 */
class ContentDeliveryProtocolsTest {
    private val server = MockWebServer()
    private val localhost = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    private val serverCertificates = HandshakeCertificates.Builder().heldCertificate(localhost).build()
    private val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(localhost.certificate).build()
    private val client = OkHttpClient.Builder().sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager).build()

    @After
    fun tearDown() = server.shutdown()

    private fun secureServer() {
        server.useHttps(serverCertificates.sslSocketFactory(), false)
        server.protocols = listOf(Protocol.HTTP_2, Protocol.HTTP_1_1)
        server.enqueue(MockResponse().setBody("media"))
        server.start()
    }

    private fun protocolOf(preference: List<String>?): Protocol {
        secureServer()
        val factory = ProtocolSelectingCallFactory(client) { preference }
        return factory.newCall(Request.Builder().url(server.url("/media.mp4").toString().replace("127.0.0.1", "localhost")).build()).execute().use { it.protocol }
    }

    @Test
    fun case_09c6e68dfd22_5480c2ba58f2_thePreferredProtocolOfTheListIsHttp1_1WhenItComesFirst() {
        assertEquals(Protocol.HTTP_1_1, protocolOf(listOf(DeliveryProtocols.HTTP_1_1, DeliveryProtocols.HTTP_2)))
    }

    @Test
    fun case_09c6e68dfd22_5480c2ba58f2_theServerOffersHttp2AndTheListAsksForItFirst() {
        assertEquals(Protocol.HTTP_2, protocolOf(listOf(DeliveryProtocols.HTTP_2, DeliveryProtocols.HTTP_1_1)))
    }

    @Test
    fun case_09c6e68dfd22_aProtocolThatTheMediaPlayerDoesNotSupportIsSkippedForTheNextOneInTheList() {
        // HTTP/3 comes first and is not supported by the HTTP stack: the most preferred protocol that is supported is HTTP/1.1
        assertEquals(Protocol.HTTP_1_1, protocolOf(listOf(DeliveryProtocols.HTTP_3, DeliveryProtocols.HTTP_1_1, DeliveryProtocols.HTTP_2)))
    }

    @Test
    fun case_c1fbb3cc9138_5480c2ba58f2_withoutADesiredConfigurationTheMediaPlayerNegotiatesAsItDid() {
        assertEquals(Protocol.HTTP_2, protocolOf(null))
    }

    @Test
    fun case_c1fbb3cc9138_aListWithNothingSupportedLeavesTheNegotiationToTheMediaPlayer() {
        assertEquals(Protocol.HTTP_2, protocolOf(listOf(DeliveryProtocols.HTTP_3)))
    }

    @Test
    fun case_b240ebae6490_theValuesAreTheOnesOfTheServiceUrlAndOfTheMediaPlayerConfiguration() {
        // table 13.2.4-4 names the protocols DELIVERY_PROTOCOL_HTTP_1_1, DELIVERY_PROTOCOL_HTTP_2 and DELIVERY_PROTOCOL_HTTP_3
        assertEquals(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1), ContentDelivery.protocolsFor(listOf(DeliveryProtocols.HTTP_2), secure = true))
        assertEquals(listOf(Protocol.HTTP_1_1), ContentDelivery.protocolsFor(listOf(DeliveryProtocols.HTTP_1_1), secure = true))
    }

    @Test
    fun case_09c6e68dfd22_withoutTlsOnlyHttp1_1IsOffered() {
        // HTTP/2 needs the negotiation of the protocol in the TLS handshake, or a server known to speak it without: a clear text connection keeps HTTP/1.1
        assertEquals(listOf(Protocol.HTTP_1_1), ContentDelivery.protocolsFor(listOf(DeliveryProtocols.HTTP_2, DeliveryProtocols.HTTP_1_1), secure = false))
        assertNull(ContentDelivery.protocolsFor(listOf(DeliveryProtocols.HTTP_2), secure = false))
        assertNull(ContentDelivery.protocolsFor(null, secure = true))
        assertNull(ContentDelivery.protocolsFor(emptyList(), secure = true))
    }
}
