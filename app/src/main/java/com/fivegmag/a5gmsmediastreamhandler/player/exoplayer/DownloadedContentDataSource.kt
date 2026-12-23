package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.io.IOException

/**
 * The playback of a downloaded media asset (TS 26.512 V19.3.0 clause 13.2.3.7A: "The downloaded media asset can be played back by passing this URL
 * to the methods specified in clauses 13.2.3.4 and/or 13.2.3.5"): a request for a URL of the local storage, the Media Entry Point or a resource that
 * its relative references resolve to, is read from the cache of the download with the URL that it was downloaded from. Any other request goes to
 * [fallback], the data source of the network.
 */
@UnstableApi
class DownloadedContentDataSource(
    private val downloads: MediaDownloads,
    private val fallback: DataSource
) : DataSource {
    private var current: DataSource = fallback

    override fun addTransferListener(transferListener: TransferListener) {
        // the reads from the local storage are no transfers over the network: only the fallback reports them
        fallback.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val download = downloads.find(dataSpec.uri)
        if (download == null) {
            current = fallback
            return fallback.open(dataSpec)
        }
        val source = download.sourceOf(dataSpec.uri) ?: throw IOException("${dataSpec.uri} is not in the download")
        current = CacheDataSource(downloads.caches.of(download), null)
        return current.open(dataSpec.buildUpon().setUri(Uri.parse(source)).build())
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = current.read(buffer, offset, length)

    override fun getUri(): Uri? = current.uri

    override fun getResponseHeaders(): Map<String, List<String>> = current.responseHeaders

    override fun close() {
        current.close()
        current = fallback
    }

    class Factory(
        private val downloads: MediaDownloads,
        private val fallback: DataSource.Factory
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = DownloadedContentDataSource(downloads, fallback.createDataSource())
    }
}

/** The caches of the stored downloads, each opened once when its content is first played and released when the download is removed */
@UnstableApi
class DownloadCaches {
    private val open = HashMap<String, Cache>()

    @Synchronized
    fun of(download: StoredDownload): Cache =
        open.getOrPut(download.id) { SimpleCache(File(download.directory, "cache"), NoOpCacheEvictor()) }

    @Synchronized
    fun release(id: String) {
        open.remove(id)?.release()
    }

    @Synchronized
    fun releaseAll() {
        open.values.forEach { it.release() }
        open.clear()
    }
}
