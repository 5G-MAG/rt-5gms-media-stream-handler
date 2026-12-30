package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerErrorReasons
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerNotificationEvents
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerStates
import com.fivegmag.a5gmscommonlibrary.helpers.StatusInformation
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** downloadAndStore() of the Media Player API (TS 26.512 V19.3.0 clause 13.2.3.7A and table 13.2.3.1-1): the state, the notifications and the checks of the adapter */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class ExoPlayerAdapterDownloadTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val player = mockk<ExoPlayer>(relaxed = true)
    private val adapter = ExoPlayerAdapter().also {
        set(it, "playerInstance", player)
        set(it, "playerListener", mockk<ExoPlayerListener>(relaxed = true))
    }
    private val notifications = ArrayList<MediaPlayerNotification>()
    private val worker = Executors.newSingleThreadExecutor()
    private val scheduler = ScheduledThreadPoolExecutor(1)
    private var gate: CountDownLatch? = null
    private var failure: Throwable? = null
    private var store: MediaDownloads? = null

    private fun set(target: Any, name: String, value: Any?) = target.javaClass.getDeclaredField(name).also { it.isAccessible = true }.set(target, value)

    private fun get(target: Any, name: String): Any? = target.javaClass.getDeclaredField(name).also { it.isAccessible = true }.get(target)

    private val engine = DownloadEngine { request, directory, _ ->
        object : DownloadJob {
            override fun run() {
                File(directory, MediaDownloads.entryPointNameOf(request.url)).writeText("<MPD/>")
                gate?.let { if (!it.await(10, TimeUnit.SECONDS)) throw java.io.IOException("not released") }
                failure?.let { throw it }
            }

            override fun cancel() { gate?.countDown() }
        }
    }

    private fun ready(state: String) {
        set(adapter, "notifier", MediaPlayerNotifier(player, { "sid" }) { notifications.add(it) })
        store = MediaDownloads(
            folder.newFolder(), engine, scheduler, worker, Executor { it.run() }, get(adapter, "downloadListener") as DownloadListener
        )
        set(adapter, "downloads", store)
        set(adapter, "mediaPlayerState", state)
    }

    @After
    fun tearDown() {
        store?.release()
        worker.shutdownNow()
        scheduler.shutdownNow()
    }

    private fun waitUntil(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition() && System.currentTimeMillis() < end) Thread.sleep(20)
    }

    private fun events() = notifications.map { it.event }

    // Table 13.2.3.1-1: downloadAndStore() has DOWNLOADING as the state after success; clause 13.2.3.7A: when the download completes the state is IDLE
    @Test
    fun case_a54ef4f0fc15_51caa4b89a83_theStateIsDownloadingUntilTheDownloadCompletesAndThenIdle() {
        ready(MediaPlayerStates.READY)
        gate = CountDownLatch(1)
        val local = adapter.downloadAndStore("http://example.com/dash/stream.mpd")
        assertEquals(MediaPlayerStates.DOWNLOADING, adapter.getMediaPlayerState())
        assertEquals(MediaPlayerStates.DOWNLOADING, adapter.getStatusInformation(StatusInformation.STATE))
        assertTrue(local.endsWith("/stream.mpd"))
        gate!!.countDown()
        waitUntil { adapter.getMediaPlayerState() == MediaPlayerStates.IDLE }
        assertEquals(MediaPlayerStates.IDLE, adapter.getMediaPlayerState())
        waitUntil { events().contains(MediaPlayerNotificationEvents.DOWNLOAD_COMPLETED) }
        assertEquals(listOf(MediaPlayerNotificationEvents.DOWNLOAD_STARTED, MediaPlayerNotificationEvents.DOWNLOAD_COMPLETED), events())
        assertTrue(notifications.all { it.mediaDeliverySessionId == "sid" && it.errorReason == null })
    }

    // "If in INITIALIZED state, the attach() method is invoked internally, passing the value of the urlOrMPD input parameter."
    @Test
    fun case_85137553f76f_inInitializedTheMediaEntryPointIsAttachedFirst() {
        ready(MediaPlayerStates.INITIALIZED)
        gate = CountDownLatch(1)
        val item = slot<MediaItem>()
        every { player.setMediaItem(capture(item)) } returns Unit
        adapter.downloadAndStore("http://example.com/dash/stream.mpd")
        assertEquals("http://example.com/dash/stream.mpd", item.captured.localConfiguration!!.uri.toString())
        assertEquals(MediaPlayerStates.DOWNLOADING, adapter.getMediaPlayerState())
        gate!!.countDown()
        waitUntil { adapter.getMediaPlayerState() == MediaPlayerStates.IDLE }
    }

    @Test
    fun case_85137553f76f_inReadyTheMediaThatIsAttachedStays() {
        ready(MediaPlayerStates.READY)
        adapter.downloadAndStore("http://example.com/dash/stream.mpd")
        verify(exactly = 0) { player.setMediaItem(any<MediaItem>()) }
        waitUntil { adapter.getMediaPlayerState() == MediaPlayerStates.IDLE }
    }

    // The pre-condition: the Media Player is in INITIALIZED or READY state
    @Test
    fun case_a54ef4f0fc15_inAnyOtherStateTheMethodIsRefusedAndNothingChanges() {
        for (state in listOf(MediaPlayerStates.IDLE, MediaPlayerStates.PRELOADED, MediaPlayerStates.PLAYING, MediaPlayerStates.PAUSED, MediaPlayerStates.DOWNLOADING)) {
            ready(state)
            assertThrows(IllegalStateException::class.java) { adapter.downloadAndStore("http://example.com/dash/stream.mpd") }
            assertEquals(state, adapter.getMediaPlayerState())
            assertTrue(notifications.isEmpty())
            assertTrue(store!!.stored().isEmpty())
            store!!.release()
        }
        verify(exactly = 0) { player.setMediaItem(any<MediaItem>()) }
    }

    // "The value of this parameter shall be after deadline, if present."
    @Test
    fun case_478a5588d422_anExpiryThatIsNotAfterTheDeadlineIsRefusedAndNothingChanges() {
        ready(MediaPlayerStates.INITIALIZED)
        val deadline = Instant.parse("2027-01-01T10:00:00Z")
        assertThrows(IllegalArgumentException::class.java) { adapter.downloadAndStore("http://example.com/dash/stream.mpd", deadline = deadline, expiry = deadline) }
        assertEquals(MediaPlayerStates.INITIALIZED, adapter.getMediaPlayerState())
        verify(exactly = 0) { player.setMediaItem(any<MediaItem>()) }
        assertTrue(notifications.isEmpty())
    }

    // The download ends unsuccessfully: DOWNLOAD_ERROR with an error reason of table 13.2.5-2, and the state is IDLE
    @Test
    fun case_df7189cac84b_aFailedDownloadIsNotifiedWithItsReasonAndTheStateIsIdle() {
        ready(MediaPlayerStates.READY)
        failure = DownloadFailure(MediaPlayerErrorReasons.ERROR_INVALID_MEDIA_ENTRY, "not an MPD")
        adapter.downloadAndStore("http://example.com/dash/stream.mpd")
        waitUntil { events().contains(MediaPlayerNotificationEvents.DOWNLOAD_ERROR) }
        assertEquals(listOf(MediaPlayerNotificationEvents.DOWNLOAD_STARTED, MediaPlayerNotificationEvents.DOWNLOAD_ERROR), events())
        assertEquals(MediaPlayerErrorReasons.ERROR_INVALID_MEDIA_ENTRY, notifications.last().errorReason)
        assertEquals(MediaPlayerStates.IDLE, adapter.getMediaPlayerState())
    }

    @Test
    fun case_076664ef866f_aDownloadThatMissesItsDeadlineIsNotifiedAsSuch() {
        ready(MediaPlayerStates.READY)
        gate = CountDownLatch(1)
        adapter.downloadAndStore("http://example.com/dash/stream.mpd", deadline = Instant.now().plusMillis(300))
        waitUntil { events().contains(MediaPlayerNotificationEvents.DOWNLOAD_ERROR) }
        assertEquals(MediaPlayerErrorReasons.ERROR_DOWNLOAD_DEADLINE_MISSED, notifications.last().errorReason)
        assertEquals(MediaPlayerStates.IDLE, adapter.getMediaPlayerState())
        assertTrue(store!!.stored().isEmpty())
    }

    // Clause 10.1A: all media requests cite the media delivery session identifier, those of a download too
    @Test
    fun case_df7189cac84b_everyRequestOfADownloadCitesTheMediaDeliverySessionIdentifier() {
        val spec = androidx.media3.datasource.DataSpec(android.net.Uri.parse("http://example.com/dash/stream.mpd"))
        assertEquals("sid=\"abc\"", ExoPlayerAdapter.withSessionIdentifierOnDownload(spec, "abc").httpRequestHeaders["CMCD-Session"])
        assertEquals(null, ExoPlayerAdapter.withSessionIdentifierOnDownload(spec, null).httpRequestHeaders["CMCD-Session"])
    }

    // The parameters of the method reach the download
    @Test
    fun case_ba1b848d933e_theParametersReachTheDownload() {
        ready(MediaPlayerStates.READY)
        val deadline = Instant.parse("2037-01-01T10:00:00Z")
        val expiry = Instant.parse("2037-02-01T10:00:00Z")
        adapter.downloadAndStore("http://example.com/dash/stream.mpd", listOf("1", "a1"), true, deadline, expiry)
        waitUntil { events().contains(MediaPlayerNotificationEvents.DOWNLOAD_COMPLETED) }
        val stored = store!!.stored().single()
        assertTrue(stored.background)
        assertEquals(deadline.toEpochMilli(), stored.deadlineMs)
        assertEquals(expiry.toEpochMilli(), stored.expiryMs)
    }

    // reset() ends playback and removes the media information: a download in progress is given up (clause 5.7.8 of TS 26.501, step 28)
    @Test
    fun case_a54ef4f0fc15_resetGivesUpTheDownloadInProgress() {
        ready(MediaPlayerStates.READY)
        gate = CountDownLatch(1)
        adapter.downloadAndStore("http://example.com/dash/stream.mpd")
        adapter.reset()
        waitUntil { !store!!.isDownloading() }
        assertEquals(MediaPlayerStates.INITIALIZED, adapter.getMediaPlayerState())
        assertTrue(store!!.stored().isEmpty())
        assertTrue(events().none { it == MediaPlayerNotificationEvents.DOWNLOAD_ERROR || it == MediaPlayerNotificationEvents.DOWNLOAD_COMPLETED })
    }

    // TS 26.512 clause 13.2.3.8: "Any media downloaded and stored in the 5GMSd Client by this Media Player instance is discarded."
    @Test
    fun case_resetDiscardsTheMediaThatThisMediaPlayerDownloadedAndStored() {
        ready(MediaPlayerStates.READY)
        adapter.downloadAndStore("http://example.com/dash/stream.mpd")
        waitUntil { store!!.stored().isNotEmpty() }
        val directory = store!!.stored().single().directory
        assertTrue(directory.isDirectory)
        adapter.reset()
        assertTrue(store!!.stored().isEmpty())
        assertFalse("the stored resources are removed", directory.exists())
        assertEquals(MediaPlayerStates.INITIALIZED, adapter.getMediaPlayerState())
    }

    // the end of a media delivery session stops the playback but keeps what was downloaded for later playback: it goes at its expiry
    @Test
    fun case_resetThatKeepsTheStoredMediaLeavesWhatWasDownloaded() {
        ready(MediaPlayerStates.READY)
        adapter.downloadAndStore("http://example.com/dash/stream.mpd")
        waitUntil { store!!.stored().isNotEmpty() }
        adapter.reset(null, false)
        assertEquals(1, store!!.stored().size)
        assertTrue(store!!.stored().single().directory.isDirectory)
        assertEquals(MediaPlayerStates.INITIALIZED, adapter.getMediaPlayerState())
    }

    // TS 26.512 clause 13.2.3.9: "Any unexpired media downloaded and stored in the 5GMSd Client by this Media Player instance is retained."
    @Test
    fun case_destroyRetainsTheUnexpiredMediaThatThisMediaPlayerDownloadedAndStored() {
        ready(MediaPlayerStates.READY)
        adapter.downloadAndStore("http://example.com/dash/stream.mpd", expiry = Instant.now().plusSeconds(3600))
        waitUntil { store!!.stored().isNotEmpty() }
        val directory = store!!.stored().single().directory
        adapter.destroy()
        assertTrue(directory.isDirectory)
    }
}
