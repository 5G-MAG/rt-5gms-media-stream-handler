package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMediaTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerStates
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The DASH client of the Media Stream Handler as a whole (TS 26.512 clause 13.2.1): the Media3 player downloads, processes and presents a Media Presentation
 * under the control of the 5GMSd-Aware Application at M7d or of the Media Session Handler at M11d, and the application configures the presentation,
 * receives notifications and queries the status. The 5GMSd AS is a MockWebServer; the presentation has a subtitle Adaptation Set for each of two languages,
 * which Media3 plays without a decoder of the device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class DashClientFunctionsRealPlayerTest {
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
    <AdaptationSet id="3" contentType="text" mimeType="application/ttml+xml" lang="de">
      <Role schemeIdUri="urn:mpeg:dash:role:2011" value="alternate"/>
      <SegmentTemplate timescale="1" duration="2" startNumber="1" media="subs/${'$'}RepresentationID${'$'}/s${'$'}Number${'$'}.ttml"/>
      <Representation id="subs-de" bandwidth="1000"/>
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

    private fun waitFor(what: String, found: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (found()) return
            Thread.sleep(50)
        }
        throw AssertionError("the Media Player did not $what; the requests were ${requests.map { it.path }}")
    }

    private fun waitForTheManifestToBeProcessed() = waitFor("process the manifest") { exoPlayer().currentTracks.groups.count { it.type == C.TRACK_TYPE_TEXT } >= 2 }

    private fun mediaRequests() = requests.filter { it.path!!.startsWith("/subs/") }

    // the viewer shows the subtitles of a language: the text track of that Adaptation Set is selected, and a player that is to play fetches its media
    private fun showSubtitles(language: String = "en") {
        val group = exoPlayer().currentTracks.groups.first { it.type == C.TRACK_TYPE_TEXT && it.getTrackFormat(0).language == language }
        exoPlayer().trackSelectionParameters = exoPlayer().trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0)).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
    }

    // the manifest was downloaded and processed (a track group for each Adaptation Set, with its language) and the media of the presentation is downloaded
    // and played: the player is in the playing state with the subtitles of the Adaptation Set that is selected
    private fun assertDownloadedProcessedAndPresented() {
        waitForTheManifestToBeProcessed()
        assertEquals(1, requests.count { it.path!!.startsWith("/manifest.mpd") })
        assertEquals(setOf("en", "de"), exoPlayer().currentTracks.groups.map { it.getTrackFormat(0).language }.toSet())
        showSubtitles()
        waitFor("download the media") { mediaRequests().isNotEmpty() }
        assertTrue(requests.indexOfFirst { it.path!!.startsWith("/manifest.mpd") } < requests.indexOfFirst { it.path!!.startsWith("/subs/") })
        waitFor("present the media") { exoPlayer().isPlaying }
    }

    // TS 26.512 clause 13.2.1: "The DASH client downloads, processes and presents a DASH Media Presentation under the control of a 5GMSd-Aware Application via
    // reference point M7d or of the Media Session Handler via reference point M11d." Under the control of the application at M7d: its calls of the Media Player
    // methods make the player download, process and present the presentation
    @Test
    fun case_f0606a6cff6d_theDashClientDownloadsProcessesAndPresentsAPresentationUnderTheControlOfTheApplicationAtM7d() {
        player.attach(manifestUrl, ContentTypes.DASH)
        player.preload()
        waitForTheManifestToBeProcessed()
        assertTrue("nothing is presented before the application says so", !exoPlayer().isPlaying)
        player.play()
        assertDownloadedProcessedAndPresented()
        assertEquals(MediaPlayerStates.PLAYING, player.getMediaPlayerState())
    }

    // Under the control of the Media Session Handler at M11d: its request to play makes the player do the same, without a call of the application
    @Test
    fun case_f0606a6cff6d_theDashClientDownloadsProcessesAndPresentsAPresentationUnderTheControlOfTheMediaSessionHandlerAtM11d() {
        val playbackRequest = PlaybackRequest(
            arrayListOf(EntryPoint(manifestUrl, ContentTypes.DASH, null)), ConsumptionRequest(), ArrayList(), "stream-1", mediaDeliverySessionIdentifier = "mds-1"
        )
        harness.send(SessionHandlerMessageTypes.TRIGGER_PLAYBACK, Bundle().apply { putParcelable("playbackRequest", playbackRequest) })
        assertDownloadedProcessedAndPresented()
        assertEquals(MediaPlayerStates.PLAYING, player.getMediaPlayerState())
    }

    private fun idOfTheAdaptationSetIn(language: String): String =
        exoPlayer().currentTracks.groups.first { it.type == C.TRACK_TYPE_TEXT && it.getTrackFormat(0).language == language }.mediaTrackGroup.id

    // TS 26.512 clause 13.2.1: "The 5GMSd-Aware Application may, in addition, configure the presentation of the media, receive notifications on events, or
    // query the internal status of the DASH Player, also supported through reference point M7d." and "Media Playback and Content Decryption Platform: plays
    // back CMAF-based media content according to the playback requirements in TS 26.511 [35]. It also provides status information as well as events that may
    // be provided through M7d." The application listens for the notifications, asks which Adaptation Sets it can select, selects the German subtitles
    // (configuration), and asks for the status: the Adaptation Set that plays is the one that it selected, the media time is a status of the player, and the
    // notifications of the events of the player have reached the application; the player then requests the media of the Adaptation Set that was selected
    @Test
    fun case_8bf772d7c3dd_98c7a639e5d1_theApplicationConfiguresThePresentationReceivesNotificationsAndQueriesTheStatusAtM7d() {
        val notifications = CopyOnWriteArrayList<MediaPlayerNotification>()
        player.addNotificationListener(object : MediaPlayerNotificationListener {
            override fun onNotification(notification: MediaPlayerNotification) {
                notifications.add(notification)
            }
        })
        player.attach(manifestUrl, ContentTypes.DASH)
        player.preload()
        waitForTheManifestToBeProcessed()
        waitFor("tell that the source is initialized") { notifications.any { it.event == MediaPlayerNotificationEvents.SOURCE_INITIALIZED } }

        @Suppress("UNCHECKED_CAST")
        val available = player.getStatusInformation(StatusInformation.AVAILABLE_MEDIA_OPTIONS) as List<String>
        val german = idOfTheAdaptationSetIn("de")
        assertTrue("the German subtitles are among the Adaptation Sets that can be selected: $available", german in available)

        player.setMediaSettings(listOf(MediaSettingSelection(MediaPlayerMediaTypes.SUBTITLE, german)))
        waitFor("select the Adaptation Set of the application") { (player.getStatusInformation(StatusInformation.MEDIA_SETTING) as List<*>).isNotEmpty() }
        @Suppress("UNCHECKED_CAST")
        val selected = (player.getStatusInformation(StatusInformation.MEDIA_SETTING) as List<MediaSetting>).single { it.mediaType == MediaPlayerMediaTypes.SUBTITLE }
        assertEquals(german, selected.adaptationSetId)
        assertEquals("subs-de", selected.representationId)
        assertEquals("de", selected.language)

        player.play()
        waitFor("download the media of the selected Adaptation Set") { mediaRequests().isNotEmpty() }
        assertTrue(mediaRequests().all { it.path!!.startsWith("/subs/subs-de/") })
        assertTrue(player.getStatusInformation(StatusInformation.MEDIA_TIME) is Double)
        assertEquals(MediaPlayerStates.PLAYING, player.getStatusInformation(StatusInformation.STATE))
    }
}
