package com.blacksingularities.openamp.ui

import android.app.Activity
import android.app.RecoverableSecurityException
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.blacksingularities.openamp.data.TagEditor
import com.blacksingularities.openamp.data.TagField
import com.blacksingularities.openamp.data.TagFile
import com.blacksingularities.openamp.data.Track
import com.blacksingularities.openamp.i18n.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val Track.canEditTags: Boolean get() = id >= 0 && path.substringAfterLast('.').lowercase() in setOf("mp3", "flac")

private fun TagField.label() = when (this) {
    TagField.TITLE -> tr("Tytuł"); TagField.ARTIST -> tr("Wykonawca"); TagField.ALBUM -> tr("Album")
    TagField.ALBUM_ARTIST -> tr("Wykonawca albumu"); TagField.GENRE -> tr("Gatunek"); TagField.YEAR -> tr("Rok")
    TagField.TRACK -> tr("Numer utworu"); TagField.DISC -> tr("Płyta")
}

private fun reason(e: Throwable) = when {
    e is TagFile.Unsupported -> tr("ten plik ma nieobsługiwany format znaczników")
    e.message == "ENOSPC" -> tr("za mało wolnego miejsca")
    else -> e.message ?: e.toString()
}

/** Okno edycji znaczników, zgoda systemu na zapis i przywracanie pliku po przerwanej edycji. */
@Composable
fun TagEditHost(vm: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var work by remember { mutableStateOf<(suspend () -> Unit)?>(null) }
    var broken by remember { mutableStateOf<TagEditor.Interrupted?>(null) }
    LaunchedEffect(Unit) { broken = withContext(Dispatchers.IO) { TagEditor.interrupted() } }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val w = work
        work = null
        if (r.resultCode == Activity.RESULT_OK && w != null) scope.launch { w() }
    }

    /** Zapis w cudzym pliku wymaga zgody: od Androida 11 z góry, w 10 – po pierwszej odmowie. */
    fun withAccess(uri: Uri, block: () -> Unit, done: () -> Unit) {
        val run: suspend () -> Unit = {
            val err = withContext(Dispatchers.IO) { runCatching(block).exceptionOrNull() }
            if (err == null) done()
            else if (err is RecoverableSecurityException) {
                work = {
                    val e = withContext(Dispatchers.IO) { runCatching(block).exceptionOrNull() }
                    if (e == null) done() else vm.message(tr("Nie udało się zapisać znaczników: {0}", reason(e)))
                }
                launcher.launch(IntentSenderRequest.Builder(err.userAction.actionIntent.intentSender).build())
            } else {
                broken = withContext(Dispatchers.IO) { TagEditor.interrupted() }
                vm.message(tr("Nie udało się zapisać znaczników: {0}", reason(err)))
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            work = run
            runCatching { launcher.launch(IntentSenderRequest.Builder(MediaStore.createWriteRequest(context.contentResolver, listOf(uri)).intentSender).build()) }
                .onFailure { work = null; vm.message(tr("Nie udało się zapisać znaczników: {0}", reason(it))) }
        } else scope.launch { run() }
    }

    broken?.let { b ->
        AlertDialog(
            onDismissRequest = { },
            title = { Text(tr("Przerwana edycja znaczników")) },
            text = { Text(tr("Zapis w pliku „{0}” nie został dokończony i plik może być uszkodzony. OpenAMP ma jego pełną kopię sprzed zmiany.", b.name), fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    broken = null
                    withAccess(b.uri, { TagEditor.restore(b) }) { vm.message(tr("Przywrócono plik {0}", b.name)) }
                }) { Text(tr("Przywróć")) }
            },
            dismissButton = { TextButton(onClick = { broken = null }) { Text(tr("Później")) } },
        )
    }

    val track = vm.tagEdit ?: return
    var before by remember(track.id) { mutableStateOf<Map<TagField, String>?>(null) }
    val now = remember(track.id) { mutableStateMapOf<TagField, String>() }
    LaunchedEffect(track.id) {
        runCatching { withContext(Dispatchers.IO) { TagEditor.read(track.uri) } }
            .onSuccess { now.putAll(it); before = it }
            .onFailure { vm.tagEdit = null; vm.message(tr("Nie można edytować: {0}", reason(it))) }
    }
    val old = before ?: return
    AlertDialog(
        onDismissRequest = { vm.tagEdit = null },
        title = { Text(tr("Edytuj znaczniki")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(TagField.TITLE, TagField.ARTIST, TagField.ALBUM, TagField.ALBUM_ARTIST, TagField.GENRE).forEach { f ->
                    OutlinedTextField(now[f].orEmpty(), { now[f] = it }, label = { Text(f.label()) }, singleLine = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(TagField.YEAR, TagField.TRACK, TagField.DISC).forEach { f ->
                        OutlinedTextField(
                            now[f].orEmpty(), { now[f] = it }, label = { Text(f.label(), maxLines = 1, fontSize = 11.sp) }, singleLine = true, modifier = Modifier.weight(1f),
                            keyboardOptions = KeyboardOptions(keyboardType = if (now[f].orEmpty().all { it.isDigit() }) KeyboardType.Number else KeyboardType.Text),
                        )
                    }
                }
                Text(tr("Zmiany zapisują się w samym pliku. Okładka i pozostałe znaczniki zostają bez zmian."), fontSize = 11.sp, color = Flat.Dim)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val changes = now.filter { (k, v) -> v.trim() != old[k] }.toMap()
                vm.tagEdit = null
                when {
                    changes.isEmpty() -> Unit
                    vm.player.state.value.trackId == track.id -> vm.message(tr("Nie można zmienić pliku, który jest właśnie odtwarzany – włącz inny utwór"))
                    else -> withAccess(track.uri, { TagEditor.write(track, changes) }) { vm.message(tr("Zapisano znaczniki")) }
                }
            }) { Text(tr("Zapisz")) }
        },
        dismissButton = { TextButton(onClick = { vm.tagEdit = null }) { Text(tr("Anuluj")) } },
    )
}
