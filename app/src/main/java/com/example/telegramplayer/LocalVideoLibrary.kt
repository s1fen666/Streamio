package com.example.telegramplayer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object LocalVideoLibrary {
    data class Entry(val uri: String, val title: String, val chat: String, val time: Long)
    data class DownloadEntry(val uri: String, val path: String, val title: String, val chat: String, val time: Long)

    private fun prefs(context: Context) =
        context.getSharedPreferences("video_library", Context.MODE_PRIVATE)

    private fun read(context: Context, key: String): MutableList<Entry> {
        val raw = prefs(context).getString(key, "[]") ?: "[]"
        return try {
            val array = JSONArray(raw)
            MutableList(array.length()) { i ->
                val item = array.getJSONObject(i)
                Entry(item.optString("uri"), item.optString("title"), item.optString("chat"), item.optLong("time"))
            }.filter { it.uri.isNotBlank() }.toMutableList()
        } catch (_: Exception) { mutableListOf() }
    }

    private fun write(context: Context, key: String, entries: List<Entry>) {
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(JSONObject().put("uri", entry.uri).put("title", entry.title)
                .put("chat", entry.chat).put("time", entry.time))
        }
        prefs(context).edit().putString(key, array.toString()).apply()
    }

    fun record(context: Context, uri: String, title: String, chat: String) {
        val entries = read(context, "history")
        entries.removeAll { it.uri == uri }
        entries.add(0, Entry(uri, title, chat, System.currentTimeMillis()))
        write(context, "history", entries.take(100))
    }

    fun toggleFavorite(context: Context, uri: String, title: String, chat: String): Boolean {
        val entries = read(context, "favorites")
        val removed = entries.removeAll { it.uri == uri }
        if (!removed) entries.add(0, Entry(uri, title, chat, System.currentTimeMillis()))
        write(context, "favorites", entries.take(200))
        return !removed
    }

    fun isFavorite(context: Context, uri: String): Boolean =
        read(context, "favorites").any { it.uri == uri }

    fun addDownload(context: Context, originalUri: String, path: String, title: String, chat: String) {
        val entries = readDownloads(context).filterNot { it.uri == originalUri || it.path == path }.toMutableList()
        entries.add(0, DownloadEntry(originalUri, path, title, chat, System.currentTimeMillis()))
        val array = JSONArray()
        entries.take(300).forEach { e ->
            array.put(JSONObject().put("uri", e.uri).put("path", e.path).put("title", e.title)
                .put("chat", e.chat).put("time", e.time))
        }
        prefs(context).edit().putString("downloads", array.toString()).apply()
    }

    fun downloads(context: Context): List<DownloadEntry> = readDownloads(context)

    fun removeDownload(context: Context, path: String) {
        val entries = readDownloads(context).filterNot { it.path == path }
        val array = JSONArray()
        entries.forEach { e ->
            array.put(JSONObject().put("uri", e.uri).put("path", e.path).put("title", e.title)
                .put("chat", e.chat).put("time", e.time))
        }
        prefs(context).edit().putString("downloads", array.toString()).apply()
    }

    private fun readDownloads(context: Context): MutableList<DownloadEntry> {
        return try {
            val array = JSONArray(prefs(context).getString("downloads", "[]") ?: "[]")
            MutableList(array.length()) { i ->
                val item = array.getJSONObject(i)
                DownloadEntry(item.optString("uri"), item.optString("path"), item.optString("title"),
                    item.optString("chat"), item.optLong("time"))
            }.filter { it.path.isNotBlank() }.toMutableList()
        } catch (_: Exception) { mutableListOf() }
    }

    fun entries(context: Context, favorites: Boolean): List<Entry> =
        read(context, if (favorites) "favorites" else "history")
}
