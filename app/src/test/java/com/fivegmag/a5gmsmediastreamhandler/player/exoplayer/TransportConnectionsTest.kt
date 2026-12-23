package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerStates
import com.fivegmag.a5gmscommonlibrary.helpers.StatusInformation
import com.fivegmag.a5gmscommonlibrary.helpers.TransportProtocols
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The status of the transport connections of reference point M4d (TS 26.512 V19.3.0 tables 13.2.6-3 and 13.2.6-4) and their notification (table 13.2.5-1) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class TransportConnectionsTest {
    private val changes = ArrayList<TransportConnectionStatus>()
    private val connections = TransportConnections { changes.add(it) }

    private fun tcp(vararg ids: String) = TransportConnectionStatus(ids.toList(), TransportProtocols.TCP, 1)

    // "Triggered when the status of a media transport connection changes, including its initial establishment."
    @Test
    fun case_4cab501c778e_theFirstRequestToAServerIsTheEstablishmentOfAConnection() {
        connections.requestStarted("https://cdn.example.com/live/stream.mpd", null)
        assertEquals(listOf(tcp()), changes)
        assertEquals(listOf(tcp()), connections.statuses())
    }

    // componentIds: which media presentation components the connection conveys (DASH Representation identifiers)
    @Test
    fun case_4cab501c778e_aRepresentationThatIsFirstRequestedChangesTheComponentsOfTheConnection() {
        connections.requestStarted("https://cdn.example.com/live/stream.mpd", null)
        connections.requestStarted("https://cdn.example.com/live/v1/seg1.m4s", "v1")
        connections.requestStarted("https://cdn.example.com/live/v1/seg2.m4s", "v1")
        connections.requestStarted("https://cdn.example.com/live/a1/seg1.m4s", "a1")
        assertEquals(listOf(tcp(), tcp("v1"), tcp("v1", "a1")), changes)
        assertEquals(listOf(tcp("v1", "a1")), connections.statuses())
    }

    // The same server, written differently, is the same connection; a server of another origin is another
    @Test
    fun case_4cab501c778e_eachOriginIsAConnectionOfItsOwn() {
        connections.requestStarted("https://CDN.example.com/a/seg1.m4s", "v1")
        connections.requestStarted("https://cdn.example.com:443/a/seg2.m4s", "v1")
        connections.requestStarted("https://cdn.example.com/a/seg3.m4s", "v1")
        connections.requestStarted("https://other.example.com/a/seg1.m4s", "v1")
        connections.requestStarted("http://cdn.example.com/a/seg1.m4s", "v1")
        assertEquals(3, connections.statuses().size)
        assertEquals(3, changes.size)
    }

    // The Media Player has the HTTP stack of the platform: TCP with one path (table 13.2.6-4)
    @Test
    fun case_90dd7e47ac56_theTransportProtocolIsTcpWithOnePath() {
        connections.requestStarted("https://cdn.example.com/live/stream.mpd", null)
        val status = connections.statuses().single()
        assertEquals("TRANSPORT_PROTOCOL_TCP", status.transportProtocol)
        assertEquals(1, status.numberOfActivePaths)
    }

    // What is not a request to a server is no connection: a file of the local storage
    @Test
    fun case_90dd7e47ac56_aFileOfTheLocalStorageIsNoConnection() {
        connections.requestStarted("file:///data/files/5gms-downloads/abc/stream.mpd", null)
        connections.requestStarted("not a url", null)
        assertTrue(changes.isEmpty())
        assertTrue(connections.statuses().isEmpty())
    }

    @Test
    fun case_90dd7e47ac56_theConnectionsOfAPresentationEndWithIt() {
        connections.requestStarted("https://cdn.example.com/live/stream.mpd", "v1")
        connections.clear()
        assertTrue(connections.statuses().isEmpty())
        changes.clear()
        connections.requestStarted("https://cdn.example.com/live/stream.mpd", null)
        assertEquals(listOf(tcp()), changes)
    }

    // The player reports each load with its URL and, for a media load, the Format of the Representation: its id
    @Test
    fun case_4cab501c778e_theLoadsOfThePlayerAreTheRequests() {
        val eventTime = mockk<AnalyticsListener.EventTime>(relaxed = true)
        fun load(url: String, format: Format?) = connections.onLoadStarted(
            eventTime,
            LoadEventInfo(1L, DataSpec(Uri.parse(url)), Uri.parse(url), emptyMap(), 0L, 0L, 0L),
            MediaLoadData(if (format == null) C.DATA_TYPE_MANIFEST else C.DATA_TYPE_MEDIA, C.TRACK_TYPE_UNKNOWN, format, C.SELECTION_REASON_UNKNOWN, null, 0L, 0L)
        )
        load("https://cdn.example.com/live/stream.mpd", null)
        load("https://cdn.example.com/live/v2/seg1.m4s", Format.Builder().setId("v2").build())
        assertEquals(listOf(tcp(), tcp("v2")), changes)
    }

    // The notification has the status as payload, and the status information has it
    @Test
    fun case_4cab501c778e_aChangeIsNotifiedWithTheStatusAndTheStatusInformationHasIt() {
        val player = mockk<androidx.media3.exoplayer.ExoPlayer>(relaxed = true)
        val adapter = ExoPlayerAdapter()
        fun set(name: String, value: Any?) = adapter.javaClass.getDeclaredField(name).also { it.isAccessible = true }.set(adapter, value)
        val notifications = ArrayList<MediaPlayerNotification>()
        set("playerInstance", player)
        set("notifier", MediaPlayerNotifier(player, { "sid" }) { notifications.add(it) })
        val tracker = adapter.javaClass.getDeclaredField("transportConnections").also { it.isAccessible = true }.get(adapter) as TransportConnections
        tracker.requestStarted("https://cdn.example.com/live/v1/seg1.m4s", "v1")
        assertEquals(
            listOf(MediaPlayerNotification(MediaPlayerNotificationEvents.TRANSPORT_CONNECTION_STATUS_CHANGED, "sid", null, tcp("v1"))),
            notifications
        )
        assertEquals(listOf(tcp("v1")), adapter.getStatusInformation(StatusInformation.TRANSPORT_CONNECTION_STATUSES))
        assertNull(notifications.single().errorReason)
        assertEquals(MediaPlayerStates.IDLE, adapter.getMediaPlayerState())
    }
}
