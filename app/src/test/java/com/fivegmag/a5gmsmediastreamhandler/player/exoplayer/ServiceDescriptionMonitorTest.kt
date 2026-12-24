package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerMediaTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents as Events
import com.fivegmag.a5gmscommonlibrary.helpers.ServiceOperationPointModes
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * SERVICE_DESCRIPTION_VIOLATED (TS 26.512 V19.3.0 table 13.2.5-1): "Provides notification that the service description parameters are currently not
 * met", with the parameters of the service description that are not met
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class ServiceDescriptionMonitorTest {
    private val player = mockk<ExoPlayer>(relaxed = true)
    private val notifications = ArrayList<MediaPlayerNotification>()
    private var point: ServiceOperationPoint? = null
    private var liveOffsetMs = C.TIME_UNSET
    private var speed = 1f
    private var tracks = Tracks.EMPTY

    private fun monitor(handler: Handler? = null) = ServiceDescriptionMonitor(player, { point }, { "sid-1" }, handler, 1000) { notifications.add(it) }

    init {
        every { player.currentLiveOffset } answers { liveOffsetMs }
        every { player.playbackParameters } answers { PlaybackParameters(speed) }
        every { player.currentTracks } answers { tracks }
    }

    private fun live(latency: LatencyParameters? = null, rate: PlaybackRateParameters? = null, bitRates: Map<String, BitRateParameters> = emptyMap()) =
        ServiceOperationPoint("sd-1", ServiceOperationPointModes.LIVE, latency = latency, playbackRate = rate, bitRates = bitRates)

    private fun group(mimeType: String, bitrate: Int) = Tracks.Group(
        TrackGroup(Format.Builder().setSampleMimeType(mimeType).setAverageBitrate(bitrate).build()), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true)
    )

    private fun unmet() = notifications.map { it.unmetParameters }

    // "the service description parameters are currently not met": the latency is above the maximum of the operative point or below its minimum
    @Test
    fun case_fbf33b7a4eb4_aLatencyOutsideTheLimitsIsNotifiedOnceForAsLongAsItLasts() {
        val monitor = monitor()
        point = live(latency = LatencyParameters(targetMs = 3000, maxMs = 5000, minMs = 1000))
        liveOffsetMs = 3000
        monitor.evaluate()
        assertTrue(notifications.isEmpty())
        liveOffsetMs = 6000
        monitor.evaluate()
        monitor.evaluate()
        assertEquals(listOf(listOf("latency.max")), unmet())
        assertEquals(Events.SERVICE_DESCRIPTION_VIOLATED, notifications[0].event)
        assertEquals("sid-1", notifications[0].mediaDeliverySessionId)
        liveOffsetMs = 500
        monitor.evaluate()
        assertEquals(listOf(listOf("latency.max"), listOf("latency.min")), unmet())
        liveOffsetMs = 3000
        monitor.evaluate()
        liveOffsetMs = 7000
        monitor.evaluate()
        assertEquals(listOf("latency.max"), unmet().last())
        assertEquals(3, notifications.size)
    }

    @Test
    fun case_fbf33b7a4eb4_aPlaybackRateOutsideTheLimitsIsNotMet() {
        val monitor = monitor()
        point = live(rate = PlaybackRateParameters(max = 1.1, min = 0.9))
        speed = 1.05f
        monitor.evaluate()
        assertTrue(notifications.isEmpty())
        speed = 1.5f
        monitor.onPlaybackParametersChanged(PlaybackParameters(speed))
        speed = 0.5f
        monitor.onPlaybackParametersChanged(PlaybackParameters(speed))
        assertEquals(listOf(listOf("playbackRate.max"), listOf("playbackRate.min")), unmet())
    }

    @Test
    fun case_fbf33b7a4eb4_aBitRateOutsideTheLimitsOfAMediaTypeOrOfAllIsNotMet() {
        val monitor = monitor()
        point = live(bitRates = mapOf(
            MediaPlayerMediaTypes.VIDEO to BitRateParameters(target = null, max = 2_000_000, min = 500_000),
            MediaPlayerMediaTypes.ALL to BitRateParameters(target = null, max = 2_100_000, min = null)
        ))
        tracks = Tracks(listOf(group(MimeTypes.VIDEO_H264, 1_000_000), group(MimeTypes.AUDIO_AAC, 128_000)))
        monitor.onTracksChanged(tracks)
        assertTrue(notifications.isEmpty())
        tracks = Tracks(listOf(group(MimeTypes.VIDEO_H264, 3_000_000), group(MimeTypes.AUDIO_AAC, 128_000)))
        monitor.onTracksChanged(tracks)
        assertEquals(listOf(listOf("bitRate.video.max", "bitRate.all.max")), unmet())
        tracks = Tracks(listOf(group(MimeTypes.VIDEO_H264, 300_000)))
        monitor.onTracksChanged(tracks)
        assertEquals(listOf("bitRate.video.min"), unmet().last())
    }

    // Without an operative service description there are no parameters to meet; a latency is a parameter of the live mode only
    @Test
    fun case_fbf33b7a4eb4_withoutAnOperativePointOrOutOfLiveModeNothingIsNotMet() {
        val monitor = monitor()
        liveOffsetMs = 60_000
        monitor.evaluate()
        point = ServiceOperationPoint("sd-1", ServiceOperationPointModes.VOD, latency = LatencyParameters(null, 5000, 1000))
        monitor.evaluate()
        point = live(latency = LatencyParameters(null, 5000, 1000))
        liveOffsetMs = C.TIME_UNSET
        monitor.evaluate()
        assertTrue(notifications.isEmpty())
    }

    // A new media starts again: a violation of it is a new one
    @Test
    fun case_fbf33b7a4eb4_aNewMediaIsNotifiedAgainForTheSameViolation() {
        val monitor = monitor()
        point = live(latency = LatencyParameters(null, 5000, null))
        liveOffsetMs = 6000
        monitor.evaluate()
        monitor.mediaReset()
        monitor.evaluate()
        assertEquals(2, notifications.size)
    }

    // The latency is checked while the media plays
    @Test
    fun case_fbf33b7a4eb4_theLatencyIsCheckedPeriodicallyWhileThePlayerPlays() {
        val handler = Handler(Looper.getMainLooper())
        val monitor = monitor(handler)
        point = live(latency = LatencyParameters(null, 5000, null))
        liveOffsetMs = 1000
        every { player.isPlaying } returns true
        monitor.onIsPlayingChanged(true)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(2500, TimeUnit.MILLISECONDS)
        assertTrue(notifications.isEmpty())
        liveOffsetMs = 9000
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(1100, TimeUnit.MILLISECONDS)
        assertEquals(listOf(listOf("latency.max")), unmet())
        every { player.isPlaying } returns false
        monitor.onIsPlayingChanged(false)
        liveOffsetMs = 1000
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(5000, TimeUnit.MILLISECONDS)
        liveOffsetMs = 9000
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(5000, TimeUnit.MILLISECONDS)
        assertEquals(1, notifications.size)
        monitor.release()
    }

    // The adapter that is initialized has the monitor registered at the player: a playback rate that the operative point does not allow reaches the listeners
    @Test
    fun case_fbf33b7a4eb4_theInitializedAdapterGivesTheViolationToItsListeners() {
        val adapter = ExoPlayerAdapter()
        adapter.initialize(mockk<androidx.media3.ui.PlayerView>(relaxed = true), org.robolectric.RuntimeEnvironment.getApplication())
        try {
            val received = ArrayList<MediaPlayerNotification>()
            adapter.addNotificationListener { received.add(it) }
            val points = adapter.javaClass.getDeclaredField("serviceOperationPoints").also { it.isAccessible = true }.get(adapter) as ServiceOperationPoints
            points.manifestLoaded(listOf(DeclaredServiceDescription(1, false, live(rate = PlaybackRateParameters(max = 1.1, min = 0.9)))))
            val real = adapter.javaClass.getDeclaredField("playerInstance").also { it.isAccessible = true }.get(adapter) as ExoPlayer
            real.setPlaybackParameters(PlaybackParameters(2f))
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val violations = received.filter { it.event == Events.SERVICE_DESCRIPTION_VIOLATED }
            assertEquals(1, violations.size)
            assertEquals(listOf("playbackRate.max"), violations[0].unmetParameters)
        } finally {
            adapter.destroy()
        }
    }
}
