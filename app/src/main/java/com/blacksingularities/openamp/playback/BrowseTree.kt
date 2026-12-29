package com.blacksingularities.openamp.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.blacksingularities.openamp.Graph
import com.blacksingularities.openamp.data.LibraryOps
import com.blacksingularities.openamp.data.Search
import com.blacksingularities.openamp.data.SmartList
import com.blacksingularities.openamp.data.Track
import com.blacksingularities.openamp.i18n.plural
import com.blacksingularities.openamp.i18n.tr
import com.blacksingularities.openamp.ui.label

/**
 * Biblioteka dla Android Auto i innych kontrolerów: playlisty, albumy, wykonawcy, utwory.
 * Identyfikator utworu na liście ma postać „lista|id”, więc jego wybranie gra całą listę od tego miejsca.
 */
object BrowseTree {
    const val ROOT = "root"
    private const val PLAYLISTS = "playlists"
    private const val ALBUMS = "albums"
    private const val ARTISTS = "artists"
    private const val ALL = "all"
    private const val SEARCH = "search:"
    private const val SEP = '|'

    /** Kontroler dostaje listy w jednym kawałku – bardzo długie nie mieszczą się w komunikacji między procesami. */
    private const val MAX_PAGE = 200

    fun root(): MediaItem = folder(ROOT, "OpenAMP", null, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)

    suspend fun children(id: String, page: Int, pageSize: Int): List<MediaItem>? {
        Graph.ensureScanned()
        val all = Graph.library.tracks.value
        val data = Graph.userData.value
        val from = page.coerceAtLeast(0).toLong() * pageSize.coerceAtLeast(1)
        fun <T> List<T>.page() = if (from >= size) emptyList() else drop(from.toInt()).take(minOf(pageSize.coerceAtLeast(1), MAX_PAGE))
        return when (id) {
            ROOT -> listOf(
                folder(PLAYLISTS, tr("Playlisty"), null, MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
                folder(ALBUMS, tr("Albumy"), null, MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS),
                folder(ARTISTS, tr("Wykonawcy"), null, MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS),
                folder(ALL, tr("Wszystkie utwory"), null, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
            )
            PLAYLISTS -> (data.playlists.map { "pl:${it.id}" to it.name } + data.rulePlaylists.map { "rules:${it.id}" to it.name } +
                SmartList.entries.map { "smart:${it.name}" to it.label() })
                .page().map { (key, name) -> group(key, name, tracks(key).orEmpty(), MediaMetadata.MEDIA_TYPE_PLAYLIST) }
            ALBUMS -> LibraryOps.albums(all).sortedBy { it.title.lowercase() }.page().map { group("album:${it.id}", it.title, it.tracks, MediaMetadata.MEDIA_TYPE_ALBUM, it.artist) }
            ARTISTS -> LibraryOps.artists(all).sortedBy { it.name.lowercase() }.page().map { group("artist:${it.key}", it.name, it.tracks, MediaMetadata.MEDIA_TYPE_ARTIST) }
            else -> tracks(id)?.page()?.map { it.browseItem(id) }
        }
    }

    suspend fun item(id: String): MediaItem? {
        if (id == ROOT) return root()
        Graph.ensureScanned()
        val key = id.substringBeforeLast(SEP, "")
        return id.substringAfterLast(SEP).toLongOrNull()?.let { Graph.library.get(it) }?.browseItem(key)
    }

    /** Utwory listy o danym kluczu; null – nie ma takiej listy. */
    private fun tracks(key: String): List<Track>? {
        val all = Graph.library.tracks.value
        val data = Graph.userData.value
        val v = key.substringAfter(':')
        return when {
            key == ALL -> all
            key.startsWith(SEARCH) -> Search.tracks(all, v)
            key.startsWith("pl:") -> data.playlists.firstOrNull { it.id == v }?.trackIds?.mapNotNull { Graph.library.get(it) }
            key.startsWith("rules:") -> data.rulePlaylists.firstOrNull { it.id == v }?.tracks(all, data)
            key.startsWith("smart:") -> SmartList.entries.firstOrNull { it.name == v }?.let { LibraryOps.smart(all, it, data) }
            key.startsWith("album:") -> LibraryOps.albums(all.filter { it.albumId.toString() == v }).firstOrNull()?.tracks
            key.startsWith("artist:") -> LibraryOps.artists(all).firstOrNull { it.key == v }?.tracks
            else -> null
        }
    }

    suspend fun search(query: String): List<MediaItem> {
        Graph.ensureScanned()
        return Search.tracks(Graph.library.tracks.value, query).take(MAX_PAGE).map { it.browseItem(SEARCH + query) }
    }

    /** Lista i miejsce startu dla elementu wybranego w samochodzie; null – zwykły element kolejki. */
    suspend fun queueFor(item: MediaItem): Pair<List<Track>, Int>? {
        val query = item.requestMetadata.searchQuery
        val id = item.mediaId
        if (query == null && SEP !in id) return null
        Graph.ensureScanned()
        if (query != null) {
            val all = Graph.library.tracks.value
            // „Włącz muzykę” bez nazwy – wszystko w losowej kolejności.
            val list = if (query.isBlank()) all.shuffled() else Search.tracks(all, query).ifEmpty { byNames(all, query) }
            return list to 0
        }
        val track = id.substringAfterLast(SEP).toLongOrNull()
        val list = tracks(id.substringBeforeLast(SEP)).orEmpty()
        val at = list.indexOfFirst { it.id == track }
        return if (at >= 0) list to at else track?.let { Graph.library.get(it) }?.let { listOf(it) to 0 }
    }

    /** Polecenie głosowe zwykle zawiera słowa spoza tytułu („zagraj…”) – lista lub wykonawca, których nazwa w nim jest. */
    private fun byNames(all: List<Track>, query: String): List<Track> {
        val q = Search.fold(query)
        val data = Graph.userData.value
        data.playlists.firstOrNull { it.name.isNotBlank() && Search.fold(it.name) in q }?.let { return tracks("pl:${it.id}").orEmpty() }
        return LibraryOps.artists(all).filter { it.name.length > 2 && Search.fold(it.name) in q }.maxByOrNull { it.name.length }?.tracks.orEmpty()
    }

    private fun Track.browseItem(list: String): MediaItem {
        val base = toMediaItem()
        return base.buildUpon().setMediaId("$list$SEP$id").setUri(null as Uri?)
            .setMediaMetadata(base.mediaMetadata.buildUpon().setArtworkUri(ArtProvider.uri(id)).build()).build()
    }

    private fun group(key: String, name: String, list: List<Track>, type: Int, subtitle: String? = null) =
        folder(key, name, subtitle ?: plural(list.size, "{0} utwór", "{0} utwory", "{0} utworów"), type, list.firstOrNull()?.let { ArtProvider.uri(it.id) })

    private fun folder(id: String, title: String, subtitle: String?, type: Int, art: Uri? = null): MediaItem = MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setSubtitle(subtitle).setArtworkUri(art)
                .setIsBrowsable(true).setIsPlayable(false).setMediaType(type).build(),
        ).build()
}
