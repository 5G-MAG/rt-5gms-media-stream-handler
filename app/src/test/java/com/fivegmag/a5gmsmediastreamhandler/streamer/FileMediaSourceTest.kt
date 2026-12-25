package com.fivegmag.a5gmsmediastreamhandler.streamer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A media source of files for the Media Streamer: the Media Streamer streams the objects of a media source to the 5GMSu AS (ProjectTrackers issues 20 and
 * 170, cases d63fc1ce76c4 and cbc4b7c24aa0: "Content can then be uplink streamed by the Media Streamer in the 5GMSu Client to the 5GMSu AS through
 * reference point M4u"), here without a capture device.
 */
class FileMediaSourceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun file(path: String, content: String) = folder.root.resolve(path).also { it.parentFile.mkdirs(); it.writeText(content) }

    private fun run(source: MediaSource, expected: Int): List<MediaObject> {
        val got = CopyOnWriteArrayList<MediaObject>()
        val done = CountDownLatch(expected)
        source.start { got.add(it); done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        source.stop()
        return got
    }

    @Test
    fun case_d63fc1ce76c4_theFilesAreGivenInTheOrderOfTheListWithTheirBytesAndMediaTypes() {
        val a = file("a/init.mp4", "INIT")
        val b = file("a/seg-1.m4s", "SEG1")
        val c = file("manifest.mpd", "<MPD/>")
        val got = run(FileMediaSource(listOf(FileMediaSource.Entry("a/init.mp4", a), FileMediaSource.Entry("a/seg-1.m4s", b), FileMediaSource.Entry("manifest.mpd", c))), 3)
        assertEquals(listOf("a/init.mp4", "a/seg-1.m4s", "manifest.mpd"), got.map { it.name })
        assertEquals(listOf("video/mp4", "video/mp4", "application/dash+xml"), got.map { it.contentType })
        assertArrayEquals("SEG1".toByteArray(), got[1].data)
    }

    @Test
    fun case_cbc4b7c24aa0_aMediaTypeThatTheCallerNamesIsUsedAndAnUnknownExtensionIsOctetStream() {
        val a = file("x.bin", "1")
        val b = file("y.dat", "2")
        val got = run(FileMediaSource(listOf(FileMediaSource.Entry("x.bin", a), FileMediaSource.Entry("y.dat", b, "audio/mp4"))), 2)
        assertEquals(listOf("application/octet-stream", "audio/mp4"), got.map { it.contentType })
    }

    @Test
    fun case_cbc4b7c24aa0_aDirectoryIsSentInitializationSegmentFirstThenByNumber() {
        file("seg-10.m4s", "10")
        file("seg-2.m4s", "2")
        file("video/init.mp4", "I")
        file("seg-1.m4s", "1")
        val got = run(FileMediaSource.fromDirectory(folder.root), 4)
        assertEquals(listOf("video/init.mp4", "seg-1.m4s", "seg-2.m4s", "seg-10.m4s"), got.map { it.name })
    }

    @Test
    fun case_cbc4b7c24aa0_afterStopNoMoreObjectsAreGiven() {
        val files = (1..3).map { FileMediaSource.Entry("s$it.m4s", file("s$it.m4s", "$it")) }
        val source = FileMediaSource(files)
        val got = CopyOnWriteArrayList<MediaObject>()
        val first = CountDownLatch(1)
        source.start { got.add(it); first.countDown(); source.stop() }
        assertTrue(first.await(5, TimeUnit.SECONDS))
        Thread.sleep(200)
        assertEquals(1, got.size)
    }

    @Test
    fun case_cbc4b7c24aa0_aFileThatCannotBeReadEndsTheSourceInsteadOfLeavingAGap() {
        val a = file("a.m4s", "A")
        val c = file("c.m4s", "C")
        val source = FileMediaSource(listOf(FileMediaSource.Entry("a.m4s", a), FileMediaSource.Entry("b.m4s", folder.root.resolve("missing")), FileMediaSource.Entry("c.m4s", c)))
        val got = CopyOnWriteArrayList<MediaObject>()
        source.start { got.add(it) }
        Thread.sleep(300)
        assertEquals(listOf("a.m4s"), got.map { it.name })
    }
}
