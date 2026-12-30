package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerErrorReasons
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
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
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** The download and store function of the Media Player (TS 26.512 V19.3.0 clause 13.2.3.7A): what is stored, when it ends, its deadline and its expiry */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class MediaDownloadsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val events = LinkedBlockingQueue<String>()
    private val worker = Executors.newSingleThreadExecutor()
    private val scheduler = ScheduledThreadPoolExecutor(1)
    private var now = System.currentTimeMillis()
    private var useRealClock = true
    private val clock: () -> Long = { if (useRealClock) System.currentTimeMillis() else now }
    private lateinit var root: File
    private val opened = ArrayList<MediaDownloads>()

    private val listener = object : DownloadListener {
        override fun onStarted() { events.add("started") }
        override fun onCompleted(download: StoredDownload) { events.add("completed") }
        override fun onFailed(reason: String) { events.add("failed $reason") }
    }

    /** A job that stores a Media Entry Point and a media resource, and then waits for [release] */
    private class FakeEngine(val gate: CountDownLatch? = null, val failure: Throwable? = null) : DownloadEngine {
        val cancelled = CountDownLatch(1)
        val requests = ArrayList<DownloadRequest>()
        val sessions = ArrayList<String?>()

        override fun newJob(request: DownloadRequest, directory: File, sessionId: String?) = object : DownloadJob {
            override fun run() {
                requests.add(request)
                sessions.add(sessionId)
                File(directory, MediaDownloads.entryPointNameOf(request.url)).writeText("<MPD/>")
                File(directory, "v1").mkdirs()
                File(directory, "v1/seg1.m4s").writeText("media")
                gate?.let { if (!it.await(10, TimeUnit.SECONDS)) throw java.io.IOException("not released") }
                if (cancelled.count == 0L) throw InterruptedException()
                failure?.let { throw it }
            }

            override fun cancel() { cancelled.countDown(); gate?.countDown() }
        }
    }

    @Before
    fun setUp() {
        root = folder.newFolder("downloads")
    }

    @After
    fun tearDown() {
        opened.forEach { it.release() }
        worker.shutdownNow()
        scheduler.shutdownNow()
    }

    private fun downloads(engine: DownloadEngine = FakeEngine()): MediaDownloads =
        MediaDownloads(root, engine, scheduler, worker, Executor { it.run() }, listener, clock).also { opened.add(it) }

    private fun next(): String = events.poll(10, TimeUnit.SECONDS) ?: "nothing"

    private fun waitUntil(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition() && System.currentTimeMillis() < end) Thread.sleep(20)
    }

    // The download is started, stores the Media Entry Point and the media, and tells that it is complete; the URL that start() returns is the
    // Media Entry Point in local storage
    @Test
    fun case_9de43842651e_85137553f76f_aDownloadIsStoredAndTheListenerIsToldItsStartAndItsEnd() {
        val store = downloads()
        val local = store.start(DownloadRequest("http://example.com/dash/stream.mpd"), "sid-1")
        assertEquals("started", next())
        assertEquals("completed", next())
        waitUntil { !store.isDownloading() }
        assertFalse(store.isDownloading())
        val download = store.stored().single()
        assertEquals(local, download.localEntryPoint)
        assertTrue(local.startsWith("file://" + root.absolutePath))
        assertTrue(File(download.directory, "stream.mpd").isFile)
        assertEquals("http://example.com/dash/stream.mpd", download.sourceUrl)
        assertNotNull(store.find(Uri.parse(local)))
    }

    @Test
    fun case_9de43842651e_theEngineIsGivenTheRequestAndTheSessionIdentifier() {
        val engine = FakeEngine()
        val store = downloads(engine)
        store.start(DownloadRequest("http://example.com/dash/stream.mpd", listOf("1", "v2")), "sid-1")
        assertEquals("started", next())
        assertEquals("completed", next())
        assertEquals(listOf("1", "v2"), engine.requests.single().serviceComponents)
        assertEquals(listOf<String?>("sid-1"), engine.sessions)
    }

    // A second download is refused while one is in progress (one Media Player instance downloads one presentation)
    @Test
    fun case_9de43842651e_aSecondDownloadIsRefusedWhileOneIsInProgress() {
        val gate = CountDownLatch(1)
        val store = downloads(FakeEngine(gate))
        store.start(DownloadRequest("http://example.com/a.mpd"), null)
        assertEquals("started", next())
        assertThrows(IllegalStateException::class.java) { store.start(DownloadRequest("http://example.com/b.mpd"), null) }
        gate.countDown()
        assertEquals("completed", next())
    }

    // Table 13.2.5-2: the reason of the failure of a download is reported, and what was stored is removed
    @Test
    fun case_df7189cac84b_aFailureIsReportedWithItsReasonAndWhatWasStoredIsRemoved() {
        val store = downloads(FakeEngine(failure = DownloadFailure(MediaPlayerErrorReasons.ERROR_MEDIA_ENTRY_NOT_FOUND, "no MPD")))
        val local = store.start(DownloadRequest("http://example.com/dash/stream.mpd"), null)
        assertEquals("started", next())
        assertEquals("failed ERROR_MEDIA_ENTRY_NOT_FOUND", next())
        waitUntil { !store.isDownloading() }
        assertTrue(store.stored().isEmpty())
        assertFalse(File(Uri.parse(local).path!!).exists())
    }

    @Test
    fun case_df7189cac84b_aFailureThatNoReasonDescribesIsAnErrorOfTheMediaPlaybackPlatform() {
        val store = downloads(FakeEngine(failure = IllegalStateException("something")))
        store.start(DownloadRequest("http://example.com/dash/stream.mpd"), null)
        assertEquals("started", next())
        assertEquals("failed ERROR_MEDIA_PLAYBACK", next())
    }

    // The deadline is the time by which the acquisition is required to be complete: a download that is not complete then is removed
    @Test
    fun case_076664ef866f_aDownloadThatIsNotCompleteAtTheDeadlineIsRemovedAndReported() {
        val store = downloads(FakeEngine(CountDownLatch(1)))
        val local = store.start(DownloadRequest("http://example.com/dash/stream.mpd", deadline = Instant.now().plusMillis(300)), null)
        assertEquals("started", next())
        assertEquals("failed ERROR_DOWNLOAD_DEADLINE_MISSED", next())
        waitUntil { !store.isDownloading() }
        assertFalse(store.isDownloading())
        assertTrue(store.stored().isEmpty())
        assertFalse(File(Uri.parse(local).path!!).exists())
        assertNull(store.find(Uri.parse(local)))
    }

    @Test
    fun case_076664ef866f_aDownloadThatIsCompleteBeforeTheDeadlineIsKept() {
        val store = downloads()
        store.start(DownloadRequest("http://example.com/dash/stream.mpd", deadline = Instant.now().plusSeconds(3600)), null)
        assertEquals("started", next())
        assertEquals("completed", next())
        assertEquals(1, store.stored().size)
        assertTrue(store.stored().single().deadlineMs!! > System.currentTimeMillis())
    }

    // The expiry is the time by which the resources are required to be removed
    @Test
    fun case_026308bf7921_theResourcesAreRemovedAtTheExpiry() {
        val store = downloads()
        store.start(DownloadRequest("http://example.com/dash/stream.mpd", expiry = Instant.now().plusMillis(500)), null)
        assertEquals("started", next())
        assertEquals("completed", next())
        val download = store.stored().single()
        assertTrue(download.directory.exists())
        waitUntil { store.stored().isEmpty() && !download.directory.exists() }
        assertTrue(store.stored().isEmpty())
        assertFalse(download.directory.exists())
        assertNull(store.find(Uri.parse(download.localEntryPoint)))
    }

    @Test
    fun case_026308bf7921_aDownloadWithoutAnExpiryStays() {
        val store = downloads()
        store.start(DownloadRequest("http://example.com/dash/stream.mpd"), null)
        assertEquals("started", next())
        assertEquals("completed", next())
        store.purgeExpired()
        assertEquals(1, store.stored().size)
    }

    // The expiry holds across the restart of the process: what has expired is removed when the store is opened, what has not stays and is found
    @Test
    fun case_026308bf7921_whatHasExpiredIsRemovedWhenTheStoreIsOpenedAgain() {
        useRealClock = false
        val first = downloads()
        first.start(DownloadRequest("http://example.com/one/stream.mpd", expiry = Instant.ofEpochMilli(now + 1_000), background = true), null)
        assertEquals("started", next())
        assertEquals("completed", next())
        first.start(DownloadRequest("http://example.com/two/other.mpd", expiry = Instant.ofEpochMilli(now + 100_000)), null)
        assertEquals("started", next())
        assertEquals("completed", next())
        val shortLived = first.stored().first { it.sourceUrl.contains("/one/") }
        val longLived = first.stored().first { it.sourceUrl.contains("/two/") }
        first.release()
        now += 2_000
        val second = downloads()
        assertEquals(listOf(longLived.id), second.stored().map { it.id })
        assertFalse(shortLived.directory.exists())
        assertTrue(longLived.directory.exists())
        assertNotNull(second.find(Uri.parse(longLived.localEntryPoint)))
        assertNull(second.find(Uri.parse(shortLived.localEntryPoint)))
    }

    @Test
    fun case_026308bf7921_aDownloadThatWasNotCompleteIsRemovedWhenTheStoreIsOpenedAgain() {
        val leftOver = File(root, "left-over").also { it.mkdirs() }
        File(leftOver, "a.m4s").writeText("x")
        downloads()
        assertFalse(leftOver.exists())
    }

    // The value of the expiry shall be after the deadline, if present
    @Test
    fun case_478a5588d422_theExpiryIsRefusedWhenItIsNotAfterTheDeadline() {
        val deadline = Instant.parse("2027-01-01T10:00:00Z")
        assertThrows(IllegalArgumentException::class.java) { DownloadRequest("http://example.com/a.mpd", deadline = deadline, expiry = deadline) }
        assertThrows(IllegalArgumentException::class.java) { DownloadRequest("http://example.com/a.mpd", deadline = deadline, expiry = deadline.minusSeconds(1)) }
        assertEquals(deadline.plusSeconds(1), DownloadRequest("http://example.com/a.mpd", deadline = deadline, expiry = deadline.plusSeconds(1)).expiry)
        assertEquals(deadline, DownloadRequest("http://example.com/a.mpd", deadline = deadline).deadline)
        assertEquals(deadline, DownloadRequest("http://example.com/a.mpd", expiry = deadline).expiry)
    }

    // background: the content is required to be acquired using a Background Data Transfer; the flag stays with the download
    @Test
    fun case_ba1b848d933e_theBackgroundFlagIsGivenToTheEngineAndStaysWithTheDownload() {
        val engine = FakeEngine()
        val store = downloads(engine)
        store.start(DownloadRequest("http://example.com/dash/stream.mpd", background = true), null)
        assertEquals("started", next())
        assertEquals("completed", next())
        assertTrue(engine.requests.single().background)
        assertTrue(store.stored().single().background)
        store.release()
        assertTrue(downloads().stored().single().background)
    }

    // The application may cancel a download in progress (clause 5.7.8 of TS 26.501, step 28): what was stored is removed, nothing is reported as a failure
    @Test
    fun case_9de43842651e_theApplicationCancelsADownloadInProgress() {
        val store = downloads(FakeEngine(CountDownLatch(1)))
        val local = store.start(DownloadRequest("http://example.com/dash/stream.mpd"), null)
        assertEquals("started", next())
        store.cancelActive()
        waitUntil { !store.isDownloading() }
        assertFalse(store.isDownloading())
        assertTrue(store.stored().isEmpty())
        assertFalse(File(Uri.parse(local).path!!).exists())
        assertEquals("nothing", events.poll(300, TimeUnit.MILLISECONDS) ?: "nothing")
    }

    // The Media Entry Point in local storage keeps the name of the resource in the URL, so that its relative references keep their place
    @Test
    fun case_0a4c0c28c4c5_theLocalMediaEntryPointKeepsTheNameOfTheResource() {
        assertEquals("stream.mpd", MediaDownloads.entryPointNameOf("http://example.com/dash/stream.mpd?token=abc"))
        assertEquals("manifest.mpd", MediaDownloads.entryPointNameOf("http://example.com/dash/"))
    }

    @Test
    fun case_0a4c0c28c4c5_theLocalUrlsOfTheDownloadMapToTheUrlsItWasDownloadedFrom() {
        val directory = File(root, "abc")
        val download = StoredDownload("abc", directory, "http://example.com/dash/stream.mpd?token=t", "stream.mpd", false, null, null)
        assertEquals("http://example.com/dash/stream.mpd?token=t", download.sourceOf(Uri.parse(download.localEntryPoint)))
        assertEquals("http://example.com/dash/v1/seg1.m4s", download.sourceOf(Uri.fromFile(File(directory, "v1/seg1.m4s"))))
        assertNull(download.sourceOf(Uri.fromFile(File(root, "other/v1/seg1.m4s"))))
        assertNull(download.sourceOf(Uri.parse("http://example.com/dash/v1/seg1.m4s")))
    }

    // clause 13.2.3.8 discards what this Media Player instance downloaded and stored: a store that is opened again recovers the downloads of an earlier
    // instance from its index, and those are not the ones of this instance
    @Test
    fun case_discardOwnRemovesWhatThisStoreCompletedAndLeavesWhatAnEarlierOneStored() {
        val earlier = downloads()
        earlier.start(DownloadRequest("http://example.com/a/one.mpd"), null)
        waitUntil { earlier.stored().isNotEmpty() }
        val current = downloads()
        assertEquals(listOf("one.mpd"), current.stored().map { it.entryPointName })
        current.start(DownloadRequest("http://example.com/b/two.mpd"), null)
        waitUntil { current.stored().size == 2 }
        assertEquals(setOf("one.mpd", "two.mpd"), current.stored().map { it.entryPointName }.toSet())
        val own = current.stored().single { it.entryPointName == "two.mpd" }
        current.discardOwn()
        assertEquals(listOf("one.mpd"), current.stored().map { it.entryPointName })
        assertFalse("the resources of the download that this store completed are removed", own.directory.exists())
        assertTrue("the download of the earlier store stays", current.stored().single().directory.isDirectory)
    }
}
