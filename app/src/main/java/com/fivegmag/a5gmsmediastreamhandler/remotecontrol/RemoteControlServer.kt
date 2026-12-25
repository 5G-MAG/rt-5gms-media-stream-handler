package com.fivegmag.a5gmsmediastreamhandler.remotecontrol

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The protocol by which a Remote Controller reaches the 5GMSu-Aware Application (clause 6.6 of TS 26.501, step 9: "The Remote Controller sends a remote control
 * command to the 5GMSu-Aware Application using the protocol negotiated in step 6."): HTTP/1.1, a POST of a JSON command to the path [PATH], answered with the
 * acknowledgement of the [RemoteControlHandler]. The commands start and stop the uplink streaming of the device (and, with it, the microphone), so the server
 * answers only a request that carries the token that was agreed in the negotiation of step 6 as "Authorization: Bearer <token>" (401 otherwise), and it
 * listens on the loopback address unless the application gives another one (a Remote Controller that is a network-based function needs the application to
 * say on which address it is reachable).
 *
 * Implementation choice (the specification is silent): the transport, the path, the token, the loopback default and the limits (a body of at most [MAX_BODY]
 * bytes, a request that has to arrive within [TIMEOUT_MILLIS] ms) are not defined by any pinned text. A person can change them here.
 */
class RemoteControlServer(
    private val handler: RemoteControlHandler,
    private val token: String,
    private val bindAddress: InetAddress = InetAddress.getLoopbackAddress(),
    private val port: Int = 0
) {
    init {
        require(token.isNotEmpty()) { "a remote control server needs the token that was agreed with the Remote Controller" }
    }

    private var socket: ServerSocket? = null
    private var executor: ExecutorService? = null

    /** The address that the server listens on; null while it is stopped */
    @get:Synchronized
    val address: InetAddress?
        get() = socket?.inetAddress

    /** Starts listening, and returns the port; a server that is started already returns its port */
    @Synchronized
    fun start(): Int {
        socket?.let { return it.localPort }
        val listening = ServerSocket(port, BACKLOG, bindAddress)
        val pool = Executors.newCachedThreadPool { Thread(it).also { thread -> thread.isDaemon = true } }
        socket = listening
        executor = pool
        pool.execute {
            while (!listening.isClosed) {
                val connection = try {
                    listening.accept()
                } catch (e: Exception) {
                    return@execute
                }
                try {
                    pool.execute { serve(connection) }
                } catch (e: Exception) {
                    connection.close()
                }
            }
        }
        return listening.localPort
    }

    @Synchronized
    fun stop() {
        socket?.close()
        executor?.shutdownNow()
        socket = null
        executor = null
    }

    private fun serve(connection: Socket) {
        connection.use {
            try {
                it.soTimeout = TIMEOUT_MILLIS
                val input = BufferedInputStream(it.getInputStream())
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(' ')
                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: return
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
                val (status, extra, body) = answer(parts, headers, input)
                respond(it, status, extra, body)
            } catch (e: Exception) {
                // a connection that is broken or too slow gets no answer
            }
        }
    }

    private fun answer(parts: List<String>, headers: Map<String, String>, input: InputStream): Triple<Int, Map<String, String>, String> {
        if (parts.size != 3) return Triple(400, emptyMap(), error("the request line is not valid"))
        val given = headers["authorization"]?.takeIf { it.startsWith("Bearer ") }?.substring(7)?.trim() ?: ""
        if (!MessageDigest.isEqual(given.toByteArray(), token.toByteArray())) {
            return Triple(401, mapOf("WWW-Authenticate" to "Bearer"), error("the token of the remote control is missing or wrong"))
        }
        if (parts[1] != PATH) return Triple(404, emptyMap(), error("no such path"))
        if (parts[0] != "POST") return Triple(405, mapOf("Allow" to "POST"), error("only POST is accepted"))
        val length = headers["content-length"]?.toIntOrNull() ?: return Triple(411, emptyMap(), error("a content length is needed"))
        if (length < 0 || length > MAX_BODY) return Triple(413, emptyMap(), error("the command is too long"))
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) return Triple(400, emptyMap(), error("the body is shorter than its length"))
            read += n
        }
        val reply = handler.handle(String(body, Charsets.UTF_8))
        return Triple(if (reply.accepted) 200 else 400, emptyMap(), reply.body)
    }

    private fun error(reason: String) = """{"result":"error","reason":"$reason"}"""

    private fun respond(connection: Socket, status: Int, extra: Map<String, String>, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = StringBuilder("HTTP/1.1 $status ${REASONS[status] ?: "Status"}\r\n")
        head.append("Content-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n")
        extra.forEach { (name, value) -> head.append("$name: $value\r\n") }
        head.append("\r\n")
        connection.getOutputStream().apply { write(head.toString().toByteArray(Charsets.ISO_8859_1)); write(bytes); flush() }
    }

    // a line of the head of the request, without its line end; null at the end of the stream, an exception for a line that is too long
    private fun readLine(input: InputStream): String? {
        val line = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (line.size() == 0) null else String(line.toByteArray(), Charsets.ISO_8859_1)
            if (b == '\n'.code) return String(line.toByteArray(), Charsets.ISO_8859_1).trimEnd('\r')
            line.write(b)
            if (line.size() > MAX_LINE) throw IllegalStateException("line too long")
        }
    }

    companion object {
        const val PATH = "/remote-control"
        const val MAX_BODY = 65536
        const val TIMEOUT_MILLIS = 5000
        private const val MAX_LINE = 8192
        private const val BACKLOG = 5
        private val REASONS = mapOf(
            200 to "OK", 400 to "Bad Request", 401 to "Unauthorized", 404 to "Not Found", 405 to "Method Not Allowed",
            411 to "Length Required", 413 to "Content Too Large"
        )
    }
}
