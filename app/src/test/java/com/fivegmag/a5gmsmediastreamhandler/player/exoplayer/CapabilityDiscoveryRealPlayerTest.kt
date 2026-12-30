package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerErrorReasons
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMessageTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.models.EntryPoint
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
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
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Capability discovery of the media profiles by the playback initialization (TS 26.511 clause 5.2.8.1, third mechanism) and the error of attach() when
 * no Adaptation Set can be played (TS 26.512 clause 13.2.3.3), on the real Media3 player, which in the Robolectric environment has no decoder of the
 * device: a video track of the manifest is not supported by the platform, a subtitle track is played without one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class CapabilityDiscoveryRealPlayerTest {
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val harness = MediaSessionHandlerHarness().start().withRealPlayer()

    // the only Adaptation Set is a video one that the platform cannot decode (H.264 and no decoder)
    private val videoOnly = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011" mediaPresentationDuration="PT60S">
  <Period id="p1">
    <AdaptationSet id="1" contentType="video" mimeType="video/mp4" codecs="avc1.4d401f" width="1280" height="720" frameRate="25">
      <SegmentTemplate timescale="1" duration="2" startNumber="1" initialization="video/init.mp4" media="video/s${'$'}Number${'$'}.m4s"/>
      <Representation id="v1" bandwidth="2000000"/>
    </AdaptationSet>
  </Period>
</MPD>"""

    // a video Adaptation Set that the platform cannot decode and a subtitle one that it can play
    private val videoAndSubtitles = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011" mediaPresentationDuration="PT60S">
  <Period id="p1">
    <AdaptationSet id="1" contentType="video" mimeType="video/mp4" codecs="avc1.4d401f" width="1280" height="720" frameRate="25">
      <SegmentTemplate timescale="1" duration="2" startNumber="1" initialization="video/init.mp4" media="video/s${'$'}Number${'$'}.m4s"/>
      <Representation id="v1" bandwidth="2000000"/>
    </AdaptationSet>
    <AdaptationSet id="2" contentType="text" mimeType="application/ttml+xml" lang="en">
      <Role schemeIdUri="urn:mpeg:dash:role:2011" value="main"/>
      <SegmentTemplate timescale="1" duration="2" startNumber="1" media="subs/${'$'}RepresentationID${'$'}/s${'$'}Number${'$'}.ttml"/>
      <Representation id="subs-en" bandwidth="1000"/>
    </AdaptationSet>
  </Period>
</MPD>"""

    private val subtitles = """<?xml version="1.0"?><tt xmlns="http://www.w3.org/ns/ttml" xml:lang="en"><body><div><p begin="0s" end="1s">M11d</p></div></body></tt>"""

    private var served = videoOnly

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.add(request)
                return when {
                    request.path!!.startsWith("/manifest.mpd") -> MockResponse().setBody(served).setHeader("Content-Type", "application/dash+xml")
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

    private fun exoPlayer(): ExoPlayer {
        val adapter = harness.adapter.getExoPlayerAdapter()
        return adapter.javaClass.getDeclaredField("playerInstance").also { it.isAccessible = true }.get(adapter) as ExoPlayer
    }

    private fun triggerPlayback() {
        val playbackRequest = PlaybackRequest(
            arrayListOf(EntryPoint(server.url("/manifest.mpd").toString(), ContentTypes.DASH, null)), ConsumptionRequest(), ArrayList(), "stream-1",
            mediaDeliverySessionIdentifier = "mds-1"
        )
        harness.send(SessionHandlerMessageTypes.TRIGGER_PLAYBACK, Bundle().apply { putParcelable("playbackRequest", playbackRequest) })
    }

    private fun waitFor(what: String, found: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (found()) return
            Thread.sleep(50)
        }
        throw AssertionError("the Media Player did not $what; the requests were ${requests.map { it.path }}")
    }

    private fun playerNotifications(): List<Bundle> = harness.sent(MediaPlayerMessageTypes.MEDIA_PLAYER_NOTIFICATION)

    private fun events() = playerNotifications().map { it.getString(SessionHandlerBundleKeys.EVENT) }

    private fun errors() = playerNotifications().filter { it.getString(SessionHandlerBundleKeys.EVENT) == MediaPlayerNotificationEvents.PLAYBACK_ERROR }

    // lets what is in flight arrive, so that what the player does with a manifest has happened
    private fun settle() {
        Thread.sleep(600)
        shadowOf(Looper.getMainLooper()).idle()
    }

    // TS 26.511 clause 5.2.8.1: "If a conforming CMAF header is provided for playback initialization and the 5GMSd Client does not throw an error response, then
    // the respective media profile is supported with the requirements defined in a specific clause." and TS 26.512 clause 13.2.3.3: "If no Adaptation Sets are
    // capable to be played, an error ERROR_MEDIA_NOT_SUPPORTED is returned and the process is terminated." The presentation has one video Adaptation Set that the
    // platform cannot decode: the player has read the manifest and knows the track, and the Media Session Handler is sent a PLAYBACK_ERROR with the media delivery
    // session and, of table 13.2.5-2, the reason of a media presentation that the platform does not support (the table has no ERROR_MEDIA_NOT_SUPPORTED)
    @Test
    fun case_73f0a07dd57e_aPresentationWithNoAdaptationSetThePlatformCanPlayIsAnErrorAtM11d() {
        served = videoOnly
        triggerPlayback()
        waitFor("know the video track of the manifest") { exoPlayer().currentTracks.groups.any { it.type == C.TRACK_TYPE_VIDEO } }
        assertTrue("the platform has no decoder for the track", exoPlayer().currentTracks.groups.none { it.isSupported })
        waitFor("send PLAYBACK_ERROR") { events().contains(MediaPlayerNotificationEvents.PLAYBACK_ERROR) }
        settle()
        assertEquals(listOf(MediaPlayerErrorReasons.ERROR_UNSUPPORTED_PROFILE), errors().map { it.getString(SessionHandlerBundleKeys.ERROR_REASON) })
        assertEquals("mds-1", errors().single().getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
    }

    // TS 26.512 clause 13.2.3.3: the error is for the case that no Adaptation Set can be played; a presentation that has a subtitle Adaptation Set that the
    // platform can play is playable although its video track is not decodable: no error is raised
    @Test
    fun case_73f0a07dd57e_aPresentationWithAnAdaptationSetThePlatformCanPlayRaisesNoError() {
        served = videoAndSubtitles
        triggerPlayback()
        waitFor("know the tracks of the manifest") { exoPlayer().currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT } }
        assertTrue(exoPlayer().currentTracks.groups.any { it.type == C.TRACK_TYPE_VIDEO && !it.isSupported })
        // the application shows the subtitles
        val group = exoPlayer().currentTracks.groups.first { it.type == C.TRACK_TYPE_TEXT }
        exoPlayer().trackSelectionParameters = exoPlayer().trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0)).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
        waitFor("send CAN_PLAY") { events().contains(MediaPlayerNotificationEvents.CAN_PLAY) }
        settle()
        assertTrue(errors().isEmpty())
    }
}
