package com.example.telegramplayer

import io.github.tdlibandroid.ktx.TdClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.drinkless.tdlib.TdApi
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Serializes Telegram range downloads and reads. The byte range is copied while
 * the mutex is held so another TDLib download cannot move the active local range
 * between validation and RandomAccessFile access.
 */
object TdStreamAccess {
    @Volatile private var client: TdClient? = null
    private val rangeMutex = Mutex()

    data class DownloadedRange(val bytes: ByteArray, val fileCompleted: Boolean)

    fun attach(value: TdClient) { client = value }

    fun detach(value: TdClient) {
        if (client === value) client = null
    }

    suspend fun readRange(fileId: Int, offset: Long, limit: Long): DownloadedRange =
        rangeMutex.withLock {
            val active = client ?: throw IOException("Спочатку підключи Telegram")
            require(offset >= 0L && limit > 0L) { "Некоректний діапазон Telegram" }

            active.send(TdApi.DownloadFile(fileId, 32, offset, limit, false))

            val file = withTimeout(45_000L) {
                while (true) {
                    val current = active.send(TdApi.GetFile(fileId))
                    val local = current.local
                    if (local.isDownloadingCompleted) return@withTimeout current

                    // TDLib exposes this query specifically to check a prefix at
                    // an arbitrary offset without changing the active download offset.
                    val prefix = active.send(TdApi.GetFileDownloadedPrefixSize(fileId, offset))
                    val prefixSize = prefix.javaClass.fields
                        .firstOrNull { it.name == "size" || it.name == "count" }
                        ?.get(prefix) as? Number
                    if (prefixSize != null && prefixSize.toLong() >= limit) {
                        return@withTimeout current
                    }

                    if (!local.canBeDownloaded && !local.isDownloadingActive) {
                        throw IOException("TDLib не може завантажити цей файл")
                    }
                    delay(120L)
                }
                @Suppress("UNREACHABLE_CODE")
                throw IOException("Недосяжний стан очікування TDLib")
            }

            val local = file.local
            val path = local.path.takeIf { it.isNotBlank() }
                ?: throw IOException("TDLib ще не створила локальний потоковий файл")
            RandomAccessFile(path, "r").use { raf ->
                raf.seek(offset)
                val capacity = minOf(limit, Int.MAX_VALUE.toLong()).toInt()
                val bytes = ByteArray(capacity)
                var read = 0
                while (read < bytes.size) {
                    val count = raf.read(bytes, read, bytes.size - read)
                    if (count < 0) break
                    read += count
                }
                if (read == 0 && !local.isDownloadingCompleted) {
                    throw IOException("Telegram ще не віддав запитаний діапазон")
                }
                if (read < bytes.size && !local.isDownloadingCompleted) {
                    throw IOException("Telegram завантажив не весь запитаний діапазон")
                }
                DownloadedRange(bytes.copyOf(read), local.isDownloadingCompleted)
            }
        }
}
