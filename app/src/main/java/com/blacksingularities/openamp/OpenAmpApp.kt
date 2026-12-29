package com.blacksingularities.openamp

import android.app.Application
import android.database.ContentObserver
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.blacksingularities.openamp.data.DeviceIndex
import com.blacksingularities.openamp.data.ListenBrainz
import com.blacksingularities.openamp.data.MediaLibrary
import com.blacksingularities.openamp.data.SettingsStore
import com.blacksingularities.openamp.data.UserDataStore
import com.blacksingularities.openamp.data.usedIds
import com.blacksingularities.openamp.i18n.I18n
import com.blacksingularities.openamp.playback.AudioFx
import com.blacksingularities.openamp.playback.Dsp
import com.blacksingularities.openamp.update.UpdateWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Wspólne obiekty aplikacji (jeden proces: interfejs i serwis odtwarzania). */
object Graph {
    lateinit var app: Application
    lateinit var settings: SettingsStore
    lateinit var userData: UserDataStore
    lateinit var library: MediaLibrary
    lateinit var curator: com.blacksingularities.openamp.ai.CuratorStore
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Akcent z okładki bieżącego utworu – wspólny dla aplikacji i okien poza nią (edytor widżetu). */
    val artAccent = MutableStateFlow<Int?>(null)

    private val scanLock = Mutex()
    private var scannedOnce = false

    /** Wyłącznik czasowy: moment zatrzymania (ms) albo „do końca utworu”. */
    private val _sleepAt = MutableStateFlow<Long?>(null)
    val sleepAt: StateFlow<Long?> = _sleepAt.asStateFlow()
    private val _sleepEndOfTrack = MutableStateFlow(false)
    val sleepEndOfTrack: StateFlow<Boolean> = _sleepEndOfTrack.asStateFlow()

    fun setSleep(minutes: Int?) {
        _sleepEndOfTrack.value = false
        _sleepAt.value = minutes?.let { System.currentTimeMillis() + it * 60_000L }
    }

    fun setSleepEndOfTrack() {
        _sleepAt.value = null
        _sleepEndOfTrack.value = true
    }

    fun clearSleep() {
        _sleepAt.value = null
        _sleepEndOfTrack.value = false
    }

    suspend fun rescan() = scanLock.withLock {
        val s = settings.value
        library.scan(s.minDurationSec, s.excludedFolders, s.hiddenFormats)
        scannedOnce = true
        pruneDeleted()
    }

    /**
     * Pliki usunięte z urządzenia znikają z playlist, ulubionych oraz kategorii i miksów AI, a przeniesione
     * i zindeksowane od nowa są odnajdywane po ścieżce. Utwory z wyjętej karty pamięci zostają na listach.
     */
    private fun pruneDeleted() {
        val files = library.device ?: return
        if (files.isEmpty()) return
        userData.device = files
        val plan = DeviceIndex(files).plan(userData.value.usedIds() + curator.value.knownIds(), userData.refs) { path ->
            val f = java.io.File(path)
            // Plik, który jest na dysku, a brakuje go tylko w MediaStore (trwa indeksowanie), nie jest usunięty.
            Environment.getExternalStorageState(f) in setOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY) && !f.exists()
        }
        curator.relink(plan)
        userData.relink(plan)
        userData.refreshRefs(curator.value.knownIds())
    }

    private var watchJob: Job? = null

    /** Nowe, zmienione i usunięte pliki muzyczne – ponowny skan po chwili spokoju w MediaStore. */
    fun watchLibrary() {
        app.contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                watchJob?.cancel()
                watchJob = scope.launch { delay(3000); rescan() }
            }
        })
    }

    suspend fun ensureScanned() {
        if (!scannedOnce) rescan()
    }
}

class OpenAmpApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        Graph.app = this
        Graph.settings = SettingsStore(this)
        Graph.userData = UserDataStore(this)
        Graph.library = MediaLibrary(this)
        Graph.curator = com.blacksingularities.openamp.ai.CuratorStore(this)
        I18n.apply(Graph.settings.value.language)
        AudioFx.init(this)
        Dsp.init(this)
        if (Graph.settings.value.autoUpdate) UpdateWorker.schedule(this) else UpdateWorker.cancel(this)
        Graph.scope.launch { Graph.ensureScanned() }
        Graph.watchLibrary()
        ListenBrainz.flushPending(this)
        com.blacksingularities.openamp.data.TagEditor.init(this)
    }
}
