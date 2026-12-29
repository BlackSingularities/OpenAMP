package com.blacksingularities.openamp.data

import org.json.JSONArray
import org.json.JSONObject

/** Zapis danych użytkownika w JSON – ten sam dla pliku aplikacji i kopii zapasowej. */
object UserDataCodec {
    fun encode(d: UserData, refs: Map<Long, TrackRef>): JSONObject = JSONObject().apply {
        put("stats", JSONObject().apply { d.stats.forEach { (k, v) -> put(k.toString(), JSONArray().put(v.count).put(v.lastPlayed).put(v.listenMs)) } })
        put("daily", JSONObject().apply { d.daily.forEach { (k, v) -> put(k.toString(), v) } })
        put("hourly", JSONObject().apply { d.hourly.forEach { (k, v) -> put(k.toString(), v) } })
        put("favorites", JSONArray(d.favorites.toList()))
        put("disliked", JSONArray(d.disliked.toList()))
        put("playlists", JSONArray().apply { d.playlists.forEach { p -> put(JSONObject().put("id", p.id).put("name", p.name).put("tracks", JSONArray(p.trackIds))) } })
        put("rules", JSONArray().apply { d.rulePlaylists.forEach { put(it.toJson()) } })
        put("refs", JSONObject().apply { refs.forEach { (k, v) -> put(k.toString(), JSONArray().put(v.path).put(v.size)) } })
    }

    fun decode(o: JSONObject): Pair<UserData, Map<Long, TrackRef>> {
        fun longs(a: JSONArray?) = if (a == null) emptyList() else List(a.length()) { a.getLong(it) }
        fun <T> objects(a: JSONArray?, f: (JSONObject) -> T) = if (a == null) emptyList() else List(a.length()) { f(a.getJSONObject(it)) }
        fun <V> map(k: String, f: (JSONObject, String) -> V): Map<Long, V> =
            o.optJSONObject(k)?.let { s -> s.keys().asSequence().associate { it.toLong() to f(s, it) } } ?: emptyMap()
        val data = UserData(
            stats = map("stats") { s, k -> s.getJSONArray(k).let { PlayStat(it.getInt(0), it.getLong(1), it.optLong(2, 0L)) } },
            favorites = longs(o.optJSONArray("favorites")).toSet(),
            disliked = longs(o.optJSONArray("disliked")).toSet(),
            playlists = objects(o.optJSONArray("playlists")) { Playlist(it.getString("id"), it.getString("name"), longs(it.getJSONArray("tracks"))) },
            rulePlaylists = objects(o.optJSONArray("rules")) { RulePlaylist.fromJson(it) },
            daily = map("daily") { s, k -> s.getLong(k) },
            hourly = map("hourly") { s, k -> s.getLong(k) }.mapKeys { it.key.toInt() },
        )
        return data to map("refs") { s, k -> s.getJSONArray(k).let { TrackRef(it.getString(0), it.getLong(1)) } }
    }
}

/** Kopia zapasowa playlist, ulubionych i statystyk do jednego pliku. Klucze API i tokeny do niej nie trafiają. */
object Backup {
    fun write(d: UserData, refs: Map<Long, TrackRef>): String =
        JSONObject().put("app", "OpenAMP").put("format", 1).put("data", UserDataCodec.encode(d, refs)).toString()

    class Restored(val data: UserData, val found: Int, val missing: Int)

    /** Odczyt kopii i dopasowanie jej utworów do plików na tym urządzeniu (po ścieżce, potem po nazwie i rozmiarze). */
    fun read(text: String, index: DeviceIndex): Restored {
        val o = JSONObject(text)
        require(o.optString("app") == "OpenAMP") { "OpenAMP" }
        val (data, refs) = UserDataCodec.decode(o.getJSONObject("data"))
        val used = data.usedIds()
        val map = used.mapNotNull { id -> refs[id]?.let { index.find(it) }?.let { id to it } }.toMap()
        return Restored(data.relink { map[it] }, map.size, used.size - map.size)
    }

    /** Dołączenie kopii do obecnych danych: nic nie znika, a playlisty o tym samym identyfikatorze biorą wersję z kopii. */
    fun merge(now: UserData, b: UserData) = now.copy(
        stats = b.stats.entries.fold(now.stats) { m, (id, s) ->
            val n = m[id]
            m + (id to if (n == null) s else PlayStat(maxOf(n.count, s.count), maxOf(n.lastPlayed, s.lastPlayed), maxOf(n.listenMs, s.listenMs)))
        },
        favorites = now.favorites + b.favorites,
        disliked = now.disliked + (b.disliked - now.favorites),
        playlists = now.playlists.filter { p -> b.playlists.none { it.id == p.id } } + b.playlists,
        rulePlaylists = now.rulePlaylists.filter { p -> b.rulePlaylists.none { it.id == p.id } } + b.rulePlaylists,
        daily = (now.daily.keys + b.daily.keys).associateWith { maxOf(now.daily[it] ?: 0, b.daily[it] ?: 0) },
        hourly = (now.hourly.keys + b.hourly.keys).associateWith { maxOf(now.hourly[it] ?: 0, b.hourly[it] ?: 0) },
    )
}
