package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.StreamKey
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.dash.offline.DashDownloader
import com.fivegmag.a5gmscommonlibrary.helpers.MediaPlayerErrorReasons
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

/**
 * The download engine of the Media Player for DASH (TS 26.512 V19.3.0 clause 13.2.3.7A): the Media Entry Point is an MPD, which is fetched through
 * [upstream] (reference point M4d), stored as a file in the directory of the download, and the media resources it references are downloaded into a
 * cache in the same directory with the Media3 downloader. The Media Entry Point in local storage is the stored MPD: its references are resolved
 * against its local URL and read from the cache by [DownloadedContentDataSource].
 *
 * The media resources are downloaded no earlier than the availability start time indicated in the MPD.
 */
@UnstableApi
class DashDownloadEngine(
    private val upstream: DataSource.Factory,
    private val clock: () -> Long = System::currentTimeMillis
) : DownloadEngine {

    override fun newJob(request: DownloadRequest, directory: File, sessionId: String?): DownloadJob = object : DownloadJob {
        @Volatile private var downloader: DashDownloader? = null
        @Volatile private var cancelled = false

        override fun cancel() {
            cancelled = true
            downloader?.cancel()
        }

        override fun run() {
            val bytes = fetchEntryPoint(request.url)
            val manifest = parse(request.url, bytes)
            val keys = streamKeysOf(manifest, request.serviceComponents)
            File(directory, MediaDownloads.entryPointNameOf(request.url)).writeBytes(bytes)
            waitFor(manifest.availabilityStartTimeMs)
            val cache = SimpleCache(File(directory, CACHE), NoOpCacheEvictor())
            try {
                val item = MediaItem.Builder().setUri(request.url).setMimeType(MimeTypes.APPLICATION_MPD).setStreamKeys(keys).build()
                val factory = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream)
                val current = DashDownloader(item, factory)
                downloader = current
                if (cancelled) throw InterruptedException()
                current.download(null)
            } catch (e: IOException) {
                throw DownloadFailure(errorReasonOf(e, true), e.message ?: "download failed", e)
            } finally {
                cache.release()
            }
        }

        private fun fetchEntryPoint(url: String): ByteArray {
            val source = upstream.createDataSource()
            try {
                return DataSourceInputStream(source, DataSpec(Uri.parse(url))).use { it.readBytes() }
            } catch (e: IOException) {
                throw DownloadFailure(errorReasonOf(e, false), "the Media Entry Point could not be fetched", e)
            } finally {
                source.close()
            }
        }

        private fun parse(url: String, bytes: ByteArray): DashManifest =
            try {
                DashManifestParser().parse(Uri.parse(url), ByteArrayInputStream(bytes))
            } catch (e: IOException) {
                throw DownloadFailure(errorReasonOf(e, false), "the Media Entry Point is not a valid MPD", e)
            }

        private fun waitFor(availabilityStartTimeMs: Long) {
            if (availabilityStartTimeMs == C.TIME_UNSET) return
            val wait = availabilityStartTimeMs - clock()
            if (wait > 0) Thread.sleep(wait)
        }
    }

    companion object {
        private const val CACHE = "cache"

        /**
         * The Adaptation Sets and Representations to download: an identifier that is one of an Adaptation Set selects all its Representations, one
         * that is one of a Representation selects it; none: all (clause 13.2.3.7A: "If omitted or empty, all Representations are downloaded"). An
         * identifier that matches nothing is content that cannot be located.
         */
        fun streamKeysOf(manifest: DashManifest, components: List<String>): List<StreamKey> {
            if (components.isEmpty()) return emptyList()
            val wanted = components.toSet()
            val keys = ArrayList<StreamKey>()
            for (period in 0 until manifest.periodCount) {
                val sets = manifest.getPeriod(period).adaptationSets
                for (group in sets.indices) {
                    val set = sets[group]
                    val setSelected = set.id != DASH_ID_UNSET && set.id.toString() in wanted
                    for (stream in set.representations.indices) {
                        if (setSelected || set.representations[stream].format.id in wanted) keys.add(StreamKey(period, group, stream))
                    }
                }
            }
            if (keys.isEmpty()) throw DownloadFailure(MediaPlayerErrorReasons.ERROR_CONTENT_NOT_FOUND, "no Adaptation Set or Representation has an identifier of $wanted")
            return keys
        }

        // AdaptationSet.ID_UNSET of Media3
        private const val DASH_ID_UNSET = -1L

        /** The error reason of table 13.2.5-2 for a failure of a download: as for the playback (MediaPlayerNotifier.errorReasonOf) */
        fun errorReasonOf(error: IOException, manifestLoaded: Boolean): String {
            val response = generateSequence<Throwable>(error) { it.cause }.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
            val parsing = generateSequence<Throwable>(error) { it.cause }.filterIsInstance<ParserException>().firstOrNull()
            return when {
                response != null && (response.responseCode == 404 || response.responseCode == 410) ->
                    if (manifestLoaded) MediaPlayerErrorReasons.ERROR_CONTENT_NOT_FOUND else MediaPlayerErrorReasons.ERROR_MEDIA_ENTRY_NOT_FOUND
                parsing != null -> if (parsing.contentIsMalformed) MediaPlayerErrorReasons.ERROR_INVALID_MEDIA_ENTRY else MediaPlayerErrorReasons.ERROR_UNSUPPORTED_PROFILE
                !manifestLoaded -> MediaPlayerErrorReasons.ERROR_MEDIA_ENTRY_NOT_FOUND
                else -> MediaPlayerErrorReasons.ERROR_MEDIA_PLAYBACK
            }
        }
    }
}
