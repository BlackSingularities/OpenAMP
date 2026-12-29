package com.blacksingularities.openamp

import com.blacksingularities.openamp.data.ListKind
import com.blacksingularities.openamp.data.NamedList
import com.blacksingularities.openamp.data.Search
import com.blacksingularities.openamp.data.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTest {
    private fun track(id: Long, title: String, artist: String) =
        Track(id, title, artist, "Album", 1, artist, "", "", 2000, 1, 1, 180_000, 0, 0, "/m/$id.mp3", "audio/mpeg")

    private val library = listOf(track(1, "Żółć i gęśl", "Łona"), track(2, "Halo", "Beyoncé"), track(3, "Halo", "Łona"))

    @Test
    fun ignoresCaseAndDiacritics() {
        assertEquals(listOf(1L), Search.tracks(library, "zolc GESL").map { it.id })
        assertEquals(listOf(2L), Search.tracks(library, "beyonce").map { it.id })
        assertEquals(listOf(1L), Search.tracks(library, "żółć").map { it.id })
    }

    @Test
    fun allWordsMustMatchAcrossFields() = assertEquals(listOf(3L), Search.tracks(library, "lona halo").map { it.id })

    @Test
    fun repeatedTracksAreReturnedOnce() = assertEquals(listOf(2L, 3L), Search.tracks(library + library, "halo").map { it.id })

    @Test
    fun blankQueryFindsNothing() = assertTrue(Search.tracks(library, "  ").isEmpty())

    @Test
    fun listsByNameAndMembership() {
        val lists = listOf(
            NamedList(ListKind.ALBUM, "1", "Trening", listOf(1)),
            NamedList(ListKind.PLAYLIST, "p", "Mój trening", listOf(1, 1, 2)),
            NamedList(ListKind.PLAYLIST, "e", "Trening pusty", emptyList()),
        )
        assertEquals(listOf("p", "1"), Search.lists(lists, "TRENING").map { it.key })
        assertEquals(mapOf(1L to listOf("Mój trening"), 2L to listOf("Mój trening")), Search.membership(lists))
    }
}
