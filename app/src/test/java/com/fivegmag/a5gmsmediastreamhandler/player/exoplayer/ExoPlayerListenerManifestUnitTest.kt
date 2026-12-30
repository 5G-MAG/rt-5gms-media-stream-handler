package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.ui.PlayerView
import com.fivegmag.a5gmsmediastreamhandler.controller.ManifestProcessedEvent
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.greenrobot.eventbus.EventBus
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The properties of the MPD that the Media Player processed are passed on once for each presentation that is attached: the manifest of a live presentation
 * is loaded again at each update and is not passed on again, and the manifest of the next presentation is passed on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class ExoPlayerListenerManifestUnitTest {
    private val player = mockk<ExoPlayer>(relaxed = true)
    private val bus = mockk<EventBus>(relaxed = true)
    private val time = mockk<AnalyticsListener.EventTime>(relaxed = true)
    private val listener = ExoPlayerListener(player, mockk<PlayerView>(relaxed = true), bus)

    private fun manifestLoaded() {
        every { player.currentManifest } returns mockk<DashManifest>(relaxed = true)
        listener.onTimelineChanged(time, 0)
    }

    @Test
    fun case_theManifestOfAPresentationIsPassedOnOnceWhateverTheNumberOfItsUpdates() {
        manifestLoaded()
        manifestLoaded()
        manifestLoaded()
        verify(exactly = 1) { bus.post(any<ManifestProcessedEvent>()) }
    }

    @Test
    fun case_theManifestOfTheNextPresentationIsPassedOnToo() {
        manifestLoaded()
        manifestLoaded()
        listener.newPlaybackSession()
        manifestLoaded()
        manifestLoaded()
        verify(exactly = 2) { bus.post(any<ManifestProcessedEvent>()) }
    }

    @Test
    fun case_aTimelineWithoutAManifestPassesNothingOn() {
        every { player.currentManifest } returns null
        listener.onTimelineChanged(time, 0)
        verify(exactly = 0) { bus.post(any<ManifestProcessedEvent>()) }
    }
}
