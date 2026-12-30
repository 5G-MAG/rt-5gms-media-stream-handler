package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.net.Uri
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerErrorReasons
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * The input parameters of downloadAndStore() (TS 26.512 V19.3.0 clause 13.2.3.7A, table 13.2.3.7A-1). The media delivery session identifier is
 * that of the adapter, as for every method of it.
 */
data class DownloadRequest(
    val url: String,
    /** Adaptation Set and Representation identifiers; empty: all Representations */
    val serviceComponents: List<String> = emptyList(),
    /** Background Data Transfer: the Media Player acquires the content under the arrangement that the Media Session Handler made for it */
    val background: Boolean = false,
    val deadline: Instant? = null,
    val expiry: Instant? = null
) {
    init {
        require(deadline == null || expiry == null || expiry.isAfter(deadline)) { "The expiry shall be after the deadline" }
    }
}

/** A download that is complete and not yet expired; the resources are in [directory] until the expiry */
data class StoredDownload(
    val id: String,
    val directory: File,
    val sourceUrl: String,
    val entryPointName: String,
    val background: Boolean,
    val deadlineMs: Long?,
    val expiryMs: Long?
) {
    /** The Media Entry Point in local storage, to be passed to attach(), preload() or play() */
    val localEntryPoint: String get() = Uri.fromFile(File(directory, entryPointName)).toString()

    private val sourceBase: String get() = sourceUrl.substringBefore('?').substringBeforeLast('/') + "/"

    /** The URL at which the content of a local URL was downloaded; null for a URL that is not one of this download */
    fun sourceOf(local: Uri): String? {
        val path = local.encodedPath ?: return null
        val prefix = Uri.fromFile(directory).encodedPath + "/"
        if (!path.startsWith(prefix)) return null
        val relative = path.removePrefix(prefix)
        if (relative == entryPointName) return sourceUrl
        return sourceBase + relative + (local.encodedQuery?.let { "?$it" } ?: "")
    }
}

/** A download failed; the reason is one of table 13.2.5-2 */
class DownloadFailure(val reason: String, message: String, cause: Throwable? = null) : IOException(message, cause)

/** One download: run() blocks until it has stored everything in the directory (or throws DownloadFailure); cancel() makes run() stop */
interface DownloadJob {
    fun run()
    fun cancel()
}

fun interface DownloadEngine {
    fun newJob(request: DownloadRequest, directory: File, sessionId: String?): DownloadJob
}

/** What the application and the notifications of the Media Player learn about a download (clause 13.2.5: DOWNLOAD_STARTED, DOWNLOAD_COMPLETED, DOWNLOAD_ERROR) */
interface DownloadListener {
    fun onStarted()
    fun onCompleted(download: StoredDownload)
    fun onFailed(reason: String)
}

/**
 * The download and store function of the Media Player (TS 26.512 V19.3.0 clause 13.2.3.7A): one download at a time, each in a directory of its own below
 * [root]; the complete ones are listed in an index file, so that the expiry is kept across restarts of the process. Callbacks go to [callbacks].
 *
 * A download that is not complete by its deadline is stopped and removed, and the error ERROR_DOWNLOAD_DEADLINE_MISSED is reported. What is complete
 * is removed at its expiry; at start-up what has expired, and what was not complete, is removed.
 */
