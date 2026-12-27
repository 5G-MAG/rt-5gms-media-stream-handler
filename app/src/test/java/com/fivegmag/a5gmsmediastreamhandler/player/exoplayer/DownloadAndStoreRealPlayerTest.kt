package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMessageTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerStates
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmsmediastreamhandler.MediaSessionHandlerHarness
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * downloadAndStore() of the Media Player (TS 26.512 clause 13.2.3.7A) on the real Media3 player with a MockWebServer as the 5GMSd AS: the presentation is
 * downloaded through M4d, kept in the storage of the application, and played from there when the 5GMSd AS can no longer be reached.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class DownloadAndStoreRealPlayerTest {
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val harness = MediaSessionHandlerHarness().start().withRealPlayer()
    private val player get() = harness.adapter.getExoPlayerAdapter()

    @Volatile private var reachable = true

    // a presentation of six seconds: three segments of subtitles
    private val manifest = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011" mediaPresentationDuration="PT6S">
  <Period id="p1">
    <AdaptationSet id="2" contentType="text" mimeType="application/ttml+xml" lang="en">
      <Role schemeIdUri="urn:mpeg:dash:role:2011" value="main"/>
      <SegmentTemplate timescale="1" duration="2" startNumber="1" media="subs/${'$'}RepresentationID${'$'}/s${'$'}Number${'$'}.ttml"/>
      <Representation id="subs-en" bandwidth="1000"/>
    </AdaptationSet>
  </Period>
</MPD>"""

    private fun subtitles(number: String) = """<?xml version="1.0"?><tt xmlns="http://www.w3.org/ns/ttml" xml:lang="en"><body><div><p begin="0s" end="1s">segment $number</p></div></body></tt>"""

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.add(request)
                if (!reachable) return MockResponse().setResponseCode(503)
                val path = request.path!!
                return when {
                    path == "/dash/manifest.mpd" -> MockResponse().setBody(manifest).setHeader("Content-Type", "application/dash+xml")
                    path.startsWith("/dash/subs/subs-en/s") -> MockResponse().setBody(subtitles(path.substringAfterLast("/s").substringBefore(".")))
                        .setHeader("Content-Type", "application/ttml+xml")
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

    private fun waitFor(what: String, found: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (found()) return
            Thread.sleep(50)
        }
        throw AssertionError("the Media Player did not $what; the requests were ${requests.map { it.path }}")
    }

    private fun events(): List<String?> =
        harness.sent(MediaPlayerMessageTypes.MEDIA_PLAYER_NOTIFICATION).map { it.getString(SessionHandlerBundleKeys.EVENT) }

    // TS 26.512 clause 13.2.3.7A: "The downloaded Media Entry Point is stored locally in the 5GMS Client for later playback. In the case where the Media Entry
    // Point is a presentation manifest, such as an MPD, Base URLs may be modified to suit offline playback of the media resources it references." The Media
    // Entry Point and the media that it lists are downloaded from the 5GMSd AS and stored; the Media Session Handler is told that the download is complete; the
    // 5GMSd AS then cannot be reached, and the presentation is played from the storage: its manifest is read from the local Media Entry Point and its media is
    // not requested again
    @Test
    fun case_9b0a8cb5e412_aDownloadedPresentationIsStoredLocallyAndPlayedBackFromTheStorage() {
        val local = player.downloadAndStore(server.url("/dash/manifest.mpd").toString())
        waitFor("complete the download") { events().contains(MediaPlayerNotificationEvents.DOWNLOAD_COMPLETED) }
        assertEquals(MediaPlayerStates.IDLE, player.getMediaPlayerState())
        val directory = File(Uri.parse(local).path!!).parentFile!!
        assertEquals(manifest, File(directory, "manifest.mpd").readText())
        assertTrue("the media is stored beside the manifest", directory.walkTopDown().filter { it.isFile }.sumOf { it.length() } > 3 * subtitles("1").length)
        val downloaded = requests.map { it.path }
        assertTrue(downloaded.toString(), downloaded.containsAll(listOf("/dash/manifest.mpd", "/dash/subs/subs-en/s1.ttml", "/dash/subs/subs-en/s3.ttml")))

        reachable = false
        val before = requests.size
        player.attach(local, ContentTypes.DASH)
        player.preload()
        waitFor("read the stored manifest") { exoPlayer().currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT } }
        val group = exoPlayer().currentTracks.groups.first { it.type == C.TRACK_TYPE_TEXT }
        exoPlayer().trackSelectionParameters = exoPlayer().trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0)).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
        player.play()
        waitFor("have loaded the stored media") { exoPlayer().bufferedPosition > 0 || exoPlayer().playbackState == Player.STATE_ENDED }
        assertNull(exoPlayer().playerError)
        assertEquals(6_000L, exoPlayer().duration)
        assertEquals("nothing was requested from the 5GMSd AS", before, requests.size)
    }
}
