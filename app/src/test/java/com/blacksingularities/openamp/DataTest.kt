package com.blacksingularities.openamp

import com.blacksingularities.openamp.data.*
import com.blacksingularities.openamp.playback.Crossfade
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule as JUnitRule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DataTest {
    @get:JUnitRule
    val tmp = TemporaryFolder()

    private fun track(id: Long, path: String, title: String = "T$id", artist: String = "A", album: Long = id, no: Int = 0, genre: String = "", year: Int = 0, ms: Long = 200_000) =
        Track(id, title, artist, "Album", album, artist, genre, "", year, no, 1, ms, 0, 0, path, "audio/mpeg")

    private fun store(name: String = "userdata.json") = UserDataStore(File(tmp.root, name))

    // ---------- Usunięte, przeniesione i niedostępne pliki ----------

    private val refs = mapOf(1L to TrackRef("/sd/a.mp3", 10), 2L to TrackRef("/int/b.mp3", 20), 3L to TrackRef("/int/c.mp3", 30))

    @Test
    fun unmountedCardKeepsTracks() {
        val plan = DeviceIndex(mapOf(2L to refs.getValue(2), 3L to refs.getValue(3))).plan(setOf(1, 2, 3), refs) { it.startsWith("/int") }
        assertEquals(emptySet<Long>(), plan.gone)
        assertEquals(emptyMap<Long, Long>(), plan.moved)
    }

    @Test
    fun deletedFileDisappearsAndReindexedIsFound() {
        // b ma nowy identyfikator, c zostało usunięte, a jego numer dostał inny plik.
        val device = mapOf(9L to TrackRef("/int/b.mp3", 20), 3L to TrackRef("/int/zupelnie-inny.mp3", 99))
        val plan = DeviceIndex(device).plan(setOf(1, 2, 3), refs) { it.startsWith("/int") }
        assertEquals(setOf(3L), plan.gone)
        assertEquals(mapOf(2L to 9L), plan.moved)
        val d = UserData(stats = mapOf(2L to PlayStat(3, 5, 7), 9L to PlayStat(1, 9, 1)), favorites = setOf(1, 3), playlists = listOf(Playlist("p", "P", listOf(3, 2, 1, 2)))).relink(plan::apply)
        assertEquals(listOf(9L, 1L, 9L), d.playlists[0].trackIds)
        assertEquals(setOf(1L), d.favorites)
        assertEquals(PlayStat(4, 9, 8), d.stats[9])
    }

    @Test
    fun movedFileIsFoundByNameAndSizeUnlessAmbiguous() {
        val ref = TrackRef("/old/x.mp3", 5)
        assertEquals(7L, DeviceIndex(mapOf(7L to TrackRef("/new/X.mp3", 5))).find(ref))
        assertEquals(null, DeviceIndex(mapOf(7L to TrackRef("/n1/x.mp3", 5), 8L to TrackRef("/n2/x.mp3", 5))).find(ref))
    }

    // ---------- Zapis danych ----------

    @Test
    fun storeRoundTripAndPlaylistEditing() {
        val s = store()
        s.device = refs
        val id = s.createPlaylist("Żółta", listOf(1, 2, 3, 2, -5))
        assertEquals(listOf(1L, 2L, 3L, 2L), s.value.playlists[0].trackIds)
        s.movePlaylistItem(id, 0, 2)
        assertEquals(listOf(2L, 3L, 1L, 2L), s.value.playlists[0].trackIds)
        s.removeFromPlaylist(id, 1, 99)
        assertEquals(4, s.value.playlists[0].trackIds.size)
        s.removeFromPlaylist(id, 1, 3)
        s.toggleFavorite(2)
        s.recordPlay(2)
        s.recordListen(2, 1500)
        s.saveRules(RulePlaylist("r", "Rock", listOf(Rule(RuleField.GENRE, RuleOp.CONTAINS, "rock")), sort = TrackSort.YEAR, limit = 5))
        s.flush()
        val r = store()
        assertEquals(s.value, r.value)
        assertEquals(refs.filterKeys { it in setOf(1L, 2L) }, r.refs)
        assertEquals(UserDataStore.Recovery.NONE, r.recovery)
    }

    @Test
    fun deletedPlaylistReturnsToItsPlace() {
        val s = store()
        listOf("a", "b", "c").forEach { s.createPlaylist(it) }
        val b = s.value.playlists[1]
        s.deletePlaylist(b.id)
        s.restorePlaylist(b, 1)
        s.restorePlaylist(b, 1)
        assertEquals(listOf("a", "b", "c"), s.value.playlists.map { it.name })
    }

    @Test
    fun corruptedFileFallsBackToPreviousVersion() {
        val s = store()
        s.createPlaylist("pierwsza"); s.flush()
        s.createPlaylist("druga"); s.flush()
        File(tmp.root, "userdata.json").writeText("{\"stats\":{")
        val r = store()
        assertEquals(UserDataStore.Recovery.FROM_BACKUP, r.recovery)
        assertEquals(listOf("pierwsza"), r.value.playlists.map { it.name })
        assertTrue(File(tmp.root, "userdata-corrupt.json").exists())
        r.flush()
        assertEquals(UserDataStore.Recovery.NONE, store().recovery)
        r.createPlaylist("trzecia"); r.flush()
        assertEquals(listOf("pierwsza", "trzecia"), store().value.playlists.map { it.name })
    }

    // ---------- Kopia zapasowa ----------

    @Test
    fun backupRestoresOnAnotherDevice() {
        val d = UserData(stats = mapOf(1L to PlayStat(5, 50, 500)), favorites = setOf(2), playlists = listOf(Playlist("p", "P", listOf(1, 2, 3))))
        val other = DeviceIndex(mapOf(101L to TrackRef("/sd/a.mp3", 10), 102L to TrackRef("/gdzie-indziej/b.mp3", 20)))
        val r = Backup.read(Backup.write(d, refs), other)
        assertEquals(2 to 1, r.found to r.missing)
        val now = UserData(stats = mapOf(101L to PlayStat(2, 60, 100)), favorites = setOf(7), playlists = listOf(Playlist("q", "Q", listOf(7))))
        val m = Backup.merge(now, r.data)
        assertEquals(PlayStat(5, 60, 500), m.stats[101])
        assertEquals(setOf(7L, 102L), m.favorites)
        assertEquals(listOf("q" to listOf(7L), "p" to listOf(101L, 102L)), m.playlists.map { it.id to it.trackIds })
        assertEquals(m, Backup.merge(m, r.data))
    }

    @Test
    fun foreignFileIsNotABackup() {
        listOf("{}", "abc", "{\"app\":\"X\",\"data\":{}}").forEach { assertTrue(runCatching { Backup.read(it, DeviceIndex(emptyMap())) }.isFailure) }
    }

    // ---------- M3U ----------

    private val lib = listOf(
        track(1, "/storage/emulated/0/Music/A/01.mp3", "Halo", "Łona"),
        track(2, "/storage/emulated/0/Music/B/01.mp3", "Żółć", "Kasia"),
        track(3, "/storage/emulated/0/Music/B/x y+z.mp3", "Ż", "K"),
    )

    @Test
    fun m3uRoundTrip() {
        val text = M3u.write("Moja\nlista", lib)
        assertEquals("Moja lista", M3u.name(text))
        assertEquals(listOf<Long?>(1, 2, 3), M3u.match(M3u.parse(text), lib).map { it?.id })
    }

    @Test
    fun m3uFromOtherPrograms() {
        val text = "\uFEFF#EXTM3U\r\n..\\B\\01.mp3\r\n#EXTINF:12,Lona - HALO\r\nC:\\inne\\nazwa.mp3\r\nfile:///storage/emulated/0/Music/B/x%20y+z.mp3\r\n01.mp3\r\nbrak.mp3\r\n"
        // „01.mp3” pasuje do dwóch plików – nie zgadujemy.
        assertEquals(listOf(2L, 1L, 3L, null, null), M3u.match(M3u.parse(text), lib).map { it?.id })
    }

    // ---------- Reguły ----------

    @Test
    fun rules() {
        val all = listOf(track(1, "/1", genre = "Rock", year = 1995), track(2, "/2", genre = "Pop Rock", year = 2005), track(3, "/3", genre = "Jazz"), track(4, "/4", genre = "rock", year = 0))
        val d = UserData(stats = mapOf(1L to PlayStat(4, 1000)), favorites = setOf(3))
        fun ids(vararg r: Rule, any: Boolean = false, limit: Int = 0) = RulePlaylist("x", "X", r.toList(), !any, limit = limit).tracks(all, d, now = 86_400_000L * 10).map { it.id }
        val rock = Rule(RuleField.GENRE, RuleOp.CONTAINS, "ROCK")
        assertEquals(listOf(1L, 2L, 4L), ids(rock))
        assertEquals(listOf(1L), ids(rock, Rule(RuleField.YEAR, RuleOp.AT_MOST, "2000")))
        assertEquals(listOf(1L, 2L, 3L, 4L), ids(rock, Rule(RuleField.FAVORITE, RuleOp.IS), any = true))
        assertEquals(listOf(3L), ids(Rule(RuleField.GENRE, RuleOp.NOT_CONTAINS, "rock")))
        assertEquals(listOf(2L, 3L, 4L), ids(Rule(RuleField.PLAYS, RuleOp.AT_MOST, "0")))
        assertEquals(listOf(2L, 3L, 4L), ids(Rule(RuleField.PLAYED_DAYS, RuleOp.AT_LEAST, "30")))
        assertEquals(listOf(1L, 2L), ids(rock, limit = 2))
        assertTrue(ids().isEmpty())
    }

    // ---------- Przenikanie ----------

    @Test
    fun crossfadeLength() {
        val a = track(1, "/1", album = 1, no = 1)
        assertEquals(0, Crossfade.length(0, a, track(2, "/2"), 200_000))
        assertEquals(6000, Crossfade.length(6, a, track(2, "/2"), 200_000))
        assertEquals(0, Crossfade.length(6, a, track(2, "/2", album = 1, no = 2), 200_000))
        assertEquals(6000, Crossfade.length(6, a, track(2, "/2", album = 1, no = 5), 200_000))
        assertEquals(2500, Crossfade.length(6, a, track(2, "/2", ms = 10_000), 200_000))
        assertEquals(0, Crossfade.length(6, a, track(2, "/2", ms = 1_000), 200_000))
        assertFalse(Crossfade.length(6, a, null, 200_000) > 0)
    }
}
