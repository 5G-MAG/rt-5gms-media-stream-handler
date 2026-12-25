package com.fivegmag.a5gmsmediastreamhandler.streamer

import java.io.File

/**
 * A [MediaSource] of already encoded and encapsulated media objects that are files: the Media Streamer streams them to the 5GMSu AS through the Media
 * Upstream Client as it does the objects of a camera and an encoder, so that a contribution can be made, and tested, without a capture device (for
 * example a recording, or the initialization segment and the media segments that another encoder wrote). The files are given in the order in which they are
 * to be sent; each is read when its turn comes, on a thread of its own (the sink is called from that thread). The source never changes the bytes: no
 * encoding or capture is done here.
 *
 * Implementation choice (the specification is silent): the media type of an object that the caller did not name is taken from the extension of its name
 * ([contentTypeOf]), and [fromDirectory] orders the files by their path with the numbers in them compared as numbers (init.mp4 before seg-2.m4s before
 * seg-10.m4s: the names are compared in lower case and the initialization segment, a name that starts with "init", comes first).
 */
class FileMediaSource(private val entries: List<Entry>) : MediaSource {
    /** The file [file] as the object [name] below the Media Streamer Entry; [contentType] null: from the extension of the name */
    class Entry(val name: String, val file: File, val contentType: String? = null)

    @Volatile
    private var generation = 0
    private var worker: Thread? = null

    @Synchronized
    override fun start(sink: (MediaObject) -> Unit) {
        val mine = ++generation
        worker = Thread {
            for (entry in entries) {
                if (mine != generation) return@Thread
                val media = try {
                    MediaObject(entry.name, entry.contentType ?: contentTypeOf(entry.name), entry.file.readBytes())
                } catch (e: Exception) {
                    // a file that cannot be read ends the source: the objects after it would leave a gap in the contribution
                    return@Thread
                }
                if (mine != generation) return@Thread
                sink(media)
            }
        }.also { it.isDaemon = true; it.start() }
    }

    @Synchronized
    override fun stop() {
        generation++
        worker = null
    }

    companion object {
        /** The media types of the objects of a DASH or HLS contribution by their extension; any other extension is application/octet-stream */
        private val TYPES = mapOf(
            "mpd" to "application/dash+xml",
            "m3u8" to "application/vnd.apple.mpegurl",
            "mp4" to "video/mp4",
            "m4s" to "video/mp4",
            "cmfv" to "video/mp4",
            "m4v" to "video/mp4",
            "m4a" to "audio/mp4",
            "cmfa" to "audio/mp4",
            "webm" to "video/webm",
            "vtt" to "text/vtt",
            "ts" to "video/mp2t"
        )

        fun contentTypeOf(name: String): String = TYPES[name.substringAfterLast('.', "").lowercase()] ?: "application/octet-stream"

        /** The files below [directory] (not the directories), named by their path relative to it with '/', in the order described above */
        fun fromDirectory(directory: File, contentType: String? = null): FileMediaSource {
            val root = directory.canonicalFile
            val entries = root.walkTopDown().filter { it.isFile }
                .map { Entry(it.relativeTo(root).invariantSeparatorsPath, it, contentType) }
                .sortedWith(compareBy<Entry>({ !it.name.substringAfterLast('/').lowercase().startsWith("init") }).thenComparator { a, b -> natural(a.name, b.name) })
                .toList()
            return FileMediaSource(entries)
        }

        private val NUMBER = Regex("\\d+|\\D+")

        private fun natural(a: String, b: String): Int {
            val left = NUMBER.findAll(a.lowercase()).map { it.value }.toList()
            val right = NUMBER.findAll(b.lowercase()).map { it.value }.toList()
            for (i in 0 until minOf(left.size, right.size)) {
                val l = left[i]
                val r = right[i]
                val order = if (l[0].isDigit() && r[0].isDigit()) {
                    val x = l.trimStart('0')
                    val y = r.trimStart('0')
                    if (x.length != y.length) x.length - y.length else x.compareTo(y)
                } else {
                    l.compareTo(r)
                }
                if (order != 0) return order
            }
            return left.size - right.size
        }
    }
}
