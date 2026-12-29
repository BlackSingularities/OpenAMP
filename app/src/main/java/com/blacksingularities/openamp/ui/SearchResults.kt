package com.blacksingularities.openamp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.blacksingularities.openamp.Graph
import com.blacksingularities.openamp.ai.Curation
import com.blacksingularities.openamp.data.LibraryOps
import com.blacksingularities.openamp.data.ListKind
import com.blacksingularities.openamp.data.NamedList
import com.blacksingularities.openamp.data.Search
import com.blacksingularities.openamp.data.Smart
import com.blacksingularities.openamp.data.SmartList
import com.blacksingularities.openamp.data.Track
import com.blacksingularities.openamp.data.UserData
import com.blacksingularities.openamp.i18n.plural
import com.blacksingularities.openamp.i18n.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Wszystkie listy aplikacji i to, na których z nich są poszczególne utwory. */
class SearchScope(val lists: List<NamedList> = emptyList(), val membership: Map<Long, List<String>> = emptyMap())

/** Zbiera listy w tle: grupowanie dużej biblioteki trwa zbyt długo jak na wątek interfejsu. */
@Composable
fun rememberSearchScope(vm: MainViewModel, enabled: Boolean): SearchScope {
    val all by vm.tracks.collectAsState()
    val data by vm.userData.collectAsState()
    val cur by Graph.curator.state.collectAsState()
    // Liczniki odtworzeń zmieniają się co minutę słuchania – same w sobie nie wymagają przeliczania.
    val scope by produceState(SearchScope(), enabled, all, data.playlists, data.rulePlaylists, data.favorites, data.disliked, cur) {
        if (enabled) value = withContext(Dispatchers.Default) { collectLists(all, data, cur) }
    }
    return scope
}

private fun collectLists(all: List<Track>, data: UserData, cur: Curation): SearchScope {
    val known = all.mapTo(HashSet()) { it.id }
    fun present(ids: List<Long>) = ids.filter { it in known }
    fun ids(tracks: List<Track>) = tracks.map { it.id }
    val lists = buildList {
        data.playlists.forEach { add(NamedList(ListKind.PLAYLIST, it.id, it.name, present(it.trackIds))) }
        SmartList.entries.forEach { add(NamedList(ListKind.SMART, it.name, it.label(), ids(LibraryOps.smart(all, it, data)))) }
        data.rulePlaylists.forEach { add(NamedList(ListKind.SMART, "rule:" + it.id, it.name, ids(it.tracks(all, data)))) }
        cur.mixes.forEach { add(NamedList(ListKind.MIX, "ai:" + it.id, it.title, present(it.trackIds))) }
        Smart.mixes(all, data).forEach { add(NamedList(ListKind.MIX, it.id, tr(it.title), ids(it.tracks))) }
        cur.categories.forEach { add(NamedList(ListKind.CATEGORY, it.id, it.name, present(it.trackIds))) }
        LibraryOps.albums(all).forEach { add(NamedList(ListKind.ALBUM, it.id.toString(), it.title, ids(it.tracks))) }
        LibraryOps.artists(all).forEach { add(NamedList(ListKind.ARTIST, it.key, it.name, ids(it.tracks))) }
        LibraryOps.genres(all).forEach { add(NamedList(ListKind.GENRE, it.key, it.name, ids(it.tracks))) }
        LibraryOps.folders(all).forEach { add(NamedList(ListKind.FOLDER, it.key, it.name, ids(it.tracks))) }
    }
    return SearchScope(lists, Search.membership(lists))
}

/** Podpis utworu w wynikach: pierwsze listy, na których się znajduje. */
fun SearchScope.note(trackId: Long): String? {
    val names = membership[trackId] ?: return null
    val more = names.size - 2
    return tr("Na listach: {0}", names.take(2).joinToString(", ") + if (more > 0) " +$more" else "")
}

private fun ListKind.label() = when (this) {
    ListKind.PLAYLIST -> tr("Playlista")
    ListKind.SMART -> tr("Inteligentna playlista")
    ListKind.MIX -> tr("Miks")
    ListKind.CATEGORY -> tr("Kategoria AI")
    ListKind.ALBUM -> tr("Album")
    ListKind.ARTIST -> tr("Wykonawca")
    ListKind.GENRE -> tr("Gatunek")
    ListKind.FOLDER -> tr("Folder")
}

