package com.blacksingularities.openamp.ui

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.layout.RowScope
import androidx.compose.animation.animateColorAsState
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import com.blacksingularities.openamp.Graph
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.blacksingularities.openamp.i18n.I18n
import com.blacksingularities.openamp.i18n.tr
import com.blacksingularities.openamp.ui.theme.OpenAmpTheme
import com.blacksingularities.openamp.update.UpdateState

private val audioPermission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

@Composable
fun AppRoot(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val artAccent by vm.artAccent.collectAsState()
    val accent = if (s.artworkColors) artAccent ?: s.accent else s.accent
    // Odczyt stanu języka – zmiana przerysowuje całe drzewo.
    @Suppress("UNUSED_VARIABLE") val english = I18n.english

    OpenAmpTheme(accent, s.theme) {
        com.blacksingularities.openamp.feedback.CrashReportPrompt()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val context = LocalContext.current
            var granted by remember {
                mutableStateOf(ContextCompat.checkSelfPermission(context, audioPermission) == android.content.pm.PackageManager.PERMISSION_GRANTED)
            }
            val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
                granted = res[audioPermission] == true
                if (granted) vm.rescan()
            }
            LaunchedEffect(Unit) {
                if (!granted) {
                    val perms = buildList {
                        add(audioPermission)
                        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    launcher.launch(perms.toTypedArray())
                }
            }
            if (!granted) {
                PermissionScreen(
                    onRequest = { launcher.launch(arrayOf(audioPermission)) },
                    onSettings = {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    },
                )
                return@Surface
            }
            Main(vm)
        }
    }
}

@Composable
private fun Main(vm: MainViewModel) {
    val snackbar = remember { SnackbarHostState() }
    val track by vm.currentTrack.collectAsState()
    val hints = remember { HintState() }
    LaunchedEffect(Unit) { 
        // Nowy komunikat zastępuje poprzedni – „Cofnij” musi pojawić się od razu po akcji.
        vm.messages.collectLatest { m ->
            val r = snackbar.showSnackbar(m.text, m.undo?.let { tr("Cofnij") }, duration = if (m.undo != null) SnackbarDuration.Long else SnackbarDuration.Short)
            if (r == SnackbarResult.ActionPerformed) m.undo?.invoke()
        }
    }
    BackHandler(enabled = vm.menuOpen || vm.queueOpen || vm.stack.size > 1) { vm.back() }
    val onPlayer = vm.route == Route.Player
    // Faktyczna wysokość dolnego paska (zależy od skali czcionki), żeby treść nigdy pod niego nie wchodziła.
    val density = androidx.compose.ui.platform.LocalDensity.current
    val navInset = androidx.compose.foundation.layout.WindowInsets.navigationBars.getBottom(density)
    var barH by remember { mutableStateOf(50.dp) }
    val bottom = barH + if (track != null && !onPlayer) 66.dp else 0.dp
    val ps by vm.player.state.collectAsState()
    val autoHide = vm.settings.collectAsState().value.autoHideBar
    var lastTouch by remember { mutableStateOf(System.currentTimeMillis()) }
    var barHidden by remember { mutableStateOf(false) }
    LaunchedEffect(onPlayer, ps.isPlaying, autoHide, lastTouch, vm.menuOpen) {
        barHidden = false
        if (!onPlayer || !ps.isPlaying || !autoHide || vm.menuOpen) return@LaunchedEffect
        kotlinx.coroutines.delay(5000)
        barHidden = true
    }

    CompositionLocalProvider(LocalHints provides hints) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).onAnyTouch { lastTouch = System.currentTimeMillis() }) {
            AnimatedContent(
                vm.route to vm.stack.size,
                transitionSpec = {
                    val forward = targetState.second >= initialState.second
                    (slideInHorizontally(tween(240)) { if (forward) it / 5 else -it / 5 } + fadeIn(tween(240))) togetherWith
                        (slideOutHorizontally(tween(240)) { if (forward) -it / 5 else it / 5 } + fadeOut(tween(180)))
                },
                contentKey = { it.first },
                label = "route",
            ) { (r, _) ->
                Box(Modifier.fillMaxSize().navigationBarsPadding()) {
                    when (r) {
                        Route.Player -> AmbientHost(vm, vm.settings.value.ambient) { NowPlayingScreen(vm, bottom) }
                        Route.Library -> LibraryScreen(vm, bottom)
                        is Route.Detail -> DetailScreen(vm, r, bottom)
                        Route.Settings -> SettingsScreen(vm, bottom)
                        Route.Equalizer -> EqualizerScreen(vm, bottom)
                        Route.Stats -> StatsScreen(vm, bottom)
                        Route.Queue -> QueuePage(vm, bottom)
                    }
                }
            }
            Column(Modifier.align(Alignment.BottomCenter)) {
                AnimatedVisibility(track != null && !onPlayer, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                    MiniPlayer(vm)
                }
                AnimatedVisibility(!barHidden, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(tween(400))) {
                    BottomBar(vm, Modifier.onSizeChanged { sz ->
                        // Pomiar obejmuje wcięcie systemowe, a treść ma już własne navigationBarsPadding.
                        barH = with(density) { (sz.height - navInset).coerceAtLeast(0).toDp() }
                    })
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = bottom))
            HintBubble(hints, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 8.dp))
        }
    }
    if (vm.menuOpen) MenuSheet(vm)
    DeleteHost(vm)
    TagEditHost(vm)
    UpdateDialog(vm)
}