class MediaDownloads(
    private val root: File,
    private val engine: DownloadEngine,
    private val scheduler: ScheduledExecutorService,
    private val worker: Executor,
    private val callbacks: Executor,
    private val listener: DownloadListener,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private class Active(val id: String, val directory: File, val request: DownloadRequest, val job: DownloadJob) {
        @Volatile var deadlineMissed = false
        @Volatile var discarded = false
        @Volatile var timer: Future<*>? = null
    }

    private val stored = java.util.concurrent.ConcurrentHashMap<String, StoredDownload>()
    private val timers = java.util.concurrent.ConcurrentHashMap<String, Future<*>>()

    // the downloads that this instance completed: the ones that an earlier instance stored (read back from the index) are not its own
    private val completedHere = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var active: Active? = null
    private val indexFile = File(root, INDEX)

    /** The caches that the complete downloads are played from */
    @androidx.media3.common.util.UnstableApi
    val caches = DownloadCaches()

    init {
        root.mkdirs()
        recover()
    }

    /** Whether a download is running now */
    fun isDownloading(): Boolean = active != null

    /**
     * Starts the download and returns the Media Entry Point in local storage (the content is there when the listener has been told that the
     * download is complete). A download is refused while another one is in progress.
     */
    @Synchronized
    fun start(request: DownloadRequest, sessionId: String?): String {
        val deadline = request.deadline
        check(active == null) { "A download is in progress" }
        val id = UUID.randomUUID().toString()
        val directory = File(root, id).also { it.mkdirs() }
        val entryName = entryPointNameOf(request.url)
        val current = Active(id, directory, request, engine.newJob(request, directory, sessionId))
        active = current
        if (deadline != null) {
            current.timer = scheduler.schedule({ deadlineReached(current) }, (deadline.toEpochMilli() - clock()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
        }
        worker.execute { run(current, entryName) }
        return Uri.fromFile(File(directory, entryName)).toString()
    }

    /** The download in progress is given up and what it stored is removed (the application cancels it, clause 5.7.8 of TS 26.501 step 28); nothing is reported */
    @Synchronized
    fun cancelActive() {
        val current = active ?: return
        current.discarded = true
        current.timer?.cancel(false)
        current.job.cancel()
    }

    /** The download that has this local URL, if it is complete and not expired */
    fun find(local: Uri): StoredDownload? = stored.values.firstOrNull { it.sourceOf(local) != null }

    fun stored(): List<StoredDownload> = stored.values.toList()

    /** Removes what has expired at the time of [clock] (the timers do it at the expiry; this is for a caller that has no timers) */
    fun purgeExpired() {
        val now = clock()
        stored.values.filter { it.expiryMs != null && it.expiryMs <= now }.forEach { remove(it.id) }
    }

    /** reset() of the Media Player (clause 13.2.3.8): what this Media Player instance downloaded and stored is discarded; what an earlier instance stored stays until its expiry */
    fun discardOwn() {
        completedHere.toList().forEach { remove(it) }
    }

    fun remove(id: String) {
        completedHere.remove(id)
        val download = stored.remove(id) ?: return
        timers.remove(id)?.cancel(false)
        caches.release(id)
        download.directory.deleteRecursively()
        writeIndex()
    }

    /** The Media Player is destroyed: a download in progress is given up, the timers stop; what is stored stays until its expiry */
    fun release() {
        cancelActive()
        timers.values.forEach { it.cancel(false) }
        timers.clear()
        caches.releaseAll()
    }

    private fun deadlineReached(current: Active) {
        if (active !== current) return
        current.deadlineMissed = true
        current.job.cancel()
    }

    private fun run(current: Active, entryName: String) {
        callbacks.execute { listener.onStarted() }
        var failure: Throwable? = null
        try {
            current.job.run()
        } catch (e: Throwable) {
            failure = e
        }
        current.timer?.cancel(false)
        val download = StoredDownload(
            current.id, current.directory, current.request.url, entryName, current.request.background,
            current.request.deadline?.toEpochMilli(), current.request.expiry?.toEpochMilli()
        )
        synchronized(this) {
            when {
                current.discarded -> current.directory.deleteRecursively()
                // a download that completes after its deadline is still discarded: the deadline is the time by which it is required to be complete
                current.deadlineMissed -> {
                    current.directory.deleteRecursively()
                    callbacks.execute { listener.onFailed(MediaPlayerErrorReasons.ERROR_DOWNLOAD_DEADLINE_MISSED) }
                }
                failure != null -> {
                    current.directory.deleteRecursively()
                    val reason = (failure as? DownloadFailure)?.reason ?: MediaPlayerErrorReasons.ERROR_MEDIA_PLAYBACK
                    callbacks.execute { listener.onFailed(reason) }
                }
                else -> {
                    stored[current.id] = download
                    completedHere.add(current.id)
                    writeIndex()
                    scheduleExpiry(download)
                    callbacks.execute { listener.onCompleted(download) }
                }
            }
            // a download is in progress until what it stored is kept or removed
            active = null
        }
    }

    private fun scheduleExpiry(download: StoredDownload) {
        val expiry = download.expiryMs ?: return
        timers[download.id] = scheduler.schedule({ remove(download.id) }, (expiry - clock()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
    }

    private fun recover() {
        val known = HashSet<String>()
        val listed = readIndex()
        val now = clock()
        for (download in listed) {
            if (!download.directory.isDirectory || (download.expiryMs != null && download.expiryMs <= now)) continue
            known.add(download.id)
            stored[download.id] = download
            scheduleExpiry(download)
        }
        root.listFiles()?.filter { it.isDirectory && it.name !in known }?.forEach { it.deleteRecursively() }
        writeIndex()
    }

    private fun readIndex(): List<StoredDownload> {
        if (!indexFile.isFile) return emptyList()
        return try {
            val array = JSONObject(indexFile.readText()).getJSONArray(DOWNLOADS)
            (0 until array.length()).map { array.getJSONObject(it) }.map {
                val id = it.getString("id")
                StoredDownload(
                    id, File(root, id), it.getString("url"), it.getString("entryPoint"), it.optBoolean("background"),
                    if (it.has("deadline")) it.getLong("deadline") else null, if (it.has("expiry")) it.getLong("expiry") else null
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    @Synchronized
    private fun writeIndex() {
        val array = JSONArray()
        stored.values.forEach {
            array.put(
                JSONObject().put("id", it.id).put("url", it.sourceUrl).put("entryPoint", it.entryPointName).put("background", it.background)
                    .also { json ->
                        it.deadlineMs?.let { value -> json.put("deadline", value) }
                        it.expiryMs?.let { value -> json.put("expiry", value) }
                    }
            )
        }
        val temporary = File(root, "$INDEX.tmp")
        temporary.writeText(JSONObject().put(DOWNLOADS, array).toString())
        temporary.renameTo(indexFile)
    }

    companion object {
        private const val INDEX = "index.json"
        private const val DOWNLOADS = "downloads"
        const val DEFAULT_ENTRY_POINT = "manifest.mpd"

        /** The name of the Media Entry Point in local storage: that of the resource in the URL, so that relative references keep their place */
        fun entryPointNameOf(url: String): String =
            url.substringBefore('?').substringAfterLast('/').ifEmpty { DEFAULT_ENTRY_POINT }
    }
}
