package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMessageTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerErrorReasons
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents
import com.fivegmag.a5gmscommonlibrary.helpers.PlayerStates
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What the Media Stream Handler tells the Media Session Handler at reference point M11d while the real Media3 player plays a presentation of a
 * MockWebServer: the state of the player, the properties of the manifest that it processed, and the notifications of the Media Player (the Service
 * Operation Point). The Media Session Handler is the stand-in of the harness, which collects what it receives.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class PlayerToSessionHandlerNotificationsTest {
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val harness = MediaSessionHandlerHarness().start().withRealPlayer()

    // the Service Descriptions 7 and 8 declare the Service Operation Points with the external reference identifiers 7 and 8 (neither has a Scope, so the
    // player applies the first); the Period has the subtitles that a player without a video decoder can play
    private val manifest = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011" mediaPresentationDuration="PT600S">
  <ServiceDescription id="7"><Latency target="3000"/></ServiceDescription>
  <ServiceDescription id="8"><Latency target="6000"/></ServiceDescription>
  <Period id="p1">
    <AdaptationSet id="2" contentType="text" mimeType="application/ttml+xml" lang="en">
      <Role schemeIdUri="urn:mpeg:dash:role:2011" value="main"/>
      <SegmentTemplate timescale="1" duration="2" startNumber="1" media="subs/${'$'}RepresentationID${'$'}/s${'$'}Number${'$'}.ttml"/>
      <Representation id="subs-en" bandwidth="1000"/>
    </AdaptationSet>
  </Period>
</MPD>"""

    private val subtitles = """<?xml version="1.0"?><tt xmlns="http://www.w3.org/ns/ttml" xml:lang="en"><body><div><p begin="0s" end="1s">M11d</p></div></body></tt>"""

    @After
    fun tearDown() {
        harness.stop()
        server.shutdown()
    }

    private fun exoPlayer(): ExoPlayer {
        val adapter = harness.adapter.getExoPlayerAdapter()
        return adapter.javaClass.getDeclaredField("playerInstance").also { it.isAccessible = true }.get(adapter) as ExoPlayer
    }

    // the manifest that the 5GMSd AS serves; null is that of the presentation of the test, and a response code is that of an AS that has no such resource
    private var servedManifest: String? = null
    private var manifestStatus = 200

    private fun serve() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.add(request)
                return when {
                    request.path!!.startsWith("/manifest.mpd") && manifestStatus != 200 -> MockResponse().setResponseCode(manifestStatus)
                    request.path!!.startsWith("/manifest.mpd") -> MockResponse().setBody(servedManifest ?: manifest).setHeader("Content-Type", "application/dash+xml")
                    request.path!!.startsWith("/subs/") -> MockResponse().setBody(subtitles).setHeader("Content-Type", "application/ttml+xml")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    // the Media Session Handler asks the Media Stream Handler to play: the message of reference point M11d
    private fun triggerPlayback() {
        serve()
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

    // the application shows the subtitles: the text track is selected as soon as the manifest has made it known, and the media is requested
    private fun playTheSubtitles() {
        val player = exoPlayer()
        waitFor("know a text track from the manifest") { player.currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT } }
        val group = player.currentTracks.groups.first { it.type == C.TRACK_TYPE_TEXT }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0)).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
        waitFor("request a media segment") { requests.any { it.path!!.startsWith("/subs/") } }
    }

    private fun playerNotifications(): List<Bundle> = harness.sent(MediaPlayerMessageTypes.MEDIA_PLAYER_NOTIFICATION)

    private fun events() = playerNotifications().map { it.getString(SessionHandlerBundleKeys.EVENT) }

    // TS 26.512 clause 13.2.5: "Table 13.2.5-1 provides a list of notification events that are provided by the Media Player to 5GMSd-Aware Applications at
    // reference point M7d and to the Media Session Handler at reference point M11d. Every notification and error event is disambiguated by a media delivery
    // session identifier." The player loads the manifest and can play: MANIFEST_LOADED ("Triggered when the manifest load is complete") and CAN_PLAY ("Sent when
    // enough data is available that the media can be played.") reach the Media Session Handler, each with the media delivery session; a presentation that
    // plays raises no PLAYBACK_ERROR
    @Test
    fun case_9c685cb63f36_theNotificationsOfThePlayerReachTheMediaSessionHandlerAtM11dWithTheMediaDeliverySessionAndAPlayablePresentationRaisesNoError() {
        triggerPlayback()
        playTheSubtitles()
        waitFor("send CAN_PLAY") { events().contains(MediaPlayerNotificationEvents.CAN_PLAY) }
        assertTrue(events().containsAll(listOf(MediaPlayerNotificationEvents.MANIFEST_LOADED, MediaPlayerNotificationEvents.CAN_PLAY)))
        assertTrue(playerNotifications().all { it.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER) == "mds-1" })
        assertFalse(events().contains(MediaPlayerNotificationEvents.PLAYBACK_ERROR))
    }

    // TS 26.512 table 13.2.5-1: "PLAYBACK_ERROR | Sent when an error occurs during media playback. The element's error attribute contains more information. |
    // Media delivery session identifier, Error reason (see table 13.2.5-2)." and table 13.2.5-2: "ERROR_MEDIA_ENTRY_NOT_FOUND | The Media Entry Point resource
    // requested by the Media Player could not be located." The 5GMSd AS has no manifest at the Media Entry Point: the Media Session Handler is sent the error
    // with the reason and the media delivery session
    @Test
    fun case_9c685cb63f36_anErrorOfThePlayerReachesTheMediaSessionHandlerAtM11dWithItsReasonAndTheMediaDeliverySession() {
        manifestStatus = 404
        triggerPlayback()
        waitFor("send PLAYBACK_ERROR") {
            // the player tries the manifest again after a delay: the clock of the main looper is moved on
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
            events().contains(MediaPlayerNotificationEvents.PLAYBACK_ERROR)
        }
        val error = playerNotifications().single { it.getString(SessionHandlerBundleKeys.EVENT) == MediaPlayerNotificationEvents.PLAYBACK_ERROR }
        assertEquals(MediaPlayerErrorReasons.ERROR_MEDIA_ENTRY_NOT_FOUND, error.getString(SessionHandlerBundleKeys.ERROR_REASON))
        assertEquals("mds-1", error.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
    }

    // TS 26.501 clause 5.13.2: "5e: The Media Player starts playback and informs the Media Session Handler by means of a suitable notification at reference
    // point M11d." The player buffers, becomes ready, plays and is stopped: the Media Session Handler is told each state, with the media delivery session
    // that is being played, in the order in which the player went through them
    @Test
    fun case_5f9bf60f93d9_thePlaybackStateIsSentToTheMediaSessionHandlerAtEachChangeOfThePlayerState() {
        triggerPlayback()
        playTheSubtitles()
        waitFor("become ready") { harness.sent(SessionHandlerMessageTypes.STATUS_MESSAGE).any { it.getString("playbackState") == PlayerStates.READY } }
        harness.adapter.getExoPlayerAdapter().stop()
        val states = harness.sent(SessionHandlerMessageTypes.STATUS_MESSAGE)
        assertEquals(listOf(PlayerStates.BUFFERING, PlayerStates.READY, PlayerStates.IDLE), states.map { it.getString("playbackState") }.distinct().filter { it != PlayerStates.PLAYING })
        assertTrue(states.all { it.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER) == "mds-1" })
    }

    // TS 26.501 clause 8.1: "25. Method calls and notifications: Supporting information about the 5GMS session is passed from the Media Stream Handler to the
    // Media Session Handler." The properties of the manifest that the player processed are one of them: the presentation of the test is static, 600 seconds
    // long, with a minimum buffer time of one second and one Period. TS 26.501 clause 5.7.4: "10: The Media Player notifies the Media Session Handler about the
    // MPD. The notification may contain parameters from the MPD." The notification is the one of the player that has processed the manifest
    @Test
    fun case_a485b093f8ac_6b1b82a1ea4b_7220defa3f99_thePropertiesOfTheProcessedManifestArePassedToTheMediaSessionHandler() {
        triggerPlayback()
        waitFor("have its manifest processed") { harness.sent(SessionHandlerMessageTypes.MANIFEST_NOTIFICATION).isNotEmpty() }
        val manifests = harness.sent(SessionHandlerMessageTypes.MANIFEST_NOTIFICATION)
        assertEquals(1, manifests.size)
        val notification = manifests.single()
        assertEquals("mds-1", notification.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
        assertFalse(notification.getBoolean(SessionHandlerBundleKeys.MPD_DYNAMIC, true))
        assertEquals(600_000L, notification.getLong(SessionHandlerBundleKeys.MPD_DURATION_MS))
        assertEquals(1_000L, notification.getLong(SessionHandlerBundleKeys.MPD_MIN_BUFFER_TIME_MS))
        assertEquals(1, notification.getInt(SessionHandlerBundleKeys.MPD_PERIOD_COUNT))
    }

    // TS 26.510 clause 5.4.3: "When such a change occurs (e.g., when the Media Access Function selects a different MPEG-DASH Representation), the Media
    // Access Function shall send a notification to the Media Session Handler at reference point M11 citing the external reference and target QoS parameters of
    // the new Service Operation Point." The manifest declares two Service Operation Points: the player applies the first and the Media Session Handler is told
    // its external reference; the application selects the second and the Media Session Handler is told that one. The notification of table 13.2.5-1 cites the
    // media delivery session and the external reference identifier of the point that is selected now
    @Test
    fun case_198b106bebb4_aChangeOfTheServiceOperationPointIsNotifiedToTheMediaSessionHandlerWithItsExternalReference() {
        triggerPlayback()
        waitFor("announce the first Service Operation Point") {
            playerNotifications().any { it.getString(SessionHandlerBundleKeys.EVENT) == MediaPlayerNotificationEvents.OPERATION_POINT_CHANGED }
        }
        harness.adapter.getExoPlayerAdapter().setServiceDescriptionId(8L)
        val changes = playerNotifications().filter { it.getString(SessionHandlerBundleKeys.EVENT) == MediaPlayerNotificationEvents.OPERATION_POINT_CHANGED }
        assertEquals(listOf("7", "8"), changes.map { it.getString(SessionHandlerBundleKeys.SERVICE_OPERATION_POINT_REFERENCE) })
        assertTrue(changes.all { it.getString(SessionHandlerBundleKeys.MEDIA_DELIVERY_SESSION_IDENTIFIER) == "mds-1" })
    }
}
