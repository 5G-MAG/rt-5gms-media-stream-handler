package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerErrorReasons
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * attach() of the Media Player (TS 26.512 clause 13.2.3.3) on the real Media3 player, with a MockWebServer as the 5GMSd AS: the Media Player requests the MPD at
 * the URL through reference point M4d, returns the error of an MPD that cannot be used and, when it can, has loaded the MPD and is READY. The media is streamed by
 * the methods that follow (clause 13.2.3.4: preload() causes the Media Player to begin streaming the media as set by attach()).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class MediaPlayerAttachRealPlayerTest {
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

    // the only Adaptation Set is a video one that the platform cannot decode
    private val videoOnly = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011" mediaPresentationDuration="PT60S">
  <Period id="p1">
    <AdaptationSet id="1" contentType="video" mimeType="video/mp4" codecs="avc1.4d401f" width="1280" height="720" frameRate="25">
      <SegmentTemplate timescale="1" duration="2" startNumber="1" initialization="video/init.mp4" media="video/s${'$'}Number${'$'}.m4s"/>
      <Representation id="v1" bandwidth="2000000"/>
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
                    request.path!!.startsWith("/video-only.mpd") -> MockResponse().setBody(videoOnly).setHeader("Content-Type", "application/dash+xml")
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

    private fun urlOf(path: String) = server.url(path).toString()

    private fun requestsFor(prefix: String) = requests.count { it.path!!.startsWith(prefix) }

    // the player works and retries by timers: the clock of the main looper is moved on at each look
    private fun waitFor(what: String, found: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            if (found()) return
            Thread.sleep(50)
        }
        throw AssertionError("the Media Player did not $what; the requests were ${requests.map { it.path }}")
    }

    // lets what is in flight arrive, and the clock that the player works by is moved on, so that a count of the requests is taken at rest
    private fun settle() {
        Thread.sleep(600)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
    }

    private fun notifications(): List<Bundle> = harness.sent(MediaPlayerMessageTypes.MEDIA_PLAYER_NOTIFICATION)

    private fun errors() = notifications().filter { it.getString(SessionHandlerBundleKeys.EVENT) == MediaPlayerNotificationEvents.PLAYBACK_ERROR }

    private fun showSubtitles() {
        val group = exoPlayer().currentTracks.groups.first { it.type == C.TRACK_TYPE_TEXT }
        exoPlayer().trackSelectionParameters = exoPlayer().trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0)).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
    }

    // clause 13.2.3.3: "If the input is a URL, the Media Player requests the MPD at the corresponding URL through reference point M4d." and "The Media Player
    // transitions to the READY state." (table 13.2.2-1: "The Media Player has loaded an MPD and is able to playback the media in this Media Presentation."). The MPD
    // is requested by attach() alone; the media is streamed by the methods that follow
    @Test
    fun case_attachRequestsTheMpdAndTheMediaPlayerIsReadyWithItLoaded() {
        player.attach(urlOf("/manifest.mpd"), ContentTypes.DASH)
        assertEquals(MediaPlayerStates.READY, player.getMediaPlayerState())
        waitFor("request the MPD") { requestsFor("/manifest.mpd") > 0 }
        waitFor("have the MPD loaded") { exoPlayer().currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT } }
        settle()
        assertEquals(1, requestsFor("/manifest.mpd"))
        assertEquals("the media is streamed by the methods that follow", 0, requestsFor("/subs/"))
    }

    // clause 13.2.3.4: "The preload() method is invoked on a Media Player instance to cause it to begin streaming the media as set by the attach() method (see
    // clause 13.2.3.3) in preparation for playing." What attach() read is not read again, and the media is not requested before preload(), whatever the
    // application has selected
    @Test
    fun case_theMediaOfTheAttachedMpdIsStreamedByPreloadAndNotRequestedAgain() {
        player.attach(urlOf("/manifest.mpd"), ContentTypes.DASH)
        waitFor("have the MPD loaded") { exoPlayer().currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT } }
        showSubtitles()
        settle()
        assertEquals(0, requestsFor("/subs/"))
        player.preload()
        waitFor("request the media") { requestsFor("/subs/") > 0 }
        assertEquals(MediaPlayerStates.PRELOADED, player.getMediaPlayerState())
        assertEquals(1, requestsFor("/manifest.mpd"))
    }

    @Test
    fun case_playStreamsTheMediaOfTheAttachedMpd() {
        player.attach(urlOf("/manifest.mpd"), ContentTypes.DASH)
        waitFor("have the MPD loaded") { exoPlayer().currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT } }
        showSubtitles()
        player.play()
        waitFor("request the media") { requestsFor("/subs/") > 0 }
        assertEquals(MediaPlayerStates.PLAYING, player.getMediaPlayerState())
        assertTrue(exoPlayer().playWhenReady)
        assertEquals(1, requestsFor("/manifest.mpd"))
    }

    // clause 13.2.3.3: "If the MPD is not found after multiple retries, an error ERROR_MPD_NOT_FOUND is returned and the process is terminated." The table of the
    // errors has ERROR_MEDIA_ENTRY_NOT_FOUND for the Media Entry Point resource that could not be located; the error is the one of attach(), without preload() or play()
    @Test
    fun case_anMpdThatIsNotFoundIsAnErrorOfAttach() {
        player.attach(urlOf("/missing.mpd"), ContentTypes.DASH)
        waitFor("send PLAYBACK_ERROR") { errors().isNotEmpty() }
        assertEquals(listOf(MediaPlayerErrorReasons.ERROR_MEDIA_ENTRY_NOT_FOUND), errors().map { it.getString(SessionHandlerBundleKeys.ERROR_REASON) })
    }

    // clause 13.2.3.3: "If no Adaptation Sets are capable to be played, an error ERROR_MEDIA_NOT_SUPPORTED is returned and the process is terminated."
    @Test
    fun case_aPresentationNoAdaptationSetOfWhichCanBePlayedIsAnErrorOfAttach() {
        player.attach(urlOf("/video-only.mpd"), ContentTypes.DASH)
        waitFor("send PLAYBACK_ERROR") { errors().isNotEmpty() }
        assertEquals(listOf(MediaPlayerErrorReasons.ERROR_UNSUPPORTED_PROFILE), errors().map { it.getString(SessionHandlerBundleKeys.ERROR_REASON) })
    }

    // the application that drives the player of the Media Player itself is not held back: the player that is told to play loads the media
    @Test
    fun case_aPlayerThatIsToldToPlayByTheApplicationLoadsTheMedia() {
        player.attach(urlOf("/manifest.mpd"), ContentTypes.DASH)
        waitFor("have the MPD loaded") { exoPlayer().currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT } }
        showSubtitles()
        exoPlayer().play()
        waitFor("request the media") { requestsFor("/subs/") > 0 }
    }
}
