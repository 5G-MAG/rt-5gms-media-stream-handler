package com.fivegmag.a5gmsmediastreamhandler.service

import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMediaTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerStates
import com.fivegmag.a5gmscommonlibrary.helpers.PlayerStatusItems
import com.fivegmag.a5gmscommonlibrary.helpers.PlayerStatusRequest
import com.fivegmag.a5gmscommonlibrary.helpers.ServiceOperationPointModes
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys as Keys
import com.fivegmag.a5gmscommonlibrary.helpers.StatusInformation
import com.fivegmag.a5gmscommonlibrary.helpers.TransportProtocols
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.AvailableServiceDescription
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.BitRateParameters
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.IExoPlayerAdapter
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.LatencyParameters
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.MediaSetting
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.PlaybackRateParameters
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.ServiceOperationPoint
import com.fivegmag.a5gmsmediastreamhandler.player.exoplayer.TransportConnectionStatus
import io.mockk.every
import io.mockk.mockk
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The answer of the Media Stream Handler to the query of the status of the Media Player at reference point M11d (TS 26.512 clause 12.2.1, item 1;
 * clause 13.2.6: "A separate set of Dynamic Status Information is provided for each active downlink media streaming session, indexed by its media
 * delivery session identifier"). The Media Player is a stand-in that gives the status information as the adapter API of M7d gives it; the real player
 * is used in PlayerStatusRealPlayerTest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class PlayerStatusResponderTest {
    private val player = mockk<IExoPlayerAdapter>(relaxed = true)
    private val responder = PlayerStatusResponder(player)

    private fun status(reply: Map<String, Any?>): Bundle = reply[Keys.PLAYER_STATUS] as Bundle

    private fun session(id: String?) = every { player.getMediaDeliverySessionId() } returns id

    private fun give(name: String, value: Any?) = every { player.getStatusInformation(name, any()) } returns value

    private fun ask(items: List<String> = emptyList(), session: String? = "mds-1", mediaType: String? = null) =
        responder.answer(PlayerStatusRequest(session, items, mediaType))

    // the answer names the media delivery session that it is for and says that the query was answered
    @Test
    fun case_4dd725b75a64_theAnswerNamesTheSessionAndSaysThatTheQueryWasAnswered() {
        session("mds-1")
        give(StatusInformation.STATE, MediaPlayerStates.PLAYING)
        val reply = ask(listOf(StatusInformation.STATE))
        assertEquals("mds-1", reply[Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER])
        assertEquals(true, reply[Keys.SUCCEEDED])
        assertNull(reply[Keys.ERROR_REASON])
    }

    // table 13.2.6-1: the state is a value of table 13.2.2-1, as the Media Player keeps it
    @Test
    fun case_4dd725b75a64_theStateIsTheStateOfTheMediaPlayerOfTable13221() {
        session("mds-1")
        for (state in listOf(
            MediaPlayerStates.IDLE, MediaPlayerStates.INITIALIZED, MediaPlayerStates.READY, MediaPlayerStates.PRELOADED, MediaPlayerStates.PLAYING,
            MediaPlayerStates.DOWNLOADING, MediaPlayerStates.PAUSED
        )) {
            give(StatusInformation.STATE, state)
            assertEquals(state, status(ask(listOf(StatusInformation.STATE))).getString(StatusInformation.STATE))
        }
    }

    // table 13.2.6-1: averageThroughput, bufferLength, liveLatency, mediaTime and playbackRate are floats; the state and the number are told apart by type
    @Test
    fun case_4dd725b75a64_theNumbersOfTheStatusAreWholeOrDecimalAsTheirItemsAre() {
        session("mds-1")
        give(StatusInformation.AVERAGE_THROUGHPUT, 2_500_000L)
        give(StatusInformation.BUFFER_LENGTH, 7.5)
        give(StatusInformation.LIVE_LATENCY, 3.25)
        give(StatusInformation.MEDIA_TIME, 41.0)
        give(StatusInformation.PLAYBACK_RATE, 1.0)
        give(StatusInformation.OPERATIVE_SERVICE_OPERATION_POINT, 2)
        val bundle = status(ask())
        assertEquals(2_500_000L, bundle.getLong(StatusInformation.AVERAGE_THROUGHPUT))
        assertEquals(7.5, bundle.getDouble(StatusInformation.BUFFER_LENGTH), 0.0)
        assertEquals(3.25, bundle.getDouble(StatusInformation.LIVE_LATENCY), 0.0)
        assertEquals(41.0, bundle.getDouble(StatusInformation.MEDIA_TIME), 0.0)
        assertEquals(1.0, bundle.getDouble(StatusInformation.PLAYBACK_RATE), 0.0)
        assertEquals(2L, bundle.getLong(StatusInformation.OPERATIVE_SERVICE_OPERATION_POINT))
    }

    // table 13.2.6-1: NaN is a value of bufferLength ("NaN is returned if an invalid type is requested, the presentation does not contain that type"), so it is delivered
    @Test
    fun case_4dd725b75a64_aBufferLengthOfNotANumberIsAValueAndIsDelivered() {
        session("mds-1")
        give(StatusInformation.BUFFER_LENGTH, Double.NaN)
        val reply = ask(listOf(StatusInformation.BUFFER_LENGTH), mediaType = MediaPlayerMediaTypes.VIDEO)
        assertTrue(status(reply).getDouble(StatusInformation.BUFFER_LENGTH).isNaN())
        assertEquals(emptyList<String>(), unavailableOf(reply))
    }

    @Suppress("UNCHECKED_CAST")
    private fun unavailableOf(reply: Map<String, Any?>): List<String> = (reply[Keys.PLAYER_STATUS_UNAVAILABLE_ITEMS] as List<String>?).orEmpty()

    // an item that the Media Player has no value for (liveLatency of a presentation that is not live) is named as not available, and the others are delivered
    @Test
    fun case_4dd725b75a64_anItemWithoutAValueIsNamedAsNotAvailableAndTheOthersAreDelivered() {
        session("mds-1")
        give(StatusInformation.LIVE_LATENCY, null)
        give(StatusInformation.MEDIA_TIME, 12.0)
        val reply = ask(listOf(StatusInformation.LIVE_LATENCY, StatusInformation.MEDIA_TIME))
        assertEquals(true, reply[Keys.SUCCEEDED])
        assertEquals(listOf(StatusInformation.LIVE_LATENCY), unavailableOf(reply))
        assertFalse(status(reply).containsKey(StatusInformation.LIVE_LATENCY))
        assertEquals(12.0, status(reply).getDouble(StatusInformation.MEDIA_TIME), 0.0)
    }

    // an item that the Media Player cannot read in its state (no player behind it yet) is named as not available; the Media Stream Handler does not fail
    @Test
    fun case_4dd725b75a64_anItemThatCannotBeReadInTheStateOfThePlayerIsNamedAsNotAvailable() {
        session("mds-1")
        every { player.getStatusInformation(StatusInformation.MEDIA_TIME, any()) } throws IllegalStateException("the player is not created")
        give(StatusInformation.STATE, MediaPlayerStates.IDLE)
        val reply = ask(listOf(StatusInformation.MEDIA_TIME, StatusInformation.STATE))
        assertEquals(true, reply[Keys.SUCCEEDED])
        assertEquals(listOf(StatusInformation.MEDIA_TIME), unavailableOf(reply))
        assertEquals(MediaPlayerStates.IDLE, status(reply).getString(StatusInformation.STATE))
    }

    // a value of a type that the item does not have is no value: the item is named as not available (and nothing is thrown at the Media Session Handler)
    @Test
    fun case_4dd725b75a64_aValueOfTheWrongTypeForTheItemIsNamedAsNotAvailable() {
        session("mds-1")
        give(StatusInformation.MEDIA_SETTING, "not a list")
        val reply = ask(listOf(StatusInformation.MEDIA_SETTING))
        assertEquals(listOf(StatusInformation.MEDIA_SETTING), unavailableOf(reply))
    }

    // the query names a session that this Media Player does not serve: the Media Session Handler is told that there is no such session, and gets no status
    @Test
    fun case_4dd725b75a64_aQueryForAnotherMediaDeliverySessionIsRefused() {
        session("mds-1")
        give(StatusInformation.STATE, MediaPlayerStates.PLAYING)
        val reply = ask(listOf(StatusInformation.STATE), session = "mds-2")
        assertEquals("mds-2", reply[Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER])
        assertEquals(false, reply[Keys.SUCCEEDED])
        assertEquals("no media delivery session [mds-2]", reply[Keys.ERROR_REASON])
        assertNull(reply[Keys.PLAYER_STATUS])
    }

    // a Media Player that serves no session answers no query: there is no status to be had before a media delivery session exists
    @Test
    fun case_4dd725b75a64_aMediaPlayerWithoutASessionRefusesEveryQuery() {
        session(null)
        val reply = ask(listOf(StatusInformation.STATE), session = "mds-1")
        assertEquals(false, reply[Keys.SUCCEEDED])
        assertEquals("no media delivery session [mds-1]", reply[Keys.ERROR_REASON])
    }

    // a query that names no media delivery session is refused, even by a Media Player that serves one
    @Test
    fun case_4dd725b75a64_aQueryWithoutASessionIsRefused() {
        session("mds-1")
        val reply = ask(listOf(StatusInformation.STATE), session = null)
        assertEquals(false, reply[Keys.SUCCEEDED])
        assertEquals("no media delivery session [null]", reply[Keys.ERROR_REASON])
        assertNull(reply[Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER])
    }

    // a query that names no item asks for all of them, and the Media Player is asked for each item of the table once
    @Test
    fun case_4dd725b75a64_aQueryThatNamesNoItemAsksTheMediaPlayerForEveryItemOfTheTable() {
        session("mds-1")
        val asked = ArrayList<String>()
        every { player.getStatusInformation(any(), any()) } answers { asked.add(firstArg()); null }
        val reply = ask()
        assertEquals(PlayerStatusItems.ALL, asked)
        assertEquals(PlayerStatusItems.ALL, unavailableOf(reply))
    }

    // a name that is not an item of the table is not asked of the Media Player: it is named as not available
    @Test
    fun case_4dd725b75a64_aNameThatIsNoItemOfTheTableIsNamedAsNotAvailableAndNotAskedOfThePlayer() {
        session("mds-1")
        val asked = ArrayList<String>()
        every { player.getStatusInformation(any(), any()) } answers { asked.add(firstArg()); MediaPlayerStates.READY }
        val reply = ask(listOf("bufferlength", StatusInformation.STATE))
        assertEquals(listOf(StatusInformation.STATE), asked)
        assertEquals(listOf("bufferlength"), unavailableOf(reply))
        assertEquals(true, reply[Keys.SUCCEEDED])
    }

    // the media type of the request is the parameter of the items that have one (table 13.2.6-1): the Media Player is asked with it
    @Test
    fun case_4dd725b75a64_theMediaTypeOfTheQueryIsGivenToTheMediaPlayer() {
        session("mds-1")
        val given = ArrayList<String?>()
        every { player.getStatusInformation(StatusInformation.BUFFER_LENGTH, any()) } answers { given.add(secondArg()); 4.0 }
        ask(listOf(StatusInformation.BUFFER_LENGTH), mediaType = MediaPlayerMediaTypes.AUDIO)
        ask(listOf(StatusInformation.BUFFER_LENGTH))
        assertEquals(listOf<String?>(MediaPlayerMediaTypes.AUDIO, null), given)
    }

    private fun json(reply: Map<String, Any?>, name: String): JSONArray = JSONArray(status(reply).getString(name))

    // the items that are arrays of objects travel as text of the JSON format; the properties of a transport connection status are those of table 13.2.6-3
    @Test
    fun case_4dd725b75a64_theTransportConnectionStatusesTravelWithThePropertiesOfTable13263() {
        session("mds-1")
        give(StatusInformation.TRANSPORT_CONNECTION_STATUSES, listOf(TransportConnectionStatus(listOf("v1", "a1"), TransportProtocols.TCP, 1)))
        val array = json(ask(listOf(StatusInformation.TRANSPORT_CONNECTION_STATUSES)), StatusInformation.TRANSPORT_CONNECTION_STATUSES)
        assertEquals(1, array.length())
        val connection = array.getJSONObject(0)
        assertEquals(listOf("v1", "a1"), (0 until connection.getJSONArray("componentIds").length()).map { connection.getJSONArray("componentIds").getString(it) })
        assertEquals("TRANSPORT_PROTOCOL_TCP", connection.getString("transportProtocol"))
        assertEquals(1, connection.getInt("numberOfActivePaths"))
    }

    // the properties of a Service Operation Point are those of table 13.2.6-2; a parameter that the manifest does not declare is left out
    @Test
    fun case_4dd725b75a64_theServiceOperationPointsTravelWithThePropertiesOfTable13262() {
        session("mds-1")
        val point = ServiceOperationPoint(
            "7", ServiceOperationPointModes.LIVE, 30000, 5000, LatencyParameters(3000, 6000, null), PlaybackRateParameters(1.04, 0.96),
            mapOf(MediaPlayerMediaTypes.VIDEO to BitRateParameters(4_000_000L, 6_000_000L, null)), mapOf("algorithm" to "throughput")
        )
        val bare = ServiceOperationPoint("8", ServiceOperationPointModes.VOD)
        give(StatusInformation.SERVICE_OPERATION_POINTS, listOf(point, bare))
        val array = json(ask(listOf(StatusInformation.SERVICE_OPERATION_POINTS)), StatusInformation.SERVICE_OPERATION_POINTS)
        assertEquals(2, array.length())
        val first = array.getJSONObject(0)
        assertEquals("7", first.getString("externalIdentifier"))
        assertEquals("live", first.getString("mode"))
        assertEquals(30000, first.getInt("maxBufferTime"))
        assertEquals(5000, first.getInt("switchBufferTime"))
        assertEquals(3000, first.getJSONObject("latency").getInt("target"))
        assertEquals(6000, first.getJSONObject("latency").getInt("max"))
        assertFalse(first.getJSONObject("latency").has("min"))
        assertEquals(1.04, first.getJSONObject("playbackRate").getDouble("max"), 0.0)
        assertEquals(0.96, first.getJSONObject("playbackRate").getDouble("min"), 0.0)
        assertEquals(4_000_000L, first.getJSONObject("bitRate").getJSONObject("video").getLong("target"))
        assertEquals(6_000_000L, first.getJSONObject("bitRate").getJSONObject("video").getLong("max"))
        assertFalse(first.getJSONObject("bitRate").getJSONObject("video").has("min"))
        assertEquals("throughput", first.getJSONObject("playerSpecificParameters").getString("algorithm"))
        val second = array.getJSONObject(1)
        assertEquals("vod", second.getString("mode"))
        for (absent in listOf("maxBufferTime", "switchBufferTime", "latency", "playbackRate", "bitRate", "playerSpecificParameters")) assertFalse(absent, second.has(absent))
    }

    // table 13.2.6-1: availableServiceDescriptions are the descriptions with an id to select them by, the configured ones or those of the manifest
    @Test
    fun case_4dd725b75a64_theAvailableServiceDescriptionsTravelWithTheirIdAndThePointThatTheManifestDeclares() {
        session("mds-1")
        val declared = ServiceOperationPoint("3", ServiceOperationPointModes.VOD)
        give(StatusInformation.AVAILABLE_SERVICE_DESCRIPTIONS, listOf(AvailableServiceDescription(3, declared), AvailableServiceDescription(9, null)))
        val array = json(ask(listOf(StatusInformation.AVAILABLE_SERVICE_DESCRIPTIONS)), StatusInformation.AVAILABLE_SERVICE_DESCRIPTIONS)
        assertEquals(3L, array.getJSONObject(0).getLong("id"))
        assertEquals("3", array.getJSONObject(0).getJSONObject("serviceOperationPoint").getString("externalIdentifier"))
        assertEquals(9L, array.getJSONObject(1).getLong("id"))
        assertFalse(array.getJSONObject(1).has("serviceOperationPoint"))
    }

    // table 13.2.6-1: the media settings are those of the Adaptation Sets that are selected, one for each media type
    @Test
    fun case_4dd725b75a64_theMediaSettingsTravelWithTheFormatOfTheTrackThatPlays() {
        session("mds-1")
        give(
            StatusInformation.MEDIA_SETTING,
            listOf(MediaSetting(MediaPlayerMediaTypes.VIDEO, "1", "v-1080", "video/mp4", "avc1.64001f", null, 4_000_000, 1920, 1080, 29.97f, null, null))
        )
        val setting = json(ask(listOf(StatusInformation.MEDIA_SETTING)), StatusInformation.MEDIA_SETTING).getJSONObject(0)
        assertEquals("video", setting.getString("mediaType"))
        assertEquals("1", setting.getString("adaptationSetId"))
        assertEquals("v-1080", setting.getString("representationId"))
        assertEquals("avc1.64001f", setting.getString("codecs"))
        assertEquals(1080, setting.getInt("height"))
        assertEquals(29.97, setting.getDouble("frameRate"), 0.0)
        assertFalse(setting.has("language"))
        assertFalse(setting.has("sampleRate"))
    }

    // the availableMediaOptions are the ids of the Adaptation Sets that can be selected; pathmetrics is an array of the blobs of the schemes
    @Test
    fun case_4dd725b75a64_theMediaOptionsAndThePathMetricsTravelAsArraysOfText() {
        session("mds-1")
        give(StatusInformation.AVAILABLE_MEDIA_OPTIONS, listOf("2", "3"))
        give(StatusInformation.PATH_METRICS, listOf(listOf("<QoeReport id=\"1\"/>", "<QoeReport id=\"2\"/>"), listOf("<Other/>")))
        val reply = ask(listOf(StatusInformation.AVAILABLE_MEDIA_OPTIONS, StatusInformation.PATH_METRICS))
        val options = json(reply, StatusInformation.AVAILABLE_MEDIA_OPTIONS)
        assertEquals(listOf("2", "3"), (0 until options.length()).map { options.getString(it) })
        val metrics = json(reply, StatusInformation.PATH_METRICS)
        assertEquals(2, metrics.length())
        assertEquals("<QoeReport id=\"2\"/>", metrics.getJSONArray(0).getString(1))
        assertEquals("<Other/>", metrics.getJSONArray(1).getString(0))
    }
}
