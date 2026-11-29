package com.example.telegramplayer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.runBlocking
import java.io.IOException

/**
 * Media3 byte source backed by TDLib's partial local file. It requests
 * bounded windows on demand and copies each verified range before another
 * TDLib request can change the active local-file window.
 */
@androidx.media3.common.util.UnstableApi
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
        fileSize = dataSpec.uri.getQueryParameter("size")?.toLongOrNull()
            ?.takeIf { it > 0L } ?: C.LENGTH_UNSET.toLong()
        position = dataSpec.position
        val fileRemaining = if (fileSize != C.LENGTH_UNSET.toLong()) {
            (fileSize - position).coerceAtLeast(0L)
        } else C.LENGTH_UNSET.toLong()
        remaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() && fileRemaining != C.LENGTH_UNSET.toLong() ->
                minOf(dataSpec.length, fileRemaining)
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            else -> fileRemaining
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
        if (remaining != C.LENGTH_UNSET.toLong()) limit = minOf(limit, remaining + skip)
        if (limit <= 0L) { remaining = 0L; return }

        val downloaded = try {
            runBlocking { TdStreamAccess.readRange(fileId, aligned, limit) }
        } catch (e: Exception) {
            throw IOException("Не вдалося отримати частину відео з Telegram: " + e.message, e)
        }
        val raw = downloaded.bytes
        if (raw.size <= skip) {
            if (downloaded.fileCompleted) {
                fileSize = aligned + raw.size
                remaining = (fileSize - position).coerceAtLeast(0L)
                buffer = ByteArray(0)
                bufferOffset = 0
                return
            }
            throw IOException("Telegram ще не віддав запитаний діапазон")
        }
        if (raw.size < limit && !downloaded.fileCompleted) {
            throw IOException("Telegram завантажив не весь запитаний діапазон")
        }
        buffer = raw
        bufferOffset = skip
        if (downloaded.fileCompleted && raw.size < limit) {
            fileSize = aligned + raw.size
            remaining = (fileSize - position).coerceAtLeast(0L)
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
