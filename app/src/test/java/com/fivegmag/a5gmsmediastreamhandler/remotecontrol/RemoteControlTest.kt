package com.fivegmag.a5gmsmediastreamhandler.remotecontrol

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/** The 5GMSu Client as the tests have it: it records the requests that the 5GMSu-Aware Application makes of it and answers as it is told to */
private class FakeUplinkClient : UplinkClientRequests {
    val calls = ArrayList<String>()
    var startFailure: String? = null
    var current = "IDLE"

    override fun start(): String? {
        calls.add("start")
        if (startFailure == null) current = "STREAMING"
        return startFailure
    }

    override fun stop(): String? {
        calls.add("stop")
        current = "IDLE"
        return null
    }

    override fun state(): String = current
}

/**
 * The remote control of a 5GMS uplink streaming session by a third party Remote Controller through the 5GMSu-Aware Application (ProjectTrackers issue 215,
 * case 85afe195ae9e: "The procedure defines the remote control from a Remote Controller through the 5GMSu-Aware Application."): steps 9 to 13 of clause 6.6 of
 * TS 26.501 V19.4.0, with the protocol that the text leaves to a negotiation, here JSON commands over HTTP.
 */
class RemoteControlTest {
    private val client = FakeUplinkClient()
    private val handler = RemoteControlHandler(client)
    private val http = OkHttpClient()
    private var server: RemoteControlServer? = null

    @Before
    fun noServer() {
        server = null
    }

    @After
    fun stopServer() {
        server?.stop()
    }

    private fun serve(token: String = "secret"): RemoteControlServer = RemoteControlServer(handler, token).also { it.start(); server = it }

    private fun post(port: Int, path: String, body: String, token: String? = "secret"): Pair<Int, String> {
        val request = Request.Builder().url("http://127.0.0.1:$port$path").post(body.toRequestBody("application/json".toMediaType()))
            .apply { if (token != null) header("Authorization", "Bearer $token") }.build()
        http.newCall(request).execute().use { return it.code to (it.body?.string() ?: "") }
    }

    // steps 10 to 13: the application makes the request of the 5GMSu Client that the command asks for and acknowledges it, with the result

    @Test
    fun case_85afe195ae9e_aStartCommandMakesTheStartRequestAndIsAcknowledgedWithTheState() {
        val reply = handler.handle("""{"command": "start"}""")
        assertTrue(reply.accepted)
        assertEquals(listOf("start"), client.calls)
        assertEquals("""{"command":"start","result":"ok","state":"STREAMING"}""", reply.body)
    }

    @Test
    fun case_85afe195ae9e_aStopCommandMakesTheStopRequest() {
        client.current = "STREAMING"
        val reply = handler.handle("""{"command":"stop"}""")
        assertEquals(listOf("stop"), client.calls)
        assertEquals("""{"command":"stop","result":"ok","state":"IDLE"}""", reply.body)
    }

    @Test
    fun case_85afe195ae9e_aStatusCommandMakesNoRequestAndGivesTheState() {
        client.current = "ESTABLISHED"
        val reply = handler.handle("""{"command":"status"}""")
        assertTrue(client.calls.isEmpty())
        assertEquals("""{"command":"status","result":"ok","state":"ESTABLISHED"}""", reply.body)
    }

    @Test
    fun case_85afe195ae9e_aRequestThatTheClientRefusesIsAcknowledgedWithTheReason() {
        client.startFailure = "no media delivery session"
        val reply = handler.handle("""{"command":"start"}""")
        assertTrue(reply.accepted)
        assertEquals("""{"command":"start","result":"error","reason":"no media delivery session","state":"IDLE"}""", reply.body)
    }

    @Test
    fun case_85afe195ae9e_theIdentifierOfACommandIsGivenBackInTheAcknowledgement() {
        val reply = handler.handle("""{"command":"status","id":"c-17"}""")
        assertEquals("""{"id":"c-17","command":"status","result":"ok","state":"IDLE"}""", reply.body)
    }

    @Test
    fun case_85afe195ae9e_aCommandThatIsNotInTheDictionaryMakesNoRequest() {
        val reply = handler.handle("""{"command":"record"}""")
        assertTrue(reply.accepted)
        assertTrue(client.calls.isEmpty())
        assertEquals("""{"command":"record","result":"error","reason":"unknown command","state":"IDLE"}""", reply.body)
    }

    @Test
    fun case_85afe195ae9e_aCommandThatIsNotWellFormedIsNotAcceptedAndMakesNoRequest() {
        for (body in listOf("", "not json", "[1]", """{"cmd":"start"}""", """{"command":7}""")) {
            val reply = handler.handle(body)
            assertFalse(body, reply.accepted)
        }
        assertTrue(client.calls.isEmpty())
    }

    // step 9: the Remote Controller sends the command with the protocol of step 6, here HTTP

    @Test
    fun case_85afe195ae9e_theServerAcceptsACommandWithTheAgreedTokenAndAnswersWithTheAcknowledgement() {
        val (code, body) = post(serve().start(), "/remote-control", """{"command":"start"}""")
        assertEquals(200, code)
        assertEquals("""{"command":"start","result":"ok","state":"STREAMING"}""", body)
        assertEquals(listOf("start"), client.calls)
    }

    @Test
    fun case_85afe195ae9e_aCommandWithoutTheAgreedTokenIsRefusedAndMakesNoRequest() {
        val port = serve().start()
        assertEquals(401, post(port, "/remote-control", """{"command":"start"}""", null).first)
        assertEquals(401, post(port, "/remote-control", """{"command":"start"}""", "other").first)
        assertTrue(client.calls.isEmpty())
    }

    @Test
    fun case_85afe195ae9e_theServerAnswersOtherMethodsPathsAndBadCommandsWithTheirOwnStatus() {
        val port = serve().start()
        assertEquals(404, post(port, "/other", """{"command":"status"}""").first)
        assertEquals(400, post(port, "/remote-control", "not json").first)
        val get = Request.Builder().url("http://127.0.0.1:$port/remote-control").header("Authorization", "Bearer secret").get().build()
        http.newCall(get).execute().use {
            assertEquals(405, it.code)
            assertEquals("POST", it.header("Allow"))
        }
        assertTrue(client.calls.isEmpty())
    }

    @Test
    fun case_85afe195ae9e_theServerListensOnTheLoopbackAddressUnlessTheApplicationSaysOtherwiseAndNeedsAToken() {
        val s = serve()
        s.start()
        assertTrue(s.address!!.isLoopbackAddress)
        assertTrue(runCatching { RemoteControlServer(handler, "") }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun case_85afe195ae9e_afterAStopTheServerAcceptsNoConnection() {
        val s = serve()
        val port = s.start()
        s.stop()
        assertNull(s.address)
        val failure = runCatching { post(port, "/remote-control", """{"command":"status"}""") }.exceptionOrNull()
        assertTrue(failure is IOException)
    }
}
