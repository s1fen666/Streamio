package com.example.telegramplayer

import io.github.tdlibandroid.ktx.TdClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.drinkless.tdlib.TdApi
import java.io.File

/**
 * Serializes TDLib range requests shared by ExoPlayer loader threads.
 * DownloadFile starts/requests the transfer; it is not treated as proof that
 * the requested bytes are already present in the local file. Wait for TDLib's
 * file state to report the requested prefix or a genuine completed download.
 */
object TdStreamAccess {
    @Volatile private var client: TdClient? = null
    private val rangeMutex = Mutex()

    fun attach(value: TdClient) { client = value }

    suspend fun downloadRange(fileId: Int, offset: Long, limit: Long): TdApi.File =
        rangeMutex.withLock {
            val active = client ?: error("Спочатку підключи Telegram")
            val before = active.send(TdApi.GetFile(fileId))
            val initialDownloaded = before.local.downloadedSize.toLong()

            // synchronous=false is essential for streaming: TDLib must return
            // immediately after starting this byte range, not after the whole file.
            active.send(TdApi.DownloadFile(fileId, 32, offset, limit, false))

            withTimeout(45_000L) {
                while (true) {
                    val current = active.send(TdApi.GetFile(fileId))
                    val local = current.local
                    val requiredEnd = offset + limit
                    val path = local.path.takeIf { it.isNotBlank() }
                    val localLength = path?.let { runCatching { File(it).length() }.getOrDefault(0L) } ?: 0L
                    val prefixReady = local.downloadedPrefixSize.toLong() >= requiredEnd
                    // For a non-zero range, downloadedPrefixSize may stay small even
                    // while TDLib writes the requested bytes at their real file offsets.
                    val rangeReady = localLength >= requiredEnd &&
                        local.downloadedSize.toLong() >= initialDownloaded + limit
                    if (local.isDownloadingCompleted || prefixReady || rangeReady) {
                        return@withTimeout current
                    }
                    delay(150L)
                }
                @Suppress("UNREACHABLE_CODE")
                error("Недосяжний стан очікування TDLib")
            }
        }
}