private fun ListKind.icon(): ImageVector = when (this) {
    ListKind.PLAYLIST -> Icons.AutoMirrored.Rounded.PlaylistPlay
    ListKind.SMART -> Icons.Rounded.Star
    ListKind.MIX -> Icons.Rounded.AutoAwesome
    ListKind.CATEGORY -> Icons.Rounded.Category
    ListKind.ALBUM -> Icons.Rounded.Album
    ListKind.ARTIST -> Icons.Rounded.Person
    ListKind.GENRE -> Icons.Rounded.Style
    ListKind.FOLDER -> Icons.Rounded.Folder
}

private fun ListKind.detail() = when (this) {
    ListKind.PLAYLIST -> DetailKind.PLAYLIST
    ListKind.SMART -> DetailKind.SMART
    ListKind.MIX -> DetailKind.MIX
    ListKind.CATEGORY -> DetailKind.CATEGORY
    ListKind.ALBUM -> DetailKind.ALBUM
    ListKind.ARTIST -> DetailKind.ARTIST
    ListKind.GENRE -> DetailKind.GENRE
    ListKind.FOLDER -> DetailKind.FOLDER
}

/** Pole wyszukiwania i wybór zakresu: wszystkie listy naraz albo tylko otwarta. */
@Composable
fun SearchField(vm: MainViewModel, modifier: Modifier) {
    val s by vm.settings.collectAsState()
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    // Po powrocie z listy otwartej z wyników klawiatura nie zasłania ich ponownie.
    LaunchedEffect(Unit) { if (vm.query.isEmpty()) focus.requestFocus() }
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().clip(Shapes.Pill).background(Flat.Block).padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Search, null, tint = Flat.Dim, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
                if (vm.query.isEmpty()) Text(if (s.searchAll) tr("Szukaj we wszystkich listach") else tr("Szukaj na tej liście"), color = Flat.Faded, fontSize = 14.sp)
                BasicTextField(
                    vm.query, { vm.query = it }, singleLine = true,
                    textStyle = TextStyle(color = Flat.Fg, fontSize = 14.sp), cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
            RoundButton(Icons.Rounded.Close, tr("Zamknij"), { vm.closeSearch() }, background = Color.Transparent, size = 36.dp)
        }
        Row(Modifier.padding(top = 6.dp)) {
            Segmented(listOf(true, false), s.searchAll, { if (it) tr("Wszystkie listy") else tr("Ta lista") }) { on -> vm.updateSettings { it.copy(searchAll = on) } }
        }
    }
}

/** Akcje dla wszystkich znalezionych utworów naraz. */
@Composable
fun SearchActions(vm: MainViewModel, found: List<Track>, onSelect: () -> Unit) {
    var naming by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    if (naming) NameDialog(tr("Nowa playlista"), tr("Nazwa playlisty"), vm.query.trim(), { naming = false }) { name ->
        Graph.userData.createPlaylist(name, found.map { it.id })
        vm.message(tr("Dodano do playlisty {0}", name))
        naming = false
    }
    LazyRow(contentPadding = PaddingValues(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        item { PillButton(tr("Nowa bieżąca lista"), { focusManager.clearFocus(); vm.playAsNewQueue(found) }, icon = Icons.AutoMirrored.Rounded.PlaylistPlay, active = true, compact = true) }
        item { PillButton(null, { vm.player.enqueue(found); vm.message(tr("Dodano do kolejki")) }, icon = Icons.AutoMirrored.Rounded.QueueMusic, label = tr("Dodaj wyniki do kolejki"), compact = true) }
        item { PillButton(null, { naming = true }, icon = Icons.AutoMirrored.Rounded.PlaylistAdd, label = tr("Zapisz wyniki jako playlistę"), compact = true) }
        item { PillButton(tr("Wybierz"), onSelect, compact = true) }
    }
}

/** Listy pasujące do zapytania nazwą – poziomy rząd nad utworami. */
@Composable
fun MatchedLists(vm: MainViewModel, lists: List<NamedList>) {
    LazyRow(
        Modifier.padding(bottom = 6.dp), contentPadding = PaddingValues(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(lists, key = { "${it.kind}_${it.key}" }) { l ->
            Row(
                Modifier.reactive(null) { vm.open(Route.Detail(l.kind.detail(), l.key)) }.clip(Shapes.Medium).background(Flat.Block)
                    .padding(horizontal = 10.dp, vertical = 7.dp).widthIn(max = 220.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(l.kind.icon(), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(l.name, color = Flat.Fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, lineHeight = 16.sp)
                    Text("${l.kind.label()} · " + plural(l.trackIds.size, "{0} utwór", "{0} utwory", "{0} utworów"), color = Flat.Dim, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, lineHeight = 13.sp)
                }
            }
        }
    }
}
