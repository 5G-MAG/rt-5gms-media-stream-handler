package com.fivegmag.a5gmsmediastreamhandler.remotecontrol

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper

/**
 * What the 5GMSu-Aware Application asks of the 5GMSu Client when a Remote Controller sends a command (clause 6.6 of TS 26.501, steps 10 and 11: "Based on the
 * received the remote control command, the 5GMSu-Aware Application sends a corresponding request to the 5GMSu Client."): the application implements it with
 * the calls that it already makes to start and to stop uplink media streaming (createMediaDeliverySession() and the media source of the Media Streamer,
 * stopMediaStreaming()).
 */
interface UplinkClientRequests {
    /** Starts the uplink streaming session of the service that the application announced; null when the 5GMSu Client took the request, else the reason it did not */
    fun start(): String?

    /** Stops the uplink streaming session; null when the 5GMSu Client took the request, else the reason it did not */
    fun stop(): String?

    /** The state of the uplink streaming session, for example the name of the state of the Media Streamer */
    fun state(): String
}

/** The reply to a command: [accepted] is false when the command was not understood as a command at all (the body then says why); else the body is the acknowledgement */
class RemoteControlReply(val accepted: Boolean, val body: String)

/**
 * The command dictionary of the remote control of a 5GMS uplink streaming session, and the acknowledgement of each command to the Remote Controller (clause 6.6
 * of TS 26.501, steps 12 and 13: "The 5GMSu Client acknowledges execution of the received request to the 5GMSu-Aware Application, including the results (if
 * any)." and "The 5GMSu-Aware Application acknowledges execution of the remote control command to the Remote Controller, including the results (if any).").
 *
 * Implementation choice (the specification is silent): the text says that the "5GMSu-Aware Application, the 5GMSu Application Provider and the third party
 * Remote Controller negotiate the communication protocol and the command dictionary for remote control, and reach an agreement (if any)", and gives neither. The
 * smallest agreement is this one: a command is a JSON object {"command": "start" | "stop" | "status", "id": optional string}; the acknowledgement is a JSON object
 * with the id (when there was one), the command, "result" ("ok" or "error"), the "reason" (when the result is "error") and the "state" of the uplink streaming
 * session. A command that is not in the dictionary is acknowledged with the result "error" and the reason "unknown command", and no request is made. A person
 * can change the dictionary here.
 */
class RemoteControlHandler(private val client: UplinkClientRequests) {
    private val mapper = ObjectMapper()

    fun handle(body: String): RemoteControlReply {
        val node: JsonNode = try {
            mapper.readTree(body)
        } catch (e: Exception) {
            return malformed("the command is not JSON")
        }
        if (node == null || !node.isObject) return malformed("the command is not a JSON object")
        val command = node.get("command")
        if (command == null || !command.isTextual) return malformed("the command has no name")
        val id = node.get("id")
        if (id != null && !id.isTextual) return malformed("the identifier of the command is not a string")
        val name = command.asText()
        val failure: String? = when (name) {
            "start" -> client.start()
            "stop" -> client.stop()
            "status" -> null
            else -> UNKNOWN
        }
        val ack = LinkedHashMap<String, String>()
        id?.let { ack["id"] = it.asText() }
        ack["command"] = name
        ack["result"] = if (failure == null) "ok" else "error"
        failure?.let { ack["reason"] = it }
        ack["state"] = client.state()
        return RemoteControlReply(true, mapper.writeValueAsString(ack))
    }

    private fun malformed(reason: String) = RemoteControlReply(false, mapper.writeValueAsString(mapOf("result" to "error", "reason" to reason)))

    private companion object {
        const val UNKNOWN = "unknown command"
    }
}
