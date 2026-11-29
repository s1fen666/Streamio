package com.example.telegramplayer

import java.io.File

/**
 * Conservative cache maintenance. It only removes disposable files from cacheDir,
 * only when the cache is larger than the configured ceiling, and only after 7 days.
 * App data, TDLib databases, downloads and playback positions are never touched.
 */
object StreamioSmartCache {
    private const val MAX_CACHE_BYTES = 512L * 1024L * 1024L
    private const val TARGET_CACHE_BYTES = 384L * 1024L * 1024L
    private const val MIN_FILE_AGE_MS = 7L * 24L * 60L * 60L * 1000L

    fun trim(cacheDirectory: File, now: Long = System.currentTimeMillis()) {
        try {
            if (!cacheDirectory.isDirectory) return
            val files = cacheDirectory.walkTopDown()
                .filter { it.isFile && it.exists() }
                .toList()
            var total = files.sumOf { it.length() }
            if (total <= MAX_CACHE_BYTES) return

            val cutoff = now - MIN_FILE_AGE_MS
            files.asSequence()
                .filter { it.lastModified() in 1..cutoff }
                .sortedBy { it.lastModified() }
                .forEach { file ->
                    if (total <= TARGET_CACHE_BYTES) return
                    val size = file.length()
                    if (file.delete()) total -= size
                }
        } catch (_: Exception) {
            // Cache cleanup must never interrupt app startup or playback.
        }
    }
}
