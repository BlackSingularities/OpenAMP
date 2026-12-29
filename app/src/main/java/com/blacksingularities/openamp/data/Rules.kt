package com.blacksingularities.openamp.data

import org.json.JSONArray
import org.json.JSONObject

enum class RuleField(val ops: List<RuleOp>) {
    TITLE(RuleOp.TEXT), ARTIST(RuleOp.TEXT), ALBUM(RuleOp.TEXT), GENRE(RuleOp.TEXT), FOLDER(RuleOp.TEXT),
    YEAR(RuleOp.NUMBER), MINUTES(RuleOp.NUMBER), PLAYS(RuleOp.NUMBER), ADDED_DAYS(RuleOp.NUMBER), PLAYED_DAYS(RuleOp.NUMBER),
    FAVORITE(RuleOp.FLAG),
}

enum class RuleOp {
    CONTAINS, NOT_CONTAINS, AT_LEAST, AT_MOST, IS, IS_NOT;

    companion object {
        val TEXT = listOf(CONTAINS, NOT_CONTAINS)
        val NUMBER = listOf(AT_LEAST, AT_MOST)
        val FLAG = listOf(IS, IS_NOT)
    }
}

data class Rule(val field: RuleField, val op: RuleOp, val value: String = "") {
    fun matches(t: Track, data: UserData, now: Long): Boolean {
        fun text(s: String): Boolean {
            val hit = Search.words(value).let { w -> val h = Search.fold(s); w.all { it in h } }
            return if (op == RuleOp.NOT_CONTAINS) !hit else hit
        }
        fun number(n: Double): Boolean {
            val v = value.replace(',', '.').toDoubleOrNull() ?: return true
            return if (op == RuleOp.AT_MOST) n <= v else n >= v
        }
        fun days(ms: Long) = if (ms <= 0) Double.MAX_VALUE else (now - ms) / 86_400_000.0
        return when (field) {
            RuleField.TITLE -> text(t.title)
            RuleField.ARTIST -> text(t.artist + " " + t.albumArtist)
            RuleField.ALBUM -> text(t.album)
            RuleField.GENRE -> text(t.genre)
            RuleField.FOLDER -> text(t.folder)
            // Utwór bez roku nie spełnia żadnego warunku o roku.
            RuleField.YEAR -> t.year > 0 && number(t.year.toDouble())
            RuleField.MINUTES -> number(t.durationMs / 60_000.0)
            RuleField.PLAYS -> number((data.stats[t.id]?.count ?: 0).toDouble())
            RuleField.ADDED_DAYS -> number(days(t.dateAdded))
            RuleField.PLAYED_DAYS -> number(days(data.stats[t.id]?.lastPlayed ?: 0))
            RuleField.FAVORITE -> (t.id in data.favorites) == (op != RuleOp.IS_NOT)
        }
    }
}

/** Inteligentna playlista: zawartość wynika z reguł i zmienia się razem z biblioteką. [limit] 0 – bez ograniczenia. */
data class RulePlaylist(
    val id: String,
    val name: String,
    val rules: List<Rule>,
    val matchAll: Boolean = true,
    val sort: TrackSort = TrackSort.TITLE,
    val desc: Boolean = false,
    val limit: Int = 0,
) {
    fun tracks(all: List<Track>, data: UserData, now: Long = System.currentTimeMillis()): List<Track> {
        if (rules.isEmpty()) return emptyList()
        val hit = all.filter { t -> if (matchAll) rules.all { it.matches(t, data, now) } else rules.any { it.matches(t, data, now) } }
        // Losowa kolejność jest stała przez cały dzień, żeby lista nie skakała przy każdym odświeżeniu.
        val sorted = LibraryOps.sortTracks(hit, sort, desc, data.stats, seed = (now / 86_400_000L).toInt())
        return if (limit > 0) sorted.take(limit) else sorted
    }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("all", matchAll).put("sort", sort.name).put("desc", desc).put("limit", limit)
        .put("rules", JSONArray().apply { rules.forEach { put(JSONArray().put(it.field.name).put(it.op.name).put(it.value)) } })

    companion object {
        fun fromJson(o: JSONObject): RulePlaylist {
            val a = o.getJSONArray("rules")
            // Reguła z nowszej wersji, której ta nie zna, jest pomijana.
            val rules = (0 until a.length()).mapNotNull { i ->
                val r = a.getJSONArray(i)
                val f = RuleField.entries.firstOrNull { it.name == r.getString(0) } ?: return@mapNotNull null
                val op = RuleOp.entries.firstOrNull { it.name == r.getString(1) } ?: return@mapNotNull null
                Rule(f, op, r.optString(2))
            }
            return RulePlaylist(
                o.getString("id"), o.getString("name"), rules, o.optBoolean("all", true),
                TrackSort.entries.firstOrNull { it.name == o.optString("sort") } ?: TrackSort.TITLE, o.optBoolean("desc"), o.optInt("limit"),
            )
        }
    }
}
