package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerStates
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * TS 26.512 V19.3.0 clause 13.2.3.2: "The remaining Media Player methods specified below require the media delivery session identifier to be cited as an
 * input parameter." The Media Player instance serves the media delivery session that the Media Session Handler nominated at initialize()
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class ExoPlayerAdapterSessionIdentifierTest {
    private val player = mockk<ExoPlayer>(relaxed = true)
    private val adapter = ExoPlayerAdapter().also {
        it.javaClass.getDeclaredField("playerInstance").also { f -> f.isAccessible = true }.set(it, player)
        it.configureCmcd(emptyList(), "sid-1", null, emptyMap())
    }

    private fun refused(call: () -> Unit) {
        try {
            call()
            fail("the call with the identifier of another session was not refused")
        } catch (e: IllegalArgumentException) {
            // refused
        }
    }

    @Test
    fun case_7032a8e1f482_88c0edcea4ab_aMethodThatCitesTheSessionOfThePlayerIsExecuted() {
        adapter.preload("sid-1")
        assertEquals(MediaPlayerStates.PRELOADED, adapter.getMediaPlayerState())
        adapter.play("sid-1")
        assertEquals(MediaPlayerStates.PLAYING, adapter.getMediaPlayerState())
        adapter.pause("sid-1")
        assertEquals(MediaPlayerStates.PAUSED, adapter.getMediaPlayerState())
        verify(exactly = 1) { player.prepare() }
        verify(exactly = 1) { player.play() }
        verify(exactly = 1) { player.pause() }
    }

    @Test
    fun case_7032a8e1f482_88c0edcea4ab_aMethodThatCitesAnotherSessionIsRefusedAndNothingChanges() {
        refused { adapter.preload("other") }
        refused { adapter.play("other") }
        refused { adapter.pause("other") }
        refused { adapter.seek(1000L, "other") }
        refused { adapter.reset("other") }
        refused { adapter.destroy("other") }
        refused { adapter.attach("http://example.com/a.mpd", ContentTypes.DASH, "other") }
        refused { adapter.downloadAndStore("http://example.com/a.mpd", mediaDeliverySessionId = "other") }
        verify(exactly = 0) { player.prepare() }
        verify(exactly = 0) { player.play() }
        verify(exactly = 0) { player.pause() }
        verify(exactly = 0) { player.seekTo(any<Long>()) }
        verify(exactly = 0) { player.stop() }
        verify(exactly = 0) { player.release() }
    }

    // The identifier is an input parameter of a method that the caller can omit where it has only one session (the former interface)
    @Test
    fun case_7032a8e1f482_aCallWithoutTheIdentifierIsTheSessionOfThePlayer() {
        adapter.play()
        assertEquals(MediaPlayerStates.PLAYING, adapter.getMediaPlayerState())
    }
}
