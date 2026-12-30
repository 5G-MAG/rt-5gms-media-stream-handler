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
 * The methods preload(), play() and seek() of the Media Player (TS 26.512 clauses 13.2.3.4, 13.2.3.5 and 13.2.3.7) in the state INITIALIZED, where they invoke
 * attach() internally with the urlOrMPD input parameter, on the real Media3 player with a MockWebServer as the 5GMSd AS.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class MediaPlayerUrlParameterRealPlayerTest {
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

    // TS 26.512 clause 13.2.3.5: "If in INITIALIZED state, the attach() method (see clause 13.2.3.3) is invoked internally, passing the value of the urlOrMPD input
    // parameter." The Media Player was only initialized: play() with the URL attaches it and plays
    @Test
    fun case_playInInitializedAttachesTheUrlAndPlays() {
        assertEquals(MediaPlayerStates.INITIALIZED, player.getMediaPlayerState())
        player.play(urlOrMPD = manifestUrl)
        assertEquals(manifestUrl, exoPlayer().currentMediaItem!!.localConfiguration!!.uri.toString())
        assertEquals(MediaPlayerStates.PLAYING, player.getMediaPlayerState())
        assertTrue(exoPlayer().playWhenReady)
        waitFor("request the manifest") { manifestRequests() > 0 }
    }

    // TS 26.512 clause 13.2.3.4: pre-condition "The Media Player is in INITIALIZED or READY state." and the action "If in INITIALIZED state, the attach() method is
    // invoked with the value of the urlOrMPD input parameter." Then the streaming begins in preparation for playing, which does not begin
    @Test
    fun case_preloadInInitializedAttachesTheUrlAndStreamsWithoutPlaying() {
        player.preload(urlOrMPD = manifestUrl)
        assertEquals(manifestUrl, exoPlayer().currentMediaItem!!.localConfiguration!!.uri.toString())
        assertEquals(MediaPlayerStates.PRELOADED, player.getMediaPlayerState())
        waitFor("request the manifest") { manifestRequests() > 0 }
        settle()
        assertFalse(exoPlayer().playWhenReady)
    }

    // TS 26.512 clause 13.2.3.7: "If in INITIALIZED state, the attach() method (see clause 13.2.3.3) is invoked internally, passing the value of the urlOrMPD input
    // parameter." followed by the seek to the media time and the play
    @Test
    fun case_seekInInitializedAttachesTheUrlAndPlaysFromTheMediaTime() {
        player.seek(120_000L, urlOrMPD = manifestUrl)
        assertEquals(manifestUrl, exoPlayer().currentMediaItem!!.localConfiguration!!.uri.toString())
        assertEquals(MediaPlayerStates.PLAYING, player.getMediaPlayerState())
        waitFor("request the manifest") { manifestRequests() > 0 }
        waitFor("have the manifest") { exoPlayer().currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT } }
        assertTrue(exoPlayer().currentPosition >= 120_000L)
    }
}
