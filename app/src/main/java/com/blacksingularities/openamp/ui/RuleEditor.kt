package com.blacksingularities.openamp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.blacksingularities.openamp.Graph
import com.blacksingularities.openamp.data.Rule
import com.blacksingularities.openamp.data.RuleField
import com.blacksingularities.openamp.data.RuleOp
import com.blacksingularities.openamp.data.RulePlaylist
import com.blacksingularities.openamp.data.TrackSort
import com.blacksingularities.openamp.i18n.tr
import java.util.UUID

private fun RuleField.label() = when (this) {
    RuleField.TITLE -> tr("Tytuł"); RuleField.ARTIST -> tr("Wykonawca"); RuleField.ALBUM -> tr("Album")
    RuleField.GENRE -> tr("Gatunek"); RuleField.FOLDER -> tr("Folder"); RuleField.YEAR -> tr("Rok")
    RuleField.MINUTES -> tr("Długość (min)"); RuleField.PLAYS -> tr("Liczba odtworzeń")
    RuleField.ADDED_DAYS -> tr("Dodano (dni temu)"); RuleField.PLAYED_DAYS -> tr("Grano (dni temu)"); RuleField.FAVORITE -> tr("Ulubiony")
}

private fun RuleOp.label() = when (this) {
    RuleOp.CONTAINS -> tr("zawiera"); RuleOp.NOT_CONTAINS -> tr("nie zawiera")
    RuleOp.AT_LEAST -> tr("co najmniej"); RuleOp.AT_MOST -> tr("co najwyżej")
    RuleOp.IS -> tr("tak"); RuleOp.IS_NOT -> tr("nie")
}

private val limits = listOf(0, 25, 50, 100, 200, 500)

/** Tworzenie i edycja inteligentnej playlisty: warunki, kolejność i limit, z podglądem liczby utworów. */
@Composable
fun RuleEditor(vm: MainViewModel, initial: RulePlaylist?, onDismiss: () -> Unit) {
    val all by vm.tracks.collectAsState()
    val data by vm.userData.collectAsState()
    var p by remember { mutableStateOf(initial ?: RulePlaylist(UUID.randomUUID().toString(), "", listOf(Rule(RuleField.GENRE, RuleOp.CONTAINS)))) }
    // Niewypełniony warunek pasowałby do wszystkiego – nie bierze udziału w wyborze.
    val ready = p.copy(rules = p.rules.filter { it.field == RuleField.FAVORITE || it.value.isNotBlank() })
    val found = remember(ready, all, data) { ready.tracks(all, data) }
    fun set(i: Int, r: Rule) { p = p.copy(rules = p.rules.toMutableList().apply { this[i] = r }) }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.imePadding().padding(14.dp).widthIn(max = 520.dp).fillMaxWidth().clip(Shapes.XLarge).background(Compact.Menu).padding(14.dp)) {
            Text(tr("Inteligentna playlista"), color = Flat.Fg, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(p.name, { p = p.copy(name = it) }, label = { Text(tr("Nazwa playlisty")) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                Segmented(listOf(true, false), p.matchAll, { if (it) tr("Wszystkie warunki") else tr("Dowolny warunek") }) { p = p.copy(matchAll = it) }
                p.rules.forEachIndexed { i, r ->
                    Row(Modifier.fillMaxWidth().clip(Shapes.Medium).background(Flat.Fg.copy(alpha = 0.06f)).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Pick(RuleField.entries, r.field, { it.label() }) { f -> set(i, Rule(f, if (r.op in f.ops) r.op else f.ops[0], if (f.ops == r.field.ops) r.value else "")) }
                        Pick(r.field.ops, r.op, { it.label() }) { set(i, r.copy(op = it)) }
                        if (r.field == RuleField.FAVORITE) Spacer(Modifier.weight(1f))
                        else BasicTextField(
                            r.value, { set(i, r.copy(value = it)) }, singleLine = true,
                            textStyle = TextStyle(color = Flat.Fg, fontSize = 14.sp), cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(keyboardType = if (r.field.ops == RuleOp.NUMBER) KeyboardType.Decimal else KeyboardType.Text),
                            modifier = Modifier.weight(1f).clip(Shapes.Small).background(Flat.Fg.copy(alpha = 0.08f)).padding(horizontal = 8.dp, vertical = 8.dp),
                        )
                        RoundButton(Icons.Rounded.Close, tr("Usuń warunek"), { p = p.copy(rules = p.rules.filterIndexed { n, _ -> n != i }) }, background = Color.Transparent, size = 34.dp, iconSize = 16.dp, enabled = p.rules.size > 1)
                    }
                }
                PillButton(tr("Dodaj warunek"), { p = p.copy(rules = p.rules + Rule(RuleField.ARTIST, RuleOp.CONTAINS)) }, icon = Icons.Rounded.Add, compact = true)
                SetDropdown(Icons.AutoMirrored.Rounded.Sort, tr("Sortowanie"), TrackSort.entries, p.sort, { it.label() }) { p = p.copy(sort = it) }
                SetSwitch(Icons.Rounded.SwapVert, tr("Odwrotna kolejność"), null, p.desc) { p = p.copy(desc = it) }
                SetDropdown(Icons.Rounded.Tag, tr("Limit utworów"), limits, p.limit, { if (it == 0) tr("Bez limitu") else it.toString() }) { p = p.copy(limit = it) }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Pasuje: {0}", found.size), color = MaterialTheme.colorScheme.primary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text(tr("Anuluj")) }
                TextButton(enabled = p.name.isNotBlank() && ready.rules.isNotEmpty(), onClick = { Graph.userData.saveRules(ready.copy(name = p.name.trim())); onDismiss() }) { Text(tr("Zapisz")) }
            }
        }
    }
}

@Composable
private fun <T> Pick(options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Text(
            label(selected) + " ▾", color = Flat.Fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
            modifier = Modifier.clip(Shapes.Small).clickable { open = true }.widthIn(max = 112.dp).heightIn(min = 36.dp).padding(horizontal = 6.dp, vertical = 9.dp),
        )
        CompactMenu(open, { open = false }) { options.forEach { o -> CMenuItem(label(o), checked = o == selected) { open = false; onPick(o) } } }
    }
}
