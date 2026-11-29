package com.example.telegramplayer

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class CloudStreamRepository(
    val name: String,
    val url: String
)

data class CloudStreamPlugin(
    val name: String,
    val version: Int,
    val authors: List<String>,
    val description: String?,
    val language: String?
)

/** Small HTTPS repository reader used by Streamio's separate Cinema section. */
object CloudStreamRepositories {
    private const val PREFS = "streamio_cloudstream_repositories"
    private const val KEY = "repositories"
    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024

    fun getSaved(context: Context): List<CloudStreamRepository> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, "[]") ?: "[]"
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val name = item.optString("name").takeIf { it.isNotBlank() } ?: continue
                    val url = item.optString("url").takeIf { it.isNotBlank() } ?: continue
                    add(CloudStreamRepository(name, url))
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun add(context: Context, url: String): CloudStreamRepository =
        withContext(Dispatchers.IO) {
            val normalized = url.trim()
            require(normalized.startsWith("https://", ignoreCase = true)) {
                "Дозволені лише HTTPS-посилання на репозиторій"
            }
            val manifest = JSONObject(readHttps(normalized))
            val host = runCatching { URL(normalized).host }.getOrNull()
            val name = manifest.optString("name")
                .takeIf { it.isNotBlank() && it != "null" } ?: host ?: "CloudStream"
            val repository = CloudStreamRepository(name, normalized)
            val updated = getSaved(context).filterNot { it.url == normalized } + repository
            val json = JSONArray().apply {
                updated.forEach { item ->
                    put(JSONObject().put("name", item.name).put("url", item.url))
                }
            }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, json.toString()).apply()
            repository
        }

    fun remove(context: Context, url: String) {
        val updated = getSaved(context).filterNot { it.url == url }
        val json = JSONArray().apply {
            updated.forEach { item ->
                put(JSONObject().put("name", item.name).put("url", item.url))
            }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, json.toString()).apply()
    }

    suspend fun loadPlugins(repositoryUrl: String): List<CloudStreamPlugin> =
        withContext(Dispatchers.IO) {
            val manifest = JSONObject(readHttps(repositoryUrl))
            val pluginLists = manifest.optJSONArray("pluginLists") ?: JSONArray()
            buildList {
                for (index in 0 until pluginLists.length()) {
                    val listUrl = pluginLists.optString(index).takeIf { it.startsWith("https://") }
                        ?: continue
                    val entries = runCatching { JSONArray(readHttps(listUrl)) }.getOrNull()
                        ?: continue
                    for (pluginIndex in 0 until entries.length()) {
                        val item = entries.optJSONObject(pluginIndex) ?: continue
                        val name = item.optString("name").takeIf { it.isNotBlank() } ?: continue
                        val authors = item.optJSONArray("authors")?.let { values ->
                            buildList {
                                for (authorIndex in 0 until values.length()) {
                                    values.optString(authorIndex).takeIf { it.isNotBlank() }?.let(::add)
                                }
                            }
                        } ?: emptyList()
                        add(
                            CloudStreamPlugin(
                                name = name,
                                version = item.optString("version").toIntOrNull() ?: 0,
                                authors = authors,
                                description = item.optString("description")
                                    .takeIf { it.isNotBlank() && it != "null" },
                                language = item.optString("language")
                                    .takeIf { it.isNotBlank() && it != "null" }
                            )
                        )
                    }
                }
            }
        }

    private fun readHttps(address: String): String {
        require(address.startsWith("https://", ignoreCase = true)) {
            "Дозволені лише HTTPS-посилання"
        }
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12_000
            readTimeout = 18_000
            setRequestProperty("User-Agent", "Streamio/1.0")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("HTTP $code під час читання репозиторію")
            val body = connection.inputStream.use { stream ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_RESPONSE_BYTES) {
                        throw IOException("Відповідь репозиторію завелика")
                    }
                    output.write(buffer, 0, count)
                }
                output.toByteArray().toString(Charsets.UTF_8)
            }
            if (body.isBlank()) throw IOException("Репозиторій повернув порожню відповідь")
            return body
        } finally {
            connection.disconnect()
        }
    }
}
