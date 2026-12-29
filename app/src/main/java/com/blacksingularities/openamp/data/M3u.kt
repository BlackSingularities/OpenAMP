package com.blacksingularities.openamp.data

/** Playlisty M3U/M3U8 – wymiana z innymi odtwarzaczami. */
object M3u {
    data class Entry(val path: String, val label: String = "")

    fun write(name: String, tracks: List<Track>): String = buildString {
        append("#EXTM3U\n#PLAYLIST:").append(name.line()).append('\n')
        tracks.forEach { t ->
            append("#EXTINF:").append(t.durationMs / 1000).append(',').append(t.artist.line()).append(" - ").append(t.title.line()).append('\n')
            append(t.path).append('\n')
        }
    }

    private fun String.line() = replace('\n', ' ').replace('\r', ' ')

    fun name(text: String): String? = text.lineSequence().firstOrNull { it.startsWith("#PLAYLIST:") }?.substringAfter(':')?.trim()?.ifBlank { null }

    fun parse(text: String): List<Entry> {
        val out = ArrayList<Entry>()
        var label = ""
        text.removePrefix("\uFEFF").lineSequence().map { it.trim() }.forEach { l ->
            when {
                l.startsWith("#EXTINF:") -> label = l.substringAfter(',', "").trim()
                l.isEmpty() || l.startsWith("#") -> Unit
                else -> { out += Entry(path(l), label); label = "" }
            }
        }
        return out
    }

    private fun path(raw: String): String {
        val p = if (raw.startsWith("file://")) runCatching { java.net.URLDecoder.decode(raw.removePrefix("file://").replace("+", "%2B"), "UTF-8") }.getOrDefault(raw) else raw
        return p.replace('\\', '/')
    }

    /** Utwory biblioteki dla wpisów: po ścieżce, po jej końcówce, a na koniec po „wykonawca - tytuł”. Nieznalezione – null. */
    fun match(entries: List<Entry>, library: List<Track>): List<Track?> {
        val byPath = library.associateBy { it.path.lowercase() }
        val byName = library.groupBy { it.path.substringAfterLast('/').lowercase() }
        val byLabel = library.groupBy { Search.fold("${it.artist} - ${it.title}") }
        return entries.map { e ->
            val p = e.path.lowercase()
            byPath[p] ?: byName[p.substringAfterLast('/')]?.let { c ->
                // Wśród plików o tej samej nazwie wygrywa ten z najdłuższą wspólną końcówką ścieżki.
                val parts = p.split('/').asReversed()
                val scored = c.map { t -> t to t.path.lowercase().split('/').asReversed().zip(parts).takeWhile { (a, b) -> a == b }.size }
                val best = scored.maxOf { it.second }
                scored.filter { it.second == best }.singleOrNull()?.first
            } ?: e.label.takeIf { it.isNotBlank() }?.let { byLabel[Search.fold(it)]?.singleOrNull() }
        }
    }
}