/** Dolny pasek: biblioteka, korektor, szukaj, menu – płaskie ikony na czarnej pigułce. */
@Composable
private fun BottomBar(vm: MainViewModel, modifier: Modifier = Modifier) {
    val r = vm.route
    // Pasek na całą szerokość, wtopiony w dolną krawędź (tło sięga pod systemowy pasek nawigacji).
    Row(
        modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).navigationBarsPadding()
            .padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val inLibrary = r == Route.Library || r is Route.Detail || r == Route.Stats || r == Route.Queue
        TabItem(Icons.Rounded.GridView, tr("Biblioteka"), inLibrary) {
            if (r == Route.Library) vm.nowPlayingOpen = true else vm.goTab(Route.Library)
        }
        TabItem(Icons.Rounded.Equalizer, tr("Korektor"), r == Route.Equalizer) {
            if (r == Route.Equalizer) vm.nowPlayingOpen = true else vm.goTab(Route.Equalizer)
        }
        TabItem(Icons.Rounded.Search, tr("Szukaj"), vm.searchVisible) {
            if (vm.searchVisible) vm.closeSearch() else vm.openSearch()
        }
        TabItem(Icons.Rounded.Menu, tr("Menu"), vm.menuOpen) { vm.menuOpen = true }
    }
}

/** Styl wspólny dla aplikacji Open: wybrana zakładka to kafel w kolorze przewodnim (z okładki) z kontrastową ikoną i podpisem. */
@Composable
private fun RowScope.TabItem(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent, label = "tabBg")
    val tint by animateColorAsState(if (selected) MaterialTheme.colorScheme.onPrimary else Flat.Dim, label = "tabTint")
    Column(
        Modifier
            .weight(1f)
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .reactive(label, onClick = onClick)
            .padding(top = 5.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.height(2.dp))
        Text(
            label,
            color = tint,
            fontSize = 10.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** Menu (czwarty przycisk paska): skróty do wszystkich miejsc aplikacji. */
@Composable
private fun MenuSheet(vm: MainViewModel) {
    ModalBottomSheet(onDismissRequest = { vm.menuOpen = false }, containerColor = MaterialTheme.colorScheme.background, dragHandle = null) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            val go: (() -> Unit) -> () -> Unit = { a -> { vm.menuOpen = false; a() } }
            TileGrid(
                listOf(
                    Tile(Icons.Rounded.PlayCircle, tr("Odtwarzacz"), tr("Teraz odtwarzane"), vm.route == Route.Player) { go { vm.nowPlayingOpen = true }() },
                    Tile(Icons.AutoMirrored.Rounded.QueueMusic, tr("Kolejka"), tr("Kolejka"), false) { go { vm.nowPlayingOpen = true; vm.queueOpen = true }() },
                    Tile(Icons.Rounded.BarChart, tr("Statystyki"), tr("Statystyki"), vm.route == Route.Stats) { go { vm.goTab(Route.Stats) }() },
                    Tile(Icons.Rounded.Settings, tr("Ustawienia"), tr("Ustawienia"), vm.route == Route.Settings) { go { vm.goTab(Route.Settings) }() },
                ),
            )
            Gap(6.dp)
        }
    }
}

@Composable
private fun UpdateDialog(vm: MainViewModel) {
    val st by vm.update.collectAsState()
    if (!vm.updateDialog) return
    val info = when (st) {
        is UpdateState.Available -> (st as UpdateState.Available).info
        is UpdateState.Downloading -> (st as UpdateState.Downloading).info
        is UpdateState.Ready -> (st as UpdateState.Ready).info
        is UpdateState.Installing -> (st as UpdateState.Installing).info
        is UpdateState.Failed -> null
        else -> { vm.updateDialog = false; return }
    }
    AlertDialog(
        onDismissRequest = { vm.updateDialog = false },
        title = { Text(info?.let { tr("Dostępna wersja {0}", it.version) } ?: tr("Aktualizacje")) },
        text = {
            Column {
                UpdateStatus(vm, st)
            }
        },
        confirmButton = { TextButton(onClick = { vm.updateDialog = false }) { Text(tr("Później")) } },
    )
}

@Composable
private fun PermissionScreen(onRequest: () -> Unit, onSettings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Rounded.LibraryMusic, null, Modifier.size(96.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(24.dp))
        Text(tr("Dostęp do muzyki"), style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        Text(
            tr("OpenAMP potrzebuje dostępu do plików audio na urządzeniu, aby zbudować bibliotekę."),
            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onRequest) { Text(tr("Zezwól")) }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onSettings) { Text(tr("Otwórz ustawienia aplikacji")) }
    }
}
