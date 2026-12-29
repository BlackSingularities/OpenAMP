package com.blacksingularities.openamp

import com.blacksingularities.openamp.feedback.Feedback
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import com.blacksingularities.openamp.data.ExternalFile
import com.blacksingularities.openamp.i18n.tr
import com.blacksingularities.openamp.ui.AppRoot
import com.blacksingularities.openamp.ui.MainViewModel
import com.blacksingularities.openamp.ui.Route
import com.blacksingularities.openamp.update.UpdateManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        Feedback.install(this, "openamp")
        // Po awarii pyta CrashReportPrompt (wysyłka raportu); stary podgląd tylko, gdy go nie ma.
        if (Feedback.pendingCrash(this) != null) CrashLog.clear(this)
        else if (CrashLog.showIfAny(this) { start() }) return
        start()
    }

    private fun start() {
        UpdateManager.clearUpdatedNotification(this)
        handle(intent)
        setContent { AppRoot(vm) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        intent ?: return
        if (intent.getBooleanExtra(EXTRA_OPEN_PLAYER, false)) vm.goTab(Route.Player)
        // Skróty z widżetów na pulpicie.
        when (intent.getStringExtra(EXTRA_ROUTE)) {
            "queue" -> vm.goTab(Route.Queue)
            "library" -> vm.goTab(Route.Library)
            "search" -> vm.openSearch()
            "equalizer" -> vm.goTab(Route.Equalizer)
            "settings" -> vm.goTab(Route.Settings)
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_UPDATE, false)) {
            vm.updateDialog = true
            vm.checkUpdate()
        }
        // Otwarcie pliku audio z innej aplikacji: z biblioteki, a gdy go w niej nie ma – wprost z podanego adresu.
        if (intent.action == Intent.ACTION_VIEW && intent.data != null) {
            val uri = intent.data!!
            lifecycleScope.launch {
                Graph.ensureScanned()
                vm.player.state.first { it.connected }
                val track = withContext(Dispatchers.IO) { ExternalFile.resolve(this@MainActivity, Graph.library, uri) }
                if (track == null) vm.message(tr("Nie udało się otworzyć pliku: {0}", uri.lastPathSegment?.substringAfterLast('/') ?: ""))
                else {
                    vm.player.play(listOf(track))
                    vm.nowPlayingOpen = true
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        Graph.userData.flush()
    }

    companion object {
        const val EXTRA_OPEN_PLAYER = "open_player"
        const val EXTRA_OPEN_UPDATE = "open_update"
        const val EXTRA_ROUTE = "route"
    }
}
