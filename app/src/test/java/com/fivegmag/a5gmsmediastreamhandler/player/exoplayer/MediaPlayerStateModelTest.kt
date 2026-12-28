package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.fivegmag.a5gmscommonlibrary.helpers.ContentTypes
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerStates
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The state model of the Media Player (TS 26.512 clause 13.2.2, figure 13.2.2-1 and table 13.2.2-1) and the methods of the DASH streaming API that move it
 * (table 13.2.3.1-1). The Media Player is the adapter of the Media Stream Handler, driven by the calls that the 5GMSd-Aware Application makes at M7d; the
 * Media3 player under it is a stand-in here (the real one is used in MediaPlayerMethodsRealPlayerTest), because the state is the one of the Media Player
 * API and a network is not needed to move it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class MediaPlayerStateModelTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val player = mockk<ExoPlayer>(relaxed = true).also { every { it.currentTimeline } returns Timeline.EMPTY }
    private val worker = Executors.newSingleThreadExecutor()
    private val scheduler = ScheduledThreadPoolExecutor(1)
    private val gates = ArrayList<CountDownLatch>()
    private val stores = ArrayList<MediaDownloads>()
    private val manifestUrl = "http://example.com/dash/stream.mpd"

    private fun set(target: Any, name: String, value: Any?) = target.javaClass.getDeclaredField(name).also { it.isAccessible = true }.set(target, value)

    private fun get(target: Any, name: String): Any? = target.javaClass.getDeclaredField(name).also { it.isAccessible = true }.get(target)

    // a download that runs until its gate is opened (by the end of the test or by the cancel of the download), so that the Media Player is DOWNLOADING
    // for as long as a test needs it
    private fun heldEngine(): DownloadEngine {
        val gate = CountDownLatch(1)
        gates.add(gate)
        return DownloadEngine { request, directory, _ ->
            object : DownloadJob {
                override fun run() {
                    File(directory, MediaDownloads.entryPointNameOf(request.url)).writeText("<MPD/>")
                    gate.await(10, TimeUnit.SECONDS)
                }

                override fun cancel() = gate.countDown()
            }
        }
    }

    @After
    fun tearDown() {
        gates.forEach { it.countDown() }
        stores.forEach { it.release() }
        worker.shutdownNow()
        scheduler.shutdownNow()
    }

    // the Media Player of the application, with the stand-in of Media3 and a download that is held by the gate
    private fun withStandIns(adapter: ExoPlayerAdapter): ExoPlayerAdapter {
        set(adapter, "playerInstance", player)
        set(adapter, "playerListener", mockk<ExoPlayerListener>(relaxed = true))
        val store = MediaDownloads(folder.newFolder(), heldEngine(), scheduler, worker, Executor { it.run() }, get(adapter, "downloadListener") as DownloadListener)
        stores.add(store)
        set(adapter, "downloads", store)
        return adapter
    }

    // the Media Player that the application has just initialized: initialize() creates it, and what it makes ready for the next calls are the stand-ins
    private fun initialized(): ExoPlayerAdapter {
        val adapter = ExoPlayerAdapter()
        adapter.initialize(mockk<PlayerView>(relaxed = true), RuntimeEnvironment.getApplication())
        assertEquals(MediaPlayerStates.INITIALIZED, adapter.getMediaPlayerState())
        adapter.getPlayerInstance().release()
        (get(adapter, "downloads") as MediaDownloads).release()
        return withStandIns(adapter)
    }

    // the way that the application brings the Media Player to a state of the model, by calls of the API only
    private fun bringTo(adapter: ExoPlayerAdapter, target: String) {
        when (target) {
            MediaPlayerStates.INITIALIZED -> Unit
            MediaPlayerStates.READY -> adapter.attach(manifestUrl, ContentTypes.DASH)
            MediaPlayerStates.PRELOADED -> { bringTo(adapter, MediaPlayerStates.READY); adapter.preload() }
            MediaPlayerStates.PLAYING -> { bringTo(adapter, MediaPlayerStates.PRELOADED); adapter.play() }
            MediaPlayerStates.PAUSED -> { bringTo(adapter, MediaPlayerStates.PLAYING); adapter.pause() }
            MediaPlayerStates.DOWNLOADING -> adapter.downloadAndStore(manifestUrl)
            else -> throw IllegalArgumentException(target)
        }
        assertEquals("the way to $target", target, adapter.getMediaPlayerState())
    }

    private fun call(adapter: ExoPlayerAdapter, method: String) {
        when (method) {
            "attach" -> adapter.attach(manifestUrl, ContentTypes.DASH)
            "preload" -> adapter.preload()
            "play" -> adapter.play()
            "pause" -> adapter.pause()
            "seek" -> adapter.seek(1_000L)
            "downloadAndStore" -> adapter.downloadAndStore(manifestUrl)
            "reset" -> adapter.reset()
            "destroy" -> adapter.destroy()
            else -> throw IllegalArgumentException(method)
        }
    }

    // Table 13.2.3.1-1 lists the methods of the DASH streaming API with the state that each leaves after its success: every row, in the order of the table
    // in a session that goes through all of them (a download needs the INITIALIZED or the READY state, so it comes when the playback has been reset)
    @Test
    fun case_be7b6697c087_everyMethodOfTheTableLeavesTheStateThatTheTableGives() {
        val adapter = initialized()
        assertEquals(MediaPlayerStates.INITIALIZED, adapter.getMediaPlayerState())
        val rows = listOf(
            "attach" to MediaPlayerStates.READY, "preload" to MediaPlayerStates.PRELOADED, "play" to MediaPlayerStates.PLAYING,
            "pause" to MediaPlayerStates.PAUSED, "seek" to MediaPlayerStates.PLAYING, "reset" to MediaPlayerStates.INITIALIZED,
            "downloadAndStore" to MediaPlayerStates.DOWNLOADING, "destroy" to MediaPlayerStates.IDLE
        )
        for ((method, after) in rows) {
            call(adapter, method)
            assertEquals("the state after $method()", after, adapter.getMediaPlayerState())
        }
    }

    // Figure 13.2.2-1: the transitions between the states, one per arrow that a call of the API makes. The arrows that the figure names attach(MPD), preload(MPD),
    // play(MPD) and seek(MPD, time) from INITIALIZED are the call with the source that attach() gives (the source is set in READY, which has the same arrows)
    @Test
    fun case_9fe14d5c4fac_theStateModelHasTheTransitionsOfTheFigure() {
        val figure = listOf(
            Triple(MediaPlayerStates.INITIALIZED, "attach", MediaPlayerStates.READY),
            Triple(MediaPlayerStates.INITIALIZED, "downloadAndStore", MediaPlayerStates.DOWNLOADING),
            Triple(MediaPlayerStates.INITIALIZED, "destroy", MediaPlayerStates.IDLE),
            Triple(MediaPlayerStates.READY, "reset", MediaPlayerStates.INITIALIZED),
            Triple(MediaPlayerStates.READY, "preload", MediaPlayerStates.PRELOADED),
            Triple(MediaPlayerStates.READY, "play", MediaPlayerStates.PLAYING),
            Triple(MediaPlayerStates.READY, "seek", MediaPlayerStates.PLAYING),
            Triple(MediaPlayerStates.READY, "downloadAndStore", MediaPlayerStates.DOWNLOADING),
            Triple(MediaPlayerStates.READY, "destroy", MediaPlayerStates.IDLE),
            Triple(MediaPlayerStates.PRELOADED, "reset", MediaPlayerStates.INITIALIZED),
            Triple(MediaPlayerStates.PRELOADED, "play", MediaPlayerStates.PLAYING),
            Triple(MediaPlayerStates.PRELOADED, "seek", MediaPlayerStates.PLAYING),
            Triple(MediaPlayerStates.PRELOADED, "destroy", MediaPlayerStates.IDLE),
            Triple(MediaPlayerStates.PLAYING, "seek", MediaPlayerStates.PLAYING),
            Triple(MediaPlayerStates.PLAYING, "pause", MediaPlayerStates.PAUSED),
            Triple(MediaPlayerStates.PLAYING, "reset", MediaPlayerStates.INITIALIZED),
            Triple(MediaPlayerStates.PLAYING, "destroy", MediaPlayerStates.IDLE),
            Triple(MediaPlayerStates.PAUSED, "play", MediaPlayerStates.PLAYING),
            Triple(MediaPlayerStates.PAUSED, "reset", MediaPlayerStates.INITIALIZED),
            Triple(MediaPlayerStates.PAUSED, "destroy", MediaPlayerStates.IDLE),
            Triple(MediaPlayerStates.DOWNLOADING, "destroy", MediaPlayerStates.IDLE),
        )
        for ((from, method, to) in figure) {
            val adapter = withStandIns(ExoPlayerAdapter())
            set(adapter, "mediaPlayerState", MediaPlayerStates.INITIALIZED)
            bringTo(adapter, from)
            call(adapter, method)
            assertEquals("$method() in $from", to, adapter.getMediaPlayerState())
        }
        // IDLE has one arrow, initialize(), which leads to INITIALIZED
        val destroyed = withStandIns(ExoPlayerAdapter())
        destroyed.destroy()
        assertEquals(MediaPlayerStates.IDLE, destroyed.getMediaPlayerState())
        destroyed.initialize(mockk<PlayerView>(relaxed = true), RuntimeEnvironment.getApplication())
        assertEquals(MediaPlayerStates.INITIALIZED, destroyed.getMediaPlayerState())
        destroyed.getPlayerInstance().release()
    }
}
