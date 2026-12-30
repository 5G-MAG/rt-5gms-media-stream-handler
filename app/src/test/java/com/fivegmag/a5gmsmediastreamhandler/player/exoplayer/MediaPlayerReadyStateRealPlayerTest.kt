package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerStates
import com.fivegmag.a5gmsmediastreamhandler.MediaSessionHandlerHarness
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The methods play() and seek() of the Media Player (TS 26.512 clauses 13.2.3.5 and 13.2.3.7) in the state READY (attach() was invoked, nothing else), which
 * their pre-conditions allow and that the earlier tests of the methods do not start from, on the real Media3 player with a MockWebServer as the 5GMSd AS.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class MediaPlayerReadyStateRealPlayerTest {
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val harness = MediaSessionHandlerHarness().start().withRealPlayer()
    private val player get() = harness.adapter.getExoPlayerAdapter()

    private val manifest = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011" mediaPresentationDuration="PT600S">
  <Period id="p1">
    <AdaptationSet id="2" contentType="text" mimeType="application/ttml+xml" lang="en">
      <Role schemeIdUri="urn:mpeg:dash:role:2011" value="main"/>
      <SegmentTemplate timescale="1" duration="2" startNumber="1" media="subs/${'$'}RepresentationID${'$'}/s${'$'}Number${'$'}.ttml"/>
      <Representation id="subs-en" bandwidth="1000"/>
    </AdaptationSet>
  </Period>
</MPD>"""

    private val subtitles = """<?xml version="1.0"?><tt xmlns="http://www.w3.org/ns/ttml" xml:lang="en"><body><div><p begin="0s" end="1s">M7d</p></div></body></tt>"""

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.add(request)
                return when {
                    request.path!!.startsWith("/manifest.mpd") -> MockResponse().setBody(manifest).setHeader("Content-Type", "application/dash+xml")
                    request.path!!.startsWith("/subs/") -> MockResponse().setBody(subtitles).setHeader("Content-Type", "application/ttml+xml")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        harness.stop()
        server.shutdown()
    }

    private fun exoPlayer(): ExoPlayer =
        player.javaClass.getDeclaredField("playerInstance").also { it.isAccessible = true }.get(player) as ExoPlayer

    private val manifestUrl get() = server.url("/manifest.mpd").toString()

    private fun manifestRequests() = requests.count { it.path!!.startsWith("/manifest.mpd") }

    private fun waitFor(what: String, found: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (found()) return
            Thread.sleep(50)
        }
        throw AssertionError("the Media Player did not $what; the requests were ${requests.map { it.path }}")
    }

    // lets what is in flight arrive, so that a count of the requests is taken at rest
    private fun settle() {
        Thread.sleep(400)
        shadowOf(Looper.getMainLooper()).idle()
    }

    // TS 26.512 clause 13.2.3.5: pre-condition "The Media Player is in INITIALIZED or READY or PRELOADED or PAUSED state." and "The play() method is invoked on a
    // Media Player instance to cause it to begin playback of the media as set by the attach() method" with the actions "the Access Client ... generates requests
    // for the relevant media segments ... and downloads this media" and "The Media Player transitions to the PLAYING state.". In READY, after attach() alone, the
    // player has not been told to stream: play() begins the streaming and the playback
    @Test
    fun case_playInReadyBeginsTheStreamingAndThePlayback() {
        player.attach(manifestUrl, ContentTypes.DASH)
        assertEquals(MediaPlayerStates.READY, player.getMediaPlayerState())
        player.play()
        assertEquals(MediaPlayerStates.PLAYING, player.getMediaPlayerState())
        assertTrue(exoPlayer().playWhenReady)
        waitFor("request the manifest") { manifestRequests() > 0 }
        waitFor("have the manifest") { exoPlayer().currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT } }
    }

    // TS 26.512 clause 13.2.3.7: pre-condition "The Media Player is in INITIALIZED, READY, PRELOADED or PAUSED state." and the actions "The earliest media time is set
    // to the value of the mediaTime input parameter.", "The Media Player transitions to the PAUSED state." and "The play() method (see clause 13.2.3.5) is invoked
    // internally.": in READY the seek goes to the media time and the player streams from there
    @Test
    fun case_seekInReadyBeginsTheStreamingAtTheMediaTime() {
        player.attach(manifestUrl, ContentTypes.DASH)
        player.seek(120_000L)
        assertEquals(MediaPlayerStates.PLAYING, player.getMediaPlayerState())
        waitFor("request the manifest") { manifestRequests() > 0 }
        waitFor("have the manifest") { exoPlayer().currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT } }
        assertTrue(exoPlayer().currentPosition >= 120_000L)
    }
}
