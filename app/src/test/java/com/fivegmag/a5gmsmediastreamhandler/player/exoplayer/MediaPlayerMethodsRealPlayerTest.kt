package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerErrorReasons
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMessageTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerStates
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.helpers.StatusInformation
import com.fivegmag.a5gmscommonlibrary.models.EntryPoint
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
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
 * The methods of the Media Player of TS 26.512 clause 13.2.3 on the real Media3 player, as the 5GMSd-Aware Application calls them at reference point M7d,
 * with a MockWebServer as the 5GMSd AS: what the methods do to the player and to the requests that reach the server, and the state of the Media Player
 * after each (table 13.2.3.1-1). The presentation has a subtitle Adaptation Set, which Media3 plays without a decoder of the device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class MediaPlayerMethodsRealPlayerTest {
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
                    request.path!!.startsWith("/clip.mp4") -> MockResponse().setBody("not a container").setHeader("Content-Type", "video/mp4")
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

    private fun mediaRequests() = requests.count { it.path!!.startsWith("/subs/") }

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

    private fun waitForTheManifestToBeRead() = waitFor("read the manifest") { exoPlayer().currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT } }

    // the application shows the subtitles: the text track that the manifest made known is selected, and its media is requested
    private fun showSubtitles() {
        waitForTheManifestToBeRead()
        val group = exoPlayer().currentTracks.groups.first { it.type == C.TRACK_TYPE_TEXT }
        exoPlayer().trackSelectionParameters = exoPlayer().trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0)).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
    }

    private fun mediaPlayerNotifications(): List<Bundle> = harness.sent(MediaPlayerMessageTypes.MEDIA_PLAYER_NOTIFICATION)

    // TS 26.512 clause 13.2.3.2: "This method is invoked to create a new Media Player instance." The instance exists, is INITIALIZED (table 13.2.3.1-1) and has
    // asked nothing of the 5GMSd AS yet
    @Test
    fun case_a7baad4b4acd_initializeCreatesAMediaPlayerInstanceThatIsInitialized() {
        assertFalse(exoPlayer().isReleased)
        assertEquals(Player.STATE_IDLE, exoPlayer().playbackState)
        assertEquals(MediaPlayerStates.INITIALIZED, player.getMediaPlayerState())
        assertEquals(MediaPlayerStates.INITIALIZED, player.getStatusInformation(StatusInformation.STATE))
        settle()
        assertTrue(requests.isEmpty())
    }

    // TS 26.512 clause 13.2.3.3: "The attachMPD() method is invoked on a Media Player instance to set a source URL to an MPD file or a previously downloaded and
    // parsed MPD." The source is the one of the player, the state is READY (table 13.2.3.1-1), and the manifest is requested when the streaming is initiated
    @Test
    fun case_8ce60f8131a8_attachSetsTheSourceUrlAndTheMediaPlayerIsReady() {
        player.attach(manifestUrl, ContentTypes.DASH)
        assertEquals(manifestUrl, exoPlayer().currentMediaItem!!.localConfiguration!!.uri.toString())
        assertEquals(MediaPlayerStates.READY, player.getMediaPlayerState())
        assertTrue(player.hasActiveMediaItem())
        settle()
        assertEquals("the player has not been told to stream", 0, manifestRequests())
    }

    // TS 26.512 clause 13.2.3.4: "The preload() method is invoked on a Media Player instance to cause it to begin streaming the media as set by the attach()
    // method (see clause 13.2.3.3) in preparation for playing." and "An application may use this method to preload media into the player in order minimize the
    // start-up time." The manifest is requested and read, the state is PRELOADED, nothing is played, and playing does not ask for the manifest again
    @Test
    fun case_988d8a7cd49b_8d22dec49a30_preloadBeginsStreamingTheMediaInPreparationAndDoesNotPlayIt() {
        player.attach(manifestUrl, ContentTypes.DASH)
        player.preload()
        waitForTheManifestToBeRead()
        assertEquals(MediaPlayerStates.PRELOADED, player.getMediaPlayerState())
        assertEquals(1, manifestRequests())
        assertFalse(exoPlayer().playWhenReady)
        assertFalse(exoPlayer().isPlaying)
        player.play()
        showSubtitles()
        waitFor("request its media") { mediaRequests() > 0 }
        assertEquals("the playback starts with the manifest that the preload read", 1, manifestRequests())
    }

    // TS 26.512 clause 13.2.3.5: "The play() method is invoked on a Media Player instance to cause it to begin playback of the media as set by the attach() method
    // (see clause 13.2.3.3)." and "An application may use this method to initiate playback of media." The player is told to play, the state is PLAYING, and the
    // media of the manifest is requested
    @Test
    fun case_14bcc4fc4bbc_22a2c4f26be3_playBeginsPlaybackOfTheAttachedMedia() {
        player.attach(manifestUrl, ContentTypes.DASH)
        player.preload()
        showSubtitles()
        player.play()
        assertEquals(MediaPlayerStates.PLAYING, player.getMediaPlayerState())
        assertTrue(exoPlayer().playWhenReady)
        waitFor("request its media") { mediaRequests() > 0 }
    }

    // TS 26.512 clause 13.2.3.6: "The pause() method is invoked on a Media Player instance to cause the Media Playback Platform to pause playback." and "The
    // playback on the playback platform is paused and the media time is maintained as MEDIA_TIME." The clause ends with a sentence that is the one of play()
    // ("An application may use this method to play back media."), which names no behaviour of its own: what is proved is the pause. The player no longer
    // plays, the state is PAUSED, the media time stays where it was, and play() resumes from it
    @Test
    fun case_3b410a2e7657_0ae4d18f669f_pauseStopsThePlaybackAndKeepsTheMediaTime() {
        player.attach(manifestUrl, ContentTypes.DASH)
        player.preload()
        showSubtitles()
        player.seek(120_000L)
        waitFor("request the media at the media time") { requests.any { it.path == "/subs/subs-en/s61.ttml" } }
        player.pause()
        val mediaTime = player.getStatusInformation(StatusInformation.MEDIA_TIME)
        assertEquals(MediaPlayerStates.PAUSED, player.getMediaPlayerState())
        assertFalse(exoPlayer().playWhenReady)
        assertFalse(exoPlayer().isPlaying)
        settle()
        assertEquals(mediaTime, player.getStatusInformation(StatusInformation.MEDIA_TIME))
        assertTrue("the media time is the one of the seek", (mediaTime as Double) >= 120.0)
        player.play()
        assertTrue(exoPlayer().playWhenReady)
        assertEquals(MediaPlayerStates.PLAYING, player.getMediaPlayerState())
    }

    // TS 26.512 clause 13.2.3.7: "The seek() method is invoked on a Media Player instance to cause it to go to a specific media time." The media time is in
    // milliseconds and the state after success is PLAYING (table 13.2.3.1-1). A media time that the presentation does not have is not accessible: the Media Session
    // Handler is notified of the error and the player stays where it was ("the following actions are not carried out")
    @Test
    fun case_a5ba87dd2167_seekGoesToTheMediaTimeAndPlaysAndAnInaccessibleMediaTimeIsAnError() {
        player.attach(manifestUrl, ContentTypes.DASH)
        player.preload()
        showSubtitles()
        waitFor("have the timeline") { !exoPlayer().currentTimeline.isEmpty }
        player.seek(300_000L)
        assertEquals(MediaPlayerStates.PLAYING, player.getMediaPlayerState())
        assertTrue(exoPlayer().playWhenReady)
        assertTrue(exoPlayer().currentPosition >= 300_000L)
        player.pause()
        player.seek(700_000L)
        assertEquals("the presentation has 600 seconds", MediaPlayerStates.PAUSED, player.getMediaPlayerState())
        assertFalse(exoPlayer().playWhenReady)
        assertTrue(exoPlayer().currentPosition < 400_000L)
        val errors = mediaPlayerNotifications().filter { it.getString(SessionHandlerBundleKeys.EVENT) == MediaPlayerNotificationEvents.PLAYBACK_ERROR }
        assertEquals(listOf(MediaPlayerErrorReasons.ERROR_INACCESSIBLE_MEDIA_TIME), errors.map { it.getString(SessionHandlerBundleKeys.ERROR_REASON) })
    }

    // TS 26.512 clause 13.2.3.8: "The Media Player may be in any state." and "The reset() method is invoked on a Media Player instance to reset all information
    // related to the media." and "An application may use this method to terminate the playback of any media." In each of the states INITIALIZED, READY,
    // PRELOADED, PLAYING and PAUSED the playback is terminated, the current MPD is removed and the Media Player is INITIALIZED (table 13.2.3.1-1); the instance
    // is not destroyed, and the attach of another presentation after the reset has the manifest requested again
    @Test
    fun case_75db8a57a85f_f996ae40733f_ec3866f051c6_resetTerminatesThePlaybackAndRemovesTheMediaInAnyState() {
        val setups = listOf<Pair<String, () -> Unit>>(
            MediaPlayerStates.INITIALIZED to {},
            MediaPlayerStates.READY to { player.attach(manifestUrl, ContentTypes.DASH) },
            MediaPlayerStates.PRELOADED to { player.attach(manifestUrl, ContentTypes.DASH); player.preload() },
            MediaPlayerStates.PLAYING to { player.attach(manifestUrl, ContentTypes.DASH); player.preload(); player.play() },
            MediaPlayerStates.PAUSED to { player.attach(manifestUrl, ContentTypes.DASH); player.preload(); player.play(); player.pause() },
        )
        for ((state, setup) in setups) {
            setup()
            assertEquals(state, player.getMediaPlayerState())
            player.reset()
            assertEquals("after a reset in $state", MediaPlayerStates.INITIALIZED, player.getMediaPlayerState())
            assertEquals(0, exoPlayer().mediaItemCount)
            assertEquals(Player.STATE_IDLE, exoPlayer().playbackState)
            assertFalse(player.hasActiveMediaItem())
            assertFalse(exoPlayer().isReleased)
        }
        settle()
        val before = manifestRequests()
        player.attach(manifestUrl, ContentTypes.DASH)
        player.preload()
        waitFor("request the manifest again") { manifestRequests() > before }
    }

    // TS 26.512 clause 13.2.3.8: "All open requests are cancelled." The player streams the media of the manifest; after the reset it asks for nothing more
    @Test
    fun case_75db8a57a85f_resetCancelsTheRequestsOfThePlayback() {
        player.attach(manifestUrl, ContentTypes.DASH)
        player.preload()
        showSubtitles()
        player.play()
        waitFor("request its media") { mediaRequests() > 0 }
        player.reset()
        settle()
        val atRest = requests.size
        settle()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(30))
        settle()
        assertEquals(atRest, requests.size)
    }

    // TS 26.512 clause 13.2.3.9: "The destroy() method is invoked on a Media Player instance to reset all information related to the media and the network." and
    // "If successful, the Media Player instance no longer exists once control has passed back from this method to the invoker." and "An application may use this
    // method to terminate the playback of any media clear and download related information." The player is released (it cannot be used again), the state is IDLE
    // (table 13.2.3.1-1), and "All open download requests are cancelled."
    @Test
    fun case_8abc7e0f2519_af22b6325a49_ce3c3491653b_destroyReleasesThePlayerCancelsTheRequestsAndTheStateIsIdle() {
        player.attach(manifestUrl, ContentTypes.DASH)
        player.preload()
        showSubtitles()
        player.play()
        waitFor("request its media") { mediaRequests() > 0 }
        player.destroy()
        assertTrue(exoPlayer().isReleased)
        assertEquals(MediaPlayerStates.IDLE, player.getMediaPlayerState())
        assertEquals(MediaPlayerStates.IDLE, player.getStatusInformation(StatusInformation.STATE))
        settle()
        val atRest = requests.size
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(30))
        settle()
        assertEquals(atRest, requests.size)
    }

    // TS 26.512 clause 13.2.6: "For a video that is playing twice as fast as the default playback, the playbackRate value should be 2.00." The status
    // information playbackRate is the speed of the player: 1.0 for the default playback and 2.0 for twice as fast
    @Test
    fun case_0f728adb4974_thePlaybackRateIsTheSpeedOfThePlayer() {
        assertEquals(1.0, player.getStatusInformation(StatusInformation.PLAYBACK_RATE) as Double, 0.0)
        exoPlayer().setPlaybackSpeed(2.0f)
        assertEquals(2.0, player.getStatusInformation(StatusInformation.PLAYBACK_RATE) as Double, 0.0)
    }

    // TS 26.512 clause 4.6.2: "The Media Player shall send an HTTP GET message to the 5GMSd AS including the URL of the Media Player Entry (3GP/MP4) resource."
    // The URL of an MP4 resource is given as the source with its content type (not DASH or HLS): it is requested with GET from the 5GMSd AS
    @Test
    fun case_a0e0ca0c9c76_theUrlOfAnMp4MediaPlayerEntryIsRequestedWithHttpGet() {
        player.attach(server.url("/clip.mp4").toString(), "video/mp4")
        player.preload()
        waitFor("request the resource") { requests.any { it.path == "/clip.mp4" } }
        val request = requests.first { it.path == "/clip.mp4" }
        assertEquals("GET", request.method)
        assertEquals("${server.hostName}:${server.port}", request.getHeader("Host"))
        assertEquals("the resource is not a manifest", 0, manifestRequests())
    }

    // TS 26.512 clause 13.2.3.2: "If the sessionId parameter is provided by the Media Session Handler at reference point M11d, the newly created Media Player
    // instance shall use this value in its further interactions, in particular the Notifications and Errors API (see clause 13.2.5) and the Status Information
    // (see clause 13.2.6)." and "If the sessionId parameter is omitted when the method is invoked by the 5GMSd-Aware Application at reference point M6d, the
    // newly created Media Player instance shall rely on the Media Session Handler assigning a media delivery session identifier as a side-effect of invoking the
    // method specified in clause 11.2.2.1 of TS 26.510 [56] at reference point M11d." The Media Session Handler assigns the identifier with the playback request;
    // the application calls the methods without one: the notifications and the requests of the Media Player cite the identifier that the Media Session Handler assigned
    @Test
    fun case_9ea4785ab2c0_c8bd6fa3bb78_d91eaf4a206d_theMediaPlayerUsesTheIdentifierThatTheMediaSessionHandlerAssigned() {
        val playbackRequest = PlaybackRequest(
            arrayListOf(EntryPoint(manifestUrl, ContentTypes.DASH, null)), ConsumptionRequest(), ArrayList(), "stream-1", mediaDeliverySessionIdentifier = "mds-assigned"
        )
        harness.send(SessionHandlerMessageTypes.TRIGGER_PLAYBACK, Bundle().apply { putParcelable("playbackRequest", playbackRequest) })
        showSubtitles()
        waitFor("request its media") { mediaRequests() >= 2 }
        player.seek(900_000L)
        val errors = mediaPlayerNotifications().filter { it.getString(SessionHandlerBundleKeys.EVENT) == MediaPlayerNotificationEvents.PLAYBACK_ERROR }
        assertEquals(listOf("mds-assigned"), errors.map { it.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER) })
        val sids = requests.filter { it.path!!.startsWith("/subs/") }.map { it.getHeader("CMCD-Session") }
        assertTrue(sids.toString(), sids.isNotEmpty() && sids.all { it == "sid=\"mds-assigned\"" })
    }
}
