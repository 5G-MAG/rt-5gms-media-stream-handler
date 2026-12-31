package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMediaTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerStates
import com.fivegmag.a5gmscommonlibrary.helpers.PlayerStatusRequest
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys as Keys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.helpers.StatusInformation
import com.fivegmag.a5gmscommonlibrary.models.EntryPoint
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
import com.fivegmag.a5gmsmediastreamhandler.MediaSessionHandlerHarness
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The status of the Media Player that the Media Session Handler queries at reference point M11d (TS 26.512 clause 12.2.1, item 1: "The ability to query the
 * status of the Media Player at reference point M11d."), on the real Media3 player. The Media Session Handler is the stand-in of the harness: it sends the
 * query message and collects the reply. The 5GMSd AS is a MockWebServer; the presentation has a subtitle Adaptation Set for each of two languages, which
 * Media3 plays without a decoder of the device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class PlayerStatusRealPlayerTest {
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

    private val subtitles = """<?xml version="1.0"?><tt xmlns="http://www.w3.org/ns/ttml" xml:lang="en"><body><div><p begin="0s" end="1s">M11d</p></div></body></tt>"""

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

    private fun exoPlayer(): ExoPlayer = player.javaClass.getDeclaredField("playerInstance").also { it.isAccessible = true }.get(player) as ExoPlayer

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

    // the Media Session Handler triggers the playback of the media delivery session mds-1, as it does when the session is established
    private fun triggerPlayback() {
        val playbackRequest = PlaybackRequest(
            arrayListOf(EntryPoint(manifestUrl, ContentTypes.DASH, null)), ConsumptionRequest(), ArrayList(), "stream-1", mediaDeliverySessionIdentifier = "mds-1"
        )
        harness.send(SessionHandlerMessageTypes.TRIGGER_PLAYBACK, Bundle().apply { putParcelable("playbackRequest", playbackRequest) })
    }

    private fun waitForPlayback() {
        waitFor("process the manifest") { exoPlayer().currentTracks.groups.count { it.type == C.TRACK_TYPE_TEXT } >= 2 }
        waitFor("play") { player.getMediaPlayerState() == MediaPlayerStates.PLAYING }
    }

    // the Media Session Handler asks, and the Media Stream Handler answers it once: the reply that it received is returned
    private fun query(items: List<String> = emptyList(), session: String? = "mds-1", mediaType: String? = null): Bundle {
        val before = harness.sent(SessionHandlerMessageTypes.GET_PLAYER_STATUS_REPLY).size
        harness.send(SessionHandlerMessageTypes.GET_PLAYER_STATUS, Bundle().apply {
            for ((key, value) in PlayerStatusRequest(session, items, mediaType).toPayload()) {
                when (value) {
                    is String -> putString(key, value)
                    is List<*> -> putStringArrayList(key, ArrayList(value.map { it as String }))
                }
            }
        })
        val replies = harness.sent(SessionHandlerMessageTypes.GET_PLAYER_STATUS_REPLY)
        assertEquals("the Media Session Handler is answered once", before + 1, replies.size)
        return replies.last()
    }

    private fun statusOf(reply: Bundle): Bundle = reply.getBundle(Keys.PLAYER_STATUS)!!

    private fun array(reply: Bundle, name: String): List<String> {
        val json = JSONArray(statusOf(reply).getString(name)!!)
        return (0 until json.length()).map { json.get(it).toString() }
    }

    // TS 26.512 clause 12.2.1: "1) The ability to query the status of the Media Player at reference point M11d." The Media Session Handler queries the
    // Media Player that plays the media delivery session: every item of table 13.2.6-1 that the player has a value for is in the reply, with the state of the
    // Media Player of table 13.2.2-1, and the reply names the session that it is for
    @Test
    fun case_4dd725b75a64_theMediaSessionHandlerQueriesTheStatusOfThePlayingMediaPlayerAtM11d() {
        triggerPlayback()
        waitForPlayback()
        val reply = query()
        assertEquals("mds-1", reply.getString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
        assertTrue(reply.getBoolean(Keys.SUCCEEDED))
        val status = statusOf(reply)
        assertEquals(MediaPlayerStates.PLAYING, status.getString(StatusInformation.STATE))
        assertEquals(1.0, status.getDouble(StatusInformation.PLAYBACK_RATE), 0.0)
        assertTrue(status.getDouble(StatusInformation.MEDIA_TIME) >= 0.0)
        assertTrue(status.containsKey(StatusInformation.AVERAGE_THROUGHPUT))
        assertTrue(status.containsKey(StatusInformation.BUFFER_LENGTH))
        assertEquals(2, array(reply, StatusInformation.AVAILABLE_MEDIA_OPTIONS).size)
        assertTrue(status.containsKey(StatusInformation.MEDIA_SETTING))
        assertTrue("the Media Player has a transport connection to the 5GMSd AS", array(reply, StatusInformation.TRANSPORT_CONNECTION_STATUSES).isNotEmpty())
    }

    // table 13.2.6-1 lists thirteen items. A query that names none asks for all of them: the reply to it accounts for each of the thirteen exactly once, either
    // as a value of the status or by its name among the items that are not available, and for nothing else. The names are those of the table, written here
    // as the table has them (not taken from the item list of the product)
    @Test
    fun case_4dd725b75a64_aQueryThatNamesNoItemIsAnsweredForEachOfTheThirteenItemsOfTheTable() {
        val table = listOf(
            "state", "averageThroughput", "bufferLength", "liveLatency", "mediaSetting", "mediaTime", "playbackRate", "availableServiceDescriptions",
            "availableMediaOptions", "serviceOperationPoints", "operativeServiceOperationPoint", "pathmetrics", "transportConnectionStatuses"
        )
        assertEquals(13, table.size)
        triggerPlayback()
        waitForPlayback()
        val reply = query()
        assertTrue(reply.getBoolean(Keys.SUCCEEDED))
        val delivered = statusOf(reply).keySet().toList()
        val unavailable = reply.getStringArrayList(Keys.PLAYER_STATUS_UNAVAILABLE_ITEMS).orEmpty()
        assertTrue("the Media Player delivers values of the status: $delivered", delivered.isNotEmpty())
        assertTrue("liveLatency has no value for a presentation that is not live", "liveLatency" in unavailable)
        assertEquals("no item is both delivered and not available", emptySet<String>(), delivered.intersect(unavailable.toSet()))
        assertEquals(table.sorted(), (delivered + unavailable).sorted())
    }

    // table 13.2.6-1, state: "An enumerated value from table 13.2.2-1 indicating the current state of the Media Player." Whatever the Media3 player is
    // doing (it buffers while the Media Player is READY, PRELOADED or PLAYING), the state in the reply is the state of the Media Player of table 13.2.2-1
    // and the one that the Media Player keeps, never a value of the media platform (BUFFERING, ENDED, UNKNOWN)
    @Test
    fun case_4dd725b75a64_theStateInTheReplyIsAStateOfTable13221AndTheOneTheMediaPlayerKeeps() {
        val table = setOf(
            MediaPlayerStates.IDLE, MediaPlayerStates.INITIALIZED, MediaPlayerStates.READY, MediaPlayerStates.PRELOADED, MediaPlayerStates.PLAYING,
            MediaPlayerStates.DOWNLOADING, MediaPlayerStates.PAUSED
        )
        player.configureCmcd(emptyList(), "mds-1", null, emptyMap())
        val states = ArrayList<String>()
        fun observe() {
            val state = statusOf(query(listOf(StatusInformation.STATE))).getString(StatusInformation.STATE)!!
            assertEquals(player.getMediaPlayerState(), state)
            assertTrue("$state is no state of table 13.2.2-1", state in table)
            states.add(state)
        }
        observe()
        player.attach(manifestUrl, ContentTypes.DASH, "mds-1")
        observe()
        waitFor("process the manifest") { exoPlayer().currentTracks.groups.count { it.type == C.TRACK_TYPE_TEXT } >= 2 }
        player.play("mds-1")
        observe()
        waitFor("play") { player.getMediaPlayerState() == MediaPlayerStates.PLAYING }
        observe()
        player.pause("mds-1")
        observe()
        assertEquals(listOf(MediaPlayerStates.INITIALIZED, MediaPlayerStates.READY), states.take(2))
        assertEquals(MediaPlayerStates.PAUSED, states.last())
        assertTrue(MediaPlayerStates.PLAYING in states)
    }

    // a query that names items is answered with those items only
    @Test
    fun case_4dd725b75a64_aQueryThatNamesItemsIsAnsweredWithThoseItemsOnly() {
        triggerPlayback()
        waitForPlayback()
        val reply = query(listOf(StatusInformation.MEDIA_TIME, StatusInformation.STATE))
        assertEquals(setOf(StatusInformation.MEDIA_TIME, StatusInformation.STATE), statusOf(reply).keySet())
        assertFalse(reply.containsKey(Keys.PLAYER_STATUS_UNAVAILABLE_ITEMS))
    }

    // table 13.2.6-1, availableMediaOptions: the media type is the parameter; the Adaptation Sets of the subtitle type are those of the presentation and
    // there is none of the video type
    @Test
    fun case_4dd725b75a64_theMediaTypeOfTheQuerySelectsTheMediaOptions() {
        triggerPlayback()
        waitForPlayback()
        assertEquals(2, array(query(listOf(StatusInformation.AVAILABLE_MEDIA_OPTIONS), mediaType = MediaPlayerMediaTypes.SUBTITLE), StatusInformation.AVAILABLE_MEDIA_OPTIONS).size)
        assertEquals(emptyList<String>(), array(query(listOf(StatusInformation.AVAILABLE_MEDIA_OPTIONS), mediaType = MediaPlayerMediaTypes.VIDEO), StatusInformation.AVAILABLE_MEDIA_OPTIONS))
    }

    // the reply holds what the adapter API of M7d gives for the same items: the Media Session Handler sees the status that the application sees
    @Test
    fun case_4dd725b75a64_theReplyHoldsTheStatusThatTheApplicationGetsAtM7d() {
        triggerPlayback()
        waitForPlayback()
        val reply = query(listOf(StatusInformation.STATE, StatusInformation.PLAYBACK_RATE, StatusInformation.AVAILABLE_MEDIA_OPTIONS))
        assertEquals(player.getStatusInformation(StatusInformation.STATE), statusOf(reply).getString(StatusInformation.STATE))
        assertEquals(player.getStatusInformation(StatusInformation.PLAYBACK_RATE), statusOf(reply).getDouble(StatusInformation.PLAYBACK_RATE))
        @Suppress("UNCHECKED_CAST")
        assertEquals(player.getStatusInformation(StatusInformation.AVAILABLE_MEDIA_OPTIONS) as List<String>, array(reply, StatusInformation.AVAILABLE_MEDIA_OPTIONS))
    }

    // table 13.2.6-1, liveLatency: there is no latency measurement of a presentation that is not live, so the Media Player has no value; the item is named
    // as not available in the state, and the other items are delivered
    @Test
    fun case_4dd725b75a64_anItemThatThePlayerHasNoValueForInItsStateIsNamedAsNotAvailable() {
        triggerPlayback()
        waitForPlayback()
        val reply = query(listOf(StatusInformation.LIVE_LATENCY, StatusInformation.STATE))
        assertTrue(reply.getBoolean(Keys.SUCCEEDED))
        assertEquals(arrayListOf(StatusInformation.LIVE_LATENCY), reply.getStringArrayList(Keys.PLAYER_STATUS_UNAVAILABLE_ITEMS))
        assertFalse(statusOf(reply).containsKey(StatusInformation.LIVE_LATENCY))
        assertEquals(MediaPlayerStates.PLAYING, statusOf(reply).getString(StatusInformation.STATE))
    }

    // a name that is not an item of table 13.2.6-1 is named as not available; the items that are asked for with it are delivered
    @Test
    fun case_4dd725b75a64_aNameThatIsNoItemOfTheTableIsNamedAsNotAvailable() {
        triggerPlayback()
        waitForPlayback()
        val reply = query(listOf("bufferlength", StatusInformation.STATE))
        assertTrue(reply.getBoolean(Keys.SUCCEEDED))
        assertEquals(arrayListOf("bufferlength"), reply.getStringArrayList(Keys.PLAYER_STATUS_UNAVAILABLE_ITEMS))
        assertEquals(setOf(StatusInformation.STATE), statusOf(reply).keySet())
    }

    // table 13.2.6-1 is provided "for each active downlink media streaming session, indexed by its media delivery session identifier": the query for a
    // session that the Media Player does not serve is refused, with the identifier that it named and without a status
    @Test
    fun case_4dd725b75a64_aQueryForAnUnknownMediaDeliverySessionIsRefusedWithoutAStatus() {
        triggerPlayback()
        waitForPlayback()
        val reply = query(listOf(StatusInformation.STATE), session = "mds-other")
        assertEquals("mds-other", reply.getString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
        assertFalse(reply.getBoolean(Keys.SUCCEEDED))
        assertEquals("no media delivery session [mds-other]", reply.getString(Keys.ERROR_REASON))
        assertFalse(reply.containsKey(Keys.PLAYER_STATUS))
    }

    // a query that names no session is refused as well
    @Test
    fun case_4dd725b75a64_aQueryThatNamesNoMediaDeliverySessionIsRefused() {
        triggerPlayback()
        waitForPlayback()
        val reply = query(listOf(StatusInformation.STATE), session = null)
        assertFalse(reply.getBoolean(Keys.SUCCEEDED))
        assertNull(reply.getString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
        assertFalse(reply.containsKey(Keys.PLAYER_STATUS))
    }

    // before any media delivery session exists the Media Player has none to give a status for
    @Test
    fun case_4dd725b75a64_beforeAMediaDeliverySessionExistsEveryQueryIsRefused() {
        val reply = query(listOf(StatusInformation.STATE), session = "mds-1")
        assertFalse(reply.getBoolean(Keys.SUCCEEDED))
        assertEquals("no media delivery session [mds-1]", reply.getString(Keys.ERROR_REASON))
        assertFalse(reply.containsKey(Keys.PLAYER_STATUS))
    }
}
