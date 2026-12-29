package com.blacksingularities.openamp.data

import android.content.Context
import com.blacksingularities.openamp.BuildConfig
import com.blacksingularities.openamp.Graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Scrobbling do ListenBrainz: „teraz gra” przy zmianie utworu i zapis odsłuchu, gdy utwór zostanie zaliczony.
 * Token użytkownika z https://listenbrainz.org/settings/ – zostaje na telefonie.
 * Odsłuchy trafiają najpierw do pliku i znikają z niego dopiero po przyjęciu przez serwer – brak sieci ich nie gubi.
 */
object ListenBrainz {
    private const val API = "https://api.listenbrainz.org/1"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun playingNow(token: String, t: Track) {
        if (token.isBlank()) return
        scope.launch { runCatching { post(token, "playing_now", listOf(listen(t, null))) } }
    }

    fun scrobble(context: Context, token: String, t: Track, listenedAtSec: Long) {
        if (token.isBlank()) return
        scope.launch {
            lock.withLock { write(context, (read(context) + listen(t, listenedAtSec)).takeLast(MAX_PENDING)) }
            send(context, token)
        }
    }

    /** Wysyła odsłuchy zaległe z czasu bez sieci. */
    fun flushPending(context: Context) {
        val s = Graph.settings.value
        if (s.scrobble && s.listenBrainzToken.isNotBlank()) scope.launch { send(context, s.listenBrainzToken) }
    }

    private const val MAX_PENDING = 2000
    private const val BATCH = 100
    private val lock = Mutex()

    private fun file(context: Context) = File(context.filesDir, "scrobbles.json")

    private fun read(context: Context): List<JSONObject> = runCatching {
        val a = JSONArray(file(context).readText())
        List(a.length()) { a.getJSONObject(it) }
    }.getOrDefault(emptyList())

    private fun write(context: Context, list: List<JSONObject>) {
        val f = file(context)
        if (list.isEmpty()) { f.delete(); return }
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(JSONArray(list).toString())
        tmp.renameTo(f)
    }

    private suspend fun send(context: Context, token: String) = lock.withLock {
        while (true) {
            val all = read(context)
            if (all.isEmpty()) return@withLock
            val part = all.take(BATCH)
            val code = runCatching { post(token, if (part.size == 1) "single" else "import", part) }.getOrDefault(0)
            // 400 – serwer nigdy nie przyjmie tych danych; przy każdym innym błędzie czekają na następną próbę.
            if (code != 200 && code != 400) return@withLock
            write(context, all.drop(part.size))
        }
    }

    /** Sprawdza token; zwraca nazwę użytkownika albo null, gdy token jest nieprawidłowy. */
    suspend fun validate(token: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val body = request("$API/validate-token", token, null).second ?: return@runCatching null
            val o = JSONObject(body)
            if (o.optBoolean("valid")) o.optString("user_name") else null
        }.getOrNull()
    }

    private fun listen(t: Track, listenedAt: Long?): JSONObject {
        val info = JSONObject()
            .put("media_player", "OpenAMP")
            .put("submission_client", "OpenAMP")
            .put("submission_client_version", BuildConfig.VERSION_NAME)
        if (t.durationMs > 0) info.put("duration_ms", t.durationMs)
        if (t.trackNumber > 0) info.put("tracknumber", t.trackNumber)
        val meta = JSONObject()
            .put("artist_name", t.artist.ifBlank { "Unknown" })
            .put("track_name", t.title)
            .put("additional_info", info)
        if (t.album.isNotBlank()) meta.put("release_name", t.album)
        val listen = JSONObject().put("track_metadata", meta)
        if (listenedAt != null) listen.put("listened_at", listenedAt)
        return listen
    }

    private fun post(token: String, type: String, listens: List<JSONObject>): Int =
        request("$API/submit-listens", token, JSONObject().put("listen_type", type).put("payload", JSONArray(listens)).toString()).first

    private fun request(url: String, token: String, json: String?): Pair<Int, String?> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 10000
            setRequestProperty("Authorization", "Token $token")
            setRequestProperty("User-Agent", "OpenAMP/${BuildConfig.VERSION_NAME} (https://redzikowski.com)")
            if (json != null) {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write(json.toByteArray()) }
            }
        }
        return try {
            val code = conn.responseCode
            code to if (code != 200) null else conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
