package com.blacksingularities.openamp.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.blacksingularities.openamp.Graph
import com.blacksingularities.openamp.data.LibraryOps
import com.blacksingularities.openamp.data.SmartList
import com.blacksingularities.openamp.data.ViewMode
import com.blacksingularities.openamp.i18n.plural
import com.blacksingularities.openamp.i18n.tr

@Composable
fun DetailScreen(vm: MainViewModel, route: Route.Detail, bottomPadding: Dp) {
    val all by vm.tracks.collectAsState()
    val data by vm.userData.collectAsState()
    val s by vm.settings.collectAsState()

    val cur by Graph.curator.state.collectAsState()
    val rules = if (route.kind == DetailKind.SMART) data.rulePlaylists.firstOrNull { "rule:" + it.id == route.key } else null
    // Utwory playlisty razem z miejscem w zapisanej liście: część może być ukryta albo na wyjętej karcie.
    val entries = remember(route, all, data.playlists) {
        if (route.kind != DetailKind.PLAYLIST) emptyList() else {
            val byId = all.associateBy { it.id }
            data.playlists.firstOrNull { it.id == route.key }?.trackIds.orEmpty().mapIndexedNotNull { i, id -> byId[id]?.let { i to it } }
        }
    }
    val (title, subtitle, tracks) = remember(route, all, data, cur) {
        when (route.kind) {
            DetailKind.ALBUM -> {
                val a = LibraryOps.albums(all.filter { it.albumId.toString() == route.key }).firstOrNull()
                Triple(a?.title ?: "", listOfNotNull(a?.artist, a?.year?.takeIf { it > 0 }?.toString()).joinToString(" • "), a?.tracks ?: emptyList())
            }
            DetailKind.ARTIST -> {
                val g = LibraryOps.artists(all).firstOrNull { it.key == route.key }
                Triple(g?.name ?: "", tr("Wykonawca"), g?.tracks ?: emptyList())
            }
            DetailKind.GENRE -> {
                val g = LibraryOps.genres(all).firstOrNull { it.key == route.key }
                Triple(g?.name ?: "", tr("Gatunek"), g?.tracks ?: emptyList())
            }
            DetailKind.FOLDER -> {
                val g = LibraryOps.folders(all).firstOrNull { it.key == route.key }
                Triple(g?.name ?: "", route.key, g?.tracks ?: emptyList())
            }
            DetailKind.PLAYLIST -> {
                val p = data.playlists.firstOrNull { it.id == route.key }
                Triple(p?.name ?: "", tr("Playlisty"), entries.map { it.second })
            }
            DetailKind.MIX -> {
                val byId = all.associateBy { it.id }
                if (route.key.startsWith("ai:")) {
                    val m = cur.mixes.firstOrNull { it.id == route.key.removePrefix("ai:") }
                    Triple(m?.title ?: "", m?.subtitle ?: "", m?.trackIds?.mapNotNull { byId[it] } ?: emptyList())
                } else {
                    val m = com.blacksingularities.openamp.data.Smart.mixes(all, data).firstOrNull { it.id == route.key }
                    Triple(m?.let { tr(it.title) } ?: "", m?.let { tr(it.subtitle) } ?: "", m?.tracks ?: emptyList())
                }
            }
            DetailKind.CATEGORY -> {
                val byId = all.associateBy { it.id }
                val c = cur.categories.firstOrNull { it.id == route.key }
                Triple(c?.name ?: "", c?.description?.ifBlank { null } ?: tr("Kategorie AI"), c?.trackIds?.mapNotNull { byId[it] } ?: emptyList())
            }
            DetailKind.SMART -> if (route.key.startsWith("rule:")) Triple(rules?.name ?: "", tr("Inteligentna playlista"), rules?.tracks(all, data) ?: emptyList()) else {
                val k = SmartList.valueOf(route.key)
                Triple(k.label(), tr("Inteligentne playlisty"), LibraryOps.smart(all, k, data))
            }
        }
    }
    var renaming by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var editRules by remember { mutableStateOf(false) }
    if (editRules && rules != null) RuleEditor(vm, rules) { editRules = false }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri -> if (uri != null) vm.exportM3u(uri, title, tracks) }
    if (renaming) NameDialog(tr("Zmień nazwę"), tr("Nazwa playlisty"), title, { renaming = false }) {
        Graph.userData.renamePlaylist(route.key, it); renaming = false
    }

    val header: @Composable () -> Unit = {
        Column {
            Box(Modifier.fillMaxWidth().height(230.dp)) {
                val cover = tracks.firstOrNull()
                Artwork(cover, Modifier.fillMaxSize().blur(40.dp), size = 360, shape = RoundedCornerShape(0.dp))
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.25f), MaterialTheme.colorScheme.background)),
                    ),
                )
                Row(Modifier.align(Alignment.BottomStart).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.Bottom) {
                    Artwork(cover, Modifier.size(112.dp), size = 500, shape = Shapes.Large)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(subtitle, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(title, fontSize = 20.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold, color = Flat.Fg, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(Modifier.statusBarsPadding().padding(4.dp).fillMaxWidth()) {
                    IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr("Wstecz"), tint = Flat.Fg) }
                    Spacer(Modifier.weight(1f))
                    if (route.kind == DetailKind.PLAYLIST || rules != null) Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, tr("Więcej"), tint = Flat.Fg) }
                        CompactMenu(menu, { menu = false }) {
                            if (rules != null) CMenuItem(tr("Edytuj reguły"), Icons.Rounded.Edit) { menu = false; editRules = true }
                            else CMenuItem(tr("Zmień nazwę"), Icons.Rounded.Edit) { menu = false; renaming = true }
                            CMenuItem(tr("Eksportuj (M3U)"), Icons.Rounded.FileUpload, enabled = tracks.isNotEmpty()) {
                                menu = false; export.launch(title.replace(Regex("[\\\\/:*?\"<>|]"), "_") + ".m3u8")
                            }
                            CMenuItem(tr("Usuń playlistę"), Icons.Rounded.Delete, danger = true) {
                                menu = false; vm.back(); if (rules != null) vm.deleteRules(rules.id) else vm.deletePlaylist(route.key)
                            }
                        }
                    }
                }
            }
            PlayHeader(vm, tracks)
        }
    }

    TrackCollection(
        vm, tracks,
        mode = if (route.kind == DetailKind.ALBUM) ViewMode.LIST else s.trackView.let { if (it == ViewMode.GRID || it == ViewMode.GRID_LARGE) ViewMode.LIST else it },
        padding = PaddingValues(bottom = bottomPadding + 16.dp),
        header = header,
        showArt = route.kind != DetailKind.ALBUM,
        numbered = route.kind == DetailKind.ALBUM,
        menuExtra = if (route.kind == DetailKind.PLAYLIST) { index ->
            { close -> MenuItem(tr("Usuń z playlisty"), Icons.Rounded.RemoveCircleOutline) { entries.getOrNull(index)?.let { (raw, t) -> Graph.userData.removeFromPlaylist(route.key, raw, t.id) }; close() } }
        } else null,
        onMove = if (route.kind == DetailKind.PLAYLIST) { from, to ->
            if (from in entries.indices && to in entries.indices) Graph.userData.movePlaylistItem(route.key, entries[from].first, entries[to].first)
        } else null,
    )
}
