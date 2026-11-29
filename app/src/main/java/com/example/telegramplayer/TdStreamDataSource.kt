package com.example.telegramplayer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.runBlocking
import org.drinkless.tdlib.TdApi
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Media3 byte source backed by TDLib's partial local file. It requests
 * 2 MiB windows on demand, so playback and seeking do not wait for a
 * complete Telegram video download.
 */
class TdStreamDataSource : BaseDataSource(false) {
    class Factory : DataSource.Factory {
        override fun createDataSource(): DataSource = TdStreamDataSource()
    }

    private var uri: Uri? = null
    private var fileId = 0
    private var fileSize = C.LENGTH_UNSET.toLong()
    private var position = 0L
    private var remaining = C.LENGTH_UNSET.toLong()
    private var opened = false
    private var buffer = ByteArray(0)
    private var bufferOffset = 0

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        fileId = dataSpec.uri.lastPathSegment?.toIntOrNull()
            ?: throw IOException("Некоректний Telegram file id")
        // TDLib can report size=0 for a remote file whose metadata has not
        // arrived yet. Treat zero/negative sizes as unknown, not as an empty video.
        fileSize = dataSpec.uri.getQueryParameter("size")?.toLongOrNull()
            ?.takeIf { it > 0L } ?: C.LENGTH_UNSET.toLong()
        position = dataSpec.position
        remaining = if (fileSize != C.LENGTH_UNSET.toLong()) {
            (fileSize - position).coerceAtLeast(0)
        } else {
            dataSpec.length
        }
        opened = true
        transferInitializing(dataSpec)
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        if (bufferOffset >= buffer.size) fillBuffer()
        if (bufferOffset >= buffer.size) return C.RESULT_END_OF_INPUT
        val maxAllowed = if (remaining == C.LENGTH_UNSET.toLong()) Int.MAX_VALUE.toLong() else remaining
        val count = minOf(length.toLong(), (buffer.size - bufferOffset).toLong(), maxAllowed).toInt()
        System.arraycopy(buffer, bufferOffset, target, offset, count)
        bufferOffset += count
        position += count
        if (remaining != C.LENGTH_UNSET.toLong()) remaining -= count
        bytesTransferred(count)
        return count
    }

    private fun fillBuffer() {
        val aligned = position - position % 1024L
        val skip = (position - aligned).toInt()
        val window = 2L * 1024L * 1024L
        var limit = ((window + skip + 1023L) / 1024L) * 1024L
        if (fileSize != C.LENGTH_UNSET.toLong()) limit = minOf(limit, fileSize - aligned)
        if (limit <= 0L) { remaining = 0L; return }

        val file: TdApi.File = try {
            runBlocking { TdStreamAccess.downloadRange(fileId, aligned, limit) }
        } catch (e: Exception) {
            throw IOException("Не вдалося отримати частину відео з Telegram: " + e.message, e)
        }
        val path = file.local?.path?.takeIf { it.isNotBlank() }
            ?: throw IOException("TDLib ще не створила локальний потоковий файл")
        val raf = try { RandomAccessFile(path, "r") }
                  catch (e: Exception) { throw IOException("Не вдалося відкрити кеш Telegram", e) }
        try {
            raf.seek(aligned)
            val capacity = minOf(limit, Int.MAX_VALUE.toLong()).toInt()
            val raw = ByteArray(capacity)
            var read = 0
            while (read < raw.size) {
                val n = raf.read(raw, read, raw.size - read)
                if (n < 0) break
                read += n
            }
            if (read <= skip) {
                if (file.local.isDownloadingCompleted) {
                    // Unknown-size streams need a clean EOF once TDLib confirms
                    // the final byte; do not turn the end of a short video into an error.
                    fileSize = aligned + read
                    remaining = (fileSize - position).coerceAtLeast(0)
                    buffer = ByteArray(0)
                    bufferOffset = 0
                    return
                }
                throw IOException("Telegram ще не віддав запитаний діапазон")
            }
            // A short local read is not EOF unless TDLib confirms that the
            // complete remote file has been downloaded. Otherwise ExoPlayer
            // could mistake a still-arriving range for the end of the video.
            if (read < raw.size && !file.local.isDownloadingCompleted) {
                throw IOException("Telegram завантажив не весь запитаний діапазон")
            }
            buffer = raw.copyOf(read)
            bufferOffset = skip
            if (file.local.isDownloadingCompleted && read < raw.size) {
                fileSize = aligned + read
                remaining = (fileSize - position).coerceAtLeast(0)
            }
        } finally {
            raf.close()
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        if (opened) {
            opened = false
            transferEnded()
        }
        buffer = ByteArray(0)
        bufferOffset = 0
        uri = null
    }
}
