package com.example.telegramplayer

import com.lagradost.cloudstream3.R
import android.app.Notification
import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadCursor
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Scheduler
import androidx.media3.exoplayer.scheduler.Requirements
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

@OptIn(UnstableApi::class)
@UnstableApi
object StreamioMediaDownloads {
    private const val CHANNEL_ID = "streamio_media_downloads"
    const val NOTIFICATION_ID = 4101
    private const val CACHE_DIRECTORY = "media3_offline"
    private const val DATABASE_NAME = "streamio_media_downloads.db"

    @Volatile private var databaseProvider: StandaloneDatabaseProvider? = null
    @Volatile private var cache: Cache? = null
    @Volatile private var downloadManager: DownloadManager? = null
    @Volatile private var notificationHelper: DownloadNotificationHelper? = null

    @Synchronized
    private fun database(context: Context): StandaloneDatabaseProvider =
        databaseProvider ?: StandaloneDatabaseProvider(context.applicationContext).also {
            databaseProvider = it
        }

    @Synchronized
    private fun cache(context: Context): Cache {
        cache?.let { return it }
        val app = context.applicationContext
        val directory = File(app.filesDir, CACHE_DIRECTORY).apply { mkdirs() }
        return SimpleCache(directory, NoOpCacheEvictor(), database(app)).also { cache = it }
    }

    @Synchronized
    fun manager(context: Context): DownloadManager {
        downloadManager?.let { return it }
        val app = context.applicationContext
        val upstream: DataSource.Factory = DefaultHttpDataSource.Factory()
            .setUserAgent(Util.getUserAgent(app, "Streamio"))
            .setAllowCrossProtocolRedirects(false)
        return DownloadManager(
            app,
            database(app),
            cache(app),
            upstream,
            Executors.newFixedThreadPool(3)
        ).also {
            it.maxParallelDownloads = 2
            downloadManager = it
        }
    }

    @Synchronized
    fun notificationHelper(context: Context): DownloadNotificationHelper =
        notificationHelper ?: DownloadNotificationHelper(context.applicationContext, CHANNEL_ID).also {
            notificationHelper = it
        }

    fun enqueue(context: Context, url: String, title: String, mimeType: String): String {
        val uri = android.net.Uri.parse(url)
        require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()) {
            "Для офлайн-завантажень дозволені лише коректні HTTPS-посилання"
        }
        // String.hashCode() is only 32-bit and can collide for unrelated stream URLs.
        // A stable SHA-256 identifier prevents one download from replacing another.
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(Charsets.UTF_8))
            .take(16)
            .joinToString("") { "%02x".format(it) }
        val id = "streamio-$digest"
        val request = DownloadRequest.Builder(id, uri)
            .setMimeType(mimeType)
            .setData(title.toByteArray(Charsets.UTF_8))
            .build()
        DownloadService.sendAddDownload(context, StreamioDownloadService::class.java, request, true)
        return id
    }

    fun remove(context: Context, id: String) {
        DownloadService.sendRemoveDownload(context, StreamioDownloadService::class.java, id, true)
    }

    fun all(context: Context): List<Download> {
        val cursor: DownloadCursor = manager(context).downloadIndex.getDownloads()
        val result = mutableListOf<Download>()
        try {
            while (cursor.moveToNext()) result += cursor.download
        } finally {
            cursor.close()
        }
        return result
    }

    fun offlineDataSourceFactory(context: Context): DataSource.Factory =
        CacheDataSource.Factory()
            .setCache(cache(context))
            .setUpstreamDataSourceFactory(null)
            .setCacheWriteDataSinkFactory(null)
}

@OptIn(UnstableApi::class)
@UnstableApi
class StreamioDownloadService : DownloadService(
    StreamioMediaDownloads.NOTIFICATION_ID,
    DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL,
    "streamio_media_downloads",
    R.string.streamio_download_channel_name,
    0
) {
    override fun getDownloadManager(): DownloadManager = StreamioMediaDownloads.manager(this)

    override fun getScheduler(): Scheduler? = null

    override fun getForegroundNotification(
        downloads: List<Download>,
        notMetRequirements: Int
    ): Notification = StreamioMediaDownloads.notificationHelper(this)
        .buildProgressNotification(
            this,
            R.drawable.ic_brand_mark,
            null,
            null,
            downloads,
            notMetRequirements
        )
}
