package com.fivegmag.a5gmsmediastreamhandler.streamer

/**
 * One object of the contribution that the Media Upstream Client pushes to the 5GMSu AS: a media resource (an initialization segment, a media segment) with
 * its name below the Media Streamer Entry and its media type. The name has at least one path segment and none that is empty, "." or "..", so that the
 * object cannot leave the directory of the Media Streamer Entry.
 */
class MediaObject(val name: String, val contentType: String, val data: ByteArray) {
    init {
        require(name.isNotEmpty() && name.split('/').none { it.isEmpty() || it == "." || it == ".." }) { "not a name below the Media Streamer Entry: $name" }
    }
}

/**
 * The Media Capturing and Media Encoder(s) of the UE (the subfunctions of the 5GMSu Client in clause 4.3.2 of TS 26.501: capture devices such as video
 * cameras and microphones, and the compression of the media data), as the Media Upstream Client sees them: a source of encoded, encapsulated media
 * objects. The Media Streamer starts it when the uplink media streaming session is established and stops it when the session ends or fails. This
 * interface is where a camera and a hardware encoder are connected: no implementation of them is part of the Media Streamer, as it cannot be tested
 * without a device (the tests use a fake).
 */
interface MediaSource {
    /** Starts capturing and encoding; each object that is ready is given to [sink], in the order in which it is to be sent, from any thread */
    fun start(sink: (MediaObject) -> Unit)

    /** Stops capturing and encoding: no object is given to the sink afterwards (one that is on its way is dropped by the Media Streamer) */
    fun stop()
}
