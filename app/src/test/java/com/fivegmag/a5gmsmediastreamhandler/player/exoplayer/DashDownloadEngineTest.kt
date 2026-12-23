package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerErrorReasons
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The download of a DASH presentation for later playback (TS 26.512 V19.3.0 clause 13.2.3.7A), against a server that is in the test: what is requested,
 * what is stored, and that the stored presentation plays without the network.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class DashDownloadEngineTest {
    @get:Rule
    val folder = TemporaryFolder()

    private class Request(val path: String, val sessionHeader: String?, val atMs: Long)

    private val requests = CopyOnWriteArrayList<Request>()
    private val missing = HashSet<String>()
    private lateinit var server: HttpServer
    private lateinit var base: String
    private var mpd = mpdOf()

    private fun segment(path: String) = "segment $path".toByteArray()

    /** One video Adaptation Set (id 1) with the Representations v1 and v2, one audio Adaptation Set (id 2) with the Representation a1; three segments of one second */
    private fun mpdOf(availabilityStartTime: String? = null) = """<?xml version="1.0"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT3S" minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-on-demand:2011"${availabilityStartTime?.let { " availabilityStartTime=\"$it\"" } ?: ""}>
  <Period id="p1">
    <AdaptationSet id="1" contentType="video" mimeType="video/mp4">
      <SegmentTemplate timescale="1" duration="1" startNumber="1" initialization="${'$'}RepresentationID${'$'}/init.mp4" media="${'$'}RepresentationID${'$'}/seg${'$'}Number${'$'}.m4s"/>
      <Representation id="v1" bandwidth="500000" width="640" height="360" codecs="avc1.4d401e"/>
      <Representation id="v2" bandwidth="1000000" width="1280" height="720" codecs="avc1.4d401f"/>
    </AdaptationSet>
    <AdaptationSet id="2" contentType="audio" mimeType="audio/mp4" lang="en">
      <SegmentTemplate timescale="1" duration="1" startNumber="1" initialization="${'$'}RepresentationID${'$'}/init.mp4" media="${'$'}RepresentationID${'$'}/seg${'$'}Number${'$'}.m4s"/>
      <Representation id="a1" bandwidth="64000" codecs="mp4a.40.2"/>
    </AdaptationSet>
  </Period>
</MPD>""".toByteArray()

    private val resources = listOf("v1", "v2", "a1").flatMap { r -> listOf("$r/init.mp4") + (1..3).map { "$r/seg$it.m4s" } }

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/dash/") { exchange -> answer(exchange) }
        server.executor = Executors.newCachedThreadPool()
        server.start()
        base = "http://127.0.0.1:${server.address.port}/dash/"
    }

    @After
    fun tearDown() {
        server.stop(0)
        (server.executor as? java.util.concurrent.ExecutorService)?.shutdownNow()
    }

    private fun answer(exchange: HttpExchange) {
        val path = exchange.requestURI.path.removePrefix("/dash/")
        requests.add(Request(path, exchange.requestHeaders.getFirst("CMCD-Session"), System.currentTimeMillis()))
        val body = when {
            path in missing -> null
            path == "stream.mpd" -> mpd
            path in resources -> segment(path)
            else -> null
        }
        if (body == null) {
            exchange.sendResponseHeaders(404, -1)
        } else {
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.write(body)
        }
        exchange.close()
    }

    private fun upstream(sessionId: String? = "sid-1"): DataSource.Factory = ResolvingDataSource.Factory(DefaultHttpDataSource.Factory(), ResolvingDataSource.Resolver { spec ->
        ExoPlayerAdapter.withSessionIdentifierOnDownload(spec, sessionId)
    })

    private fun download(components: List<String> = emptyList(), url: String = base + "stream.mpd"): File {
        val directory = folder.newFolder()
        DashDownloadEngine(upstream()).newJob(DownloadRequest(url, components), directory, "sid-1").run()
        return directory
    }

    private fun requested() = requests.map { it.path }

    private fun failureOf(block: () -> Unit): DownloadFailure {
        try {
            block()
        } catch (e: DownloadFailure) {
            return e
        }
        fail("no DownloadFailure")
        throw IllegalStateException()
    }

    // The Media Entry Point is the MPD of the URL, requested through M4d and stored locally
    @Test
    fun case_df7189cac84b_theMediaEntryPointIsRequestedFromItsUrlAndStoredAsAFile() {
        val directory = download()
        assertEquals("stream.mpd", requested().first())
        assertArrayEquals(mpd, File(directory, "stream.mpd").readBytes())
    }

    // Every request of the download cites the media delivery session identifier (clause 10.1A)
    @Test
    fun case_df7189cac84b_everyRequestOfTheDownloadCitesTheSessionIdentifier() {
        download()
        assertTrue(requests.size > 1)
        assertTrue(requests.all { it.sessionHeader == "sid=\"sid-1\"" })
    }

    // "If omitted or empty, all Representations are downloaded."
    @Test
    fun case_85137553f76f_allRepresentationsAreDownloadedWhenNoServiceComponentIsNamed() {
        download()
        assertEquals(resources.toSet(), requested().filter { it != "stream.mpd" }.toSet())
    }

    // "A list of MPEG-DASH Adaptation Set and Representation identifiers to be downloaded."
    @Test
    fun case_85137553f76f_anAdaptationSetIdentifierSelectsAllItsRepresentations() {
        download(listOf("1"))
        assertEquals((resources.filter { it.startsWith("v1/") || it.startsWith("v2/") }).toSet(), requested().filter { it != "stream.mpd" }.toSet())
    }

    @Test
    fun case_85137553f76f_aRepresentationIdentifierSelectsThatRepresentation() {
        download(listOf("a1", "v2"))
        assertEquals((resources.filter { it.startsWith("a1/") || it.startsWith("v2/") }).toSet(), requested().filter { it != "stream.mpd" }.toSet())
    }

    @Test
    fun case_85137553f76f_anIdentifierThatMatchesNothingIsContentThatCannotBeLocated() {
        val failure = failureOf { download(listOf("nothing")) }
        assertEquals(MediaPlayerErrorReasons.ERROR_CONTENT_NOT_FOUND, failure.reason)
        assertEquals(listOf("stream.mpd"), requested())
    }

    // The media resources are downloaded no earlier than the availability start time indicated in the presentation manifest
    @Test
    fun case_85137553f76f_theMediaIsDownloadedNoEarlierThanTheAvailabilityStartTime() {
        val start = System.currentTimeMillis() + 800
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").also { it.timeZone = TimeZone.getTimeZone("UTC") }
        mpd = mpdOf(format.format(Date(start)))
        download()
        val media = requests.filter { it.path != "stream.mpd" }
        assertTrue(media.isNotEmpty())
        assertTrue("a media resource was requested ${start - media.minOf { it.atMs }} ms before the availability start time", media.all { it.atMs >= start - 20 })
    }

    // Table 13.2.5-2: the reasons of the failures
    @Test
    fun case_df7189cac84b_anMpdThatIsNotThereIsAMediaEntryPointThatWasNotFound() {
        missing.add("stream.mpd")
        assertEquals(MediaPlayerErrorReasons.ERROR_MEDIA_ENTRY_NOT_FOUND, failureOf { download() }.reason)
    }

    @Test
    fun case_df7189cac84b_anMpdThatIsNotValidIsAnInvalidMediaEntry() {
        mpd = "this is not an MPD".toByteArray()
        assertEquals(MediaPlayerErrorReasons.ERROR_INVALID_MEDIA_ENTRY, failureOf { download() }.reason)
    }

    @Test
    fun case_df7189cac84b_aSegmentThatIsNotThereIsContentThatWasNotFound() {
        missing.add("v1/seg2.m4s")
        assertEquals(MediaPlayerErrorReasons.ERROR_CONTENT_NOT_FOUND, failureOf { download() }.reason)
    }

    // "The downloaded media asset can be played back by passing this URL to the methods": the local Media Entry Point and the media it references
    // are read from the storage, with the server gone
    @Test
    fun case_0a4c0c28c4c5_theDownloadedPresentationIsReadFromTheLocalStorageWithoutTheNetwork() {
        val root = folder.newFolder("store")
        val events = LinkedBlockingQueue<String>()
        val worker = Executors.newSingleThreadExecutor()
        val scheduler = ScheduledThreadPoolExecutor(1)
        val store = MediaDownloads(root, DashDownloadEngine(upstream()), scheduler, worker, java.util.concurrent.Executor { it.run() }, object : DownloadListener {
            override fun onStarted() { events.add("started") }
            override fun onCompleted(download: StoredDownload) { events.add("completed") }
            override fun onFailed(reason: String) { events.add("failed $reason") }
        })
        try {
            val local = store.start(DownloadRequest(base + "stream.mpd"), "sid-1")
            assertEquals("started", events.poll(10, TimeUnit.SECONDS))
            assertEquals("completed", events.poll(30, TimeUnit.SECONDS))
            server.stop(0)
            val network = RecordingSource()
            val source = DownloadedContentDataSource.Factory(store, { network }).createDataSource()
            assertArrayEquals(mpd, read(source, local))
            val directory = store.stored().single().directory
            assertArrayEquals(segment("v1/seg2.m4s"), read(source, Uri.fromFile(File(directory, "v1/seg2.m4s")).toString()))
            assertArrayEquals(segment("a1/init.mp4"), read(source, Uri.fromFile(File(directory, "a1/init.mp4")).toString()))
            assertTrue(network.opened.isEmpty())
            // a resource that was not downloaded is no resource of the download
            try {
                read(source, Uri.fromFile(File(directory, "v1/seg9.m4s")).toString())
                fail("a resource that was not downloaded was read")
            } catch (e: IOException) {
                // expected
            }
            // any other request goes to the network
            read(source, "http://example.com/live/stream.mpd")
            assertEquals(listOf("http://example.com/live/stream.mpd"), network.opened)
        } finally {
            store.release()
            worker.shutdownNow()
            scheduler.shutdownNow()
        }
    }

    // The player prepares the downloaded presentation from the local Media Entry Point: the MPD is read from the storage, the server is gone
    @Test
    fun case_0a4c0c28c4c5_thePlayerPreparesTheDownloadedPresentationFromTheLocalMediaEntryPoint() {
        val root = folder.newFolder("store")
        val events = LinkedBlockingQueue<String>()
        val worker = Executors.newSingleThreadExecutor()
        val scheduler = ScheduledThreadPoolExecutor(1)
        val store = MediaDownloads(root, DashDownloadEngine(upstream()), scheduler, worker, java.util.concurrent.Executor { it.run() }, object : DownloadListener {
            override fun onStarted() { events.add("started") }
            override fun onCompleted(download: StoredDownload) { events.add("completed") }
            override fun onFailed(reason: String) { events.add("failed $reason") }
        })
        try {
            val local = store.start(DownloadRequest(base + "stream.mpd"), "sid-1")
            assertEquals("started", events.poll(10, TimeUnit.SECONDS))
            assertEquals("completed", events.poll(30, TimeUnit.SECONDS))
            server.stop(0)
            val network = RecordingSource()
            val source = androidx.media3.exoplayer.dash.DashMediaSource.Factory(DownloadedContentDataSource.Factory(store, { network }))
                .createMediaSource(androidx.media3.common.MediaItem.Builder().setUri(local).setMimeType(androidx.media3.common.MimeTypes.APPLICATION_MPD).build())
            val timeline = java.util.concurrent.atomic.AtomicReference<androidx.media3.common.Timeline>()
            source.prepareSource({ _, refreshed -> timeline.set(refreshed) }, null, androidx.media3.exoplayer.analytics.PlayerId.UNSET)
            val end = System.currentTimeMillis() + 10_000
            while (timeline.get() == null && System.currentTimeMillis() < end) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                Thread.sleep(20)
            }
            val window = androidx.media3.common.Timeline.Window()
            assertEquals(3_000_000L, timeline.get().getWindow(0, window).durationUs)
            assertFalse(window.isDynamic)
            assertTrue(network.opened.isEmpty())
            source.releaseSource { _, _ -> }
        } finally {
            store.release()
            worker.shutdownNow()
            scheduler.shutdownNow()
        }
    }

    private class RecordingSource : DataSource {
        val opened = ArrayList<String>()
        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun open(dataSpec: DataSpec): Long {
            opened.add(dataSpec.uri.toString())
            return 0
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = -1
        override fun getUri(): Uri? = null
        override fun close() = Unit
    }

    private fun read(source: DataSource, url: String): ByteArray =
        androidx.media3.datasource.DataSourceInputStream(source, DataSpec(Uri.parse(url))).use { it.readBytes() }
}
