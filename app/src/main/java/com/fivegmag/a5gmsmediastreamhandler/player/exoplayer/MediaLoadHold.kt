package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl

/**
 * The media of an attached presentation is not loaded before the streaming is initiated (TS 26.512 clauses 13.2.3.3 and 13.2.3.4): attach() has the player
 * read the MPD, and preload(), play() and seek() have it stream the media. Media3 loads the media of a prepared player at once, so the load control holds
 * the loading of the media from the attach until a method that initiates the streaming releases it, or until the player is told to play by other means
 * (the application may drive the player of the Media Player itself). What the player buffers is the one of the default load control.
 */
@UnstableApi
class MediaLoadHold : DefaultLoadControl() {
    @Volatile private var held = false

    /** The media of the presentation that was attached is held back */
    fun hold() {
        held = true
    }

    /** The streaming is initiated: the media is loaded */
    fun release() {
        held = false
    }

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
        if (held && !parameters.playWhenReady) false else super.shouldContinueLoading(parameters)
}
