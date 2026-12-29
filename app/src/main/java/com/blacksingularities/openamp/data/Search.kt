package com.blacksingularities.openamp.data

import java.text.Normalizer

/** Rodzaj listy, w której szuka wyszukiwarka – w kolejności pokazywania wyników. */
enum class ListKind { PLAYLIST, SMART, MIX, CATEGORY, ALBUM, ARTIST, GENRE, FOLDER }

/** Lista odtwarzania widziana przez wyszukiwarkę: [key] pozwala otworzyć jej ekran. */
data class NamedList(val kind: ListKind, val key: String, val name: String, val trackIds: List<Long>)

/** Wyszukiwanie bez rozróżniania wielkości liter i znaków diakrytycznych („zolc” znajduje „Żółć”). */
object Search {
    private val marks = Regex("\\p{Mn}+")
    private val spaces = Regex("\\s+")

    fun fold(s: String): String {
        val low = s.lowercase()
        if (low.all { it.code < 128 }) return low
        // „ł” nie rozkłada się na literę i znak, więc wymaga osobnej zamiany.
        return Normalizer.normalize(low, Normalizer.Form.NFD).replace(marks, "").replace('ł', 'l').replace('ø', 'o').replace("ß", "ss")
    }

    fun words(q: String): List<String> = fold(q).split(spaces).filter { it.isNotEmpty() }

    /** Utwory zawierające wszystkie słowa zapytania; każdy najwyżej raz. */
    fun tracks(list: List<Track>, q: String): List<Track> {
        val w = words(q)
        if (w.isEmpty()) return emptyList()
        return list.filter { t -> w.all { it in t.searchText } }.distinctBy { it.id }
    }

    /** Listy, których nazwa zawiera wszystkie słowa zapytania. */
    fun lists(lists: List<NamedList>, q: String): List<NamedList> {
        val w = words(q)
        if (w.isEmpty()) return emptyList()
        return lists.filter { l -> l.trackIds.isNotEmpty() && fold(l.name).let { n -> w.all { it in n } } }.sortedBy { it.kind }
    }

    /** Na których listach ułożonych przez użytkownika i analizę jest dany utwór (bez albumów, folderów itp.). */
    fun membership(lists: List<NamedList>): Map<Long, List<String>> {
        val out = HashMap<Long, MutableList<String>>()
        lists.filter { it.kind == ListKind.PLAYLIST || it.kind == ListKind.MIX || it.kind == ListKind.CATEGORY }
            .sortedBy { it.kind }
            .forEach { l -> l.trackIds.distinct().forEach { out.getOrPut(it) { ArrayList() } += l.name } }
        return out
    }
}
