package com.blacksingularities.openamp.playback

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.blacksingularities.openamp.lock.LockscreenLauncher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.SessionError
import com.blacksingularities.openamp.CrashLog
import com.blacksingularities.openamp.Graph
import com.blacksingularities.openamp.i18n.tr
import com.blacksingularities.openamp.MainActivity
import com.blacksingularities.openamp.R
import com.blacksingularities.openamp.data.ListenBrainz
import com.blacksingularities.openamp.data.RepeatMode
import com.blacksingularities.openamp.data.Smart
import com.blacksingularities.openamp.data.Track
import com.blacksingularities.openamp.widget.WidgetHub
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private lateinit var player: ExoPlayer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val spectrum = SpectrumProcessor()

    // Liczenie odtworzeń: czas faktycznie słuchany w bieżącym utworze.
    private var listenedMs = 0L
    private var pendingListen = 0L
    private var pendingId: Long? = null
    private var counted = false
    private var lastTick = 0L
    /** Błędy odtwarzania z rzędu (zerowane, gdy utwór faktycznie gra). */
    private var errorsInRow = 0

    private val audioManager by lazy { getSystemService(AudioManager::class.java) }
    private var headsetCallback: AudioDeviceCallback? = null
    private var profileCallback: AudioDeviceCallback? = null

    override fun onCreate() {
        super.onCreate()
        // Korektor, widmo, rozsądne pomijanie ciszy i tor hi-res (float) – zob. AudioOutput.kt.
        val renderers = OpenAmpRenderersFactory(this, spectrum)
        val s = Graph.settings.value
        player = ExoPlayer.Builder(this, renderers, DefaultMediaSourceFactory(this, audioExtractors()))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(s.pauseOnDisconnect)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.skipSilenceEnabled = s.skipSilence
        player.shuffleModeEnabled = s.shuffle
        player.repeatMode = when (s.repeat) {
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
        }
        player.playbackParameters = PlaybackParameters(s.speed, s.pitch)
        AudioFx.attach(player.audioSessionId)
        player.addListener(listener)

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_PLAYER, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaLibrarySession.Builder(this, FadingPlayer(player), callback)
            .setSessionActivity(open)
            .setBitmapLoader(CacheBitmapLoader(ArtBitmapLoader(this)))
            .setMediaButtonPreferences(SessionCommands.buttons(player))
            .build()

        setMediaNotificationProvider(OpenAmpNotificationProvider(this))

        scope.launch { Dsp.state.collect { AudioFx.refresh() } }
        observeSettings()
        tickLoop()
        crossfadeLoop()
        registerHeadset()
        scope.launch { restoreQueue() }
        // Przyciski powiadomienia zależą od ulubionych i od ustawień.
        scope.launch { Graph.userData.state.map { it.favorites }.distinctUntilChanged().collect { refreshButtons() } }
        scope.launch {
            Graph.settings.state.map { listOf(it.notifButton1, it.notifButton2, it.autoCloseMin, it.notifStyle, it.notifCompact, it.notifClose) }.distinctUntilChanged().collect {
                refreshButtons()
                scheduleIdleClose()
            }
        }
        ContextCompat.registerReceiver(this, screenReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** Wygaszenie ekranu podczas grania – własny ekran blokady (gdy włączony w ustawieniach). */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF && player.isPlaying) LockscreenLauncher.show(this@PlaybackService)
        }
    }

    private fun refreshButtons() {
        session?.setMediaButtonPreferences(SessionCommands.buttons(player))
    }

    private var idleJob: Job? = null

    /** Samoczynne zamknięcie odtwarzacza i powiadomienia po dłuższej pauzie. */
    private fun scheduleIdleClose() {
        idleJob?.cancel()
        val min = Graph.settings.value.autoCloseMin
        if (min < 0 || player.isPlaying || player.playWhenReady || player.playbackState == Player.STATE_IDLE) return
        idleJob = scope.launch {
            delay(if (min == 0) 10_000L else min * 60_000L)
            if (!player.isPlaying && !player.playWhenReady) closePlayer()
        }
    }

    /** Zamknięcie: zapis kolejki, zatrzymanie (znika powiadomienie) i koniec pracy serwisu. */
    private fun closePlayer() {
        idleJob?.cancel()
        saveQueue()
        flushListen()
        player.pause()
        player.stop()
        LockscreenLauncher.cancel(this)
        WidgetHub.publish(player)
        cancelNotification()
        stopSelf()
    }

    /** Usuwa powiadomienie także wtedy, gdy Media3 nie zdąży go zdjąć (np. po zatrzymaniu bez sesji). */
    private fun cancelNotification() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        getSystemService(android.app.NotificationManager::class.java)?.cancel(OpenAmpNotificationProvider.NOTIFICATION_ID)
    }

    private val callback = object : MediaLibrarySession.Callback {
        // ---------- Przeglądanie biblioteki (Android Auto) ----------

        override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(BrowseTree.root(), params))

        override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String): ListenableFuture<LibraryResult<MediaItem>> =
            Graph.scope.future { BrowseTree.item(mediaId)?.let { LibraryResult.ofItem(it, null) } ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE) }

        override fun onGetChildren(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            Graph.scope.future { BrowseTree.children(parentId, page, pageSize)?.let { LibraryResult.ofItemList(it, params) } ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE) }

        override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?): ListenableFuture<LibraryResult<Void>> {
            scope.launch {
                val n = withContext(Dispatchers.Default) { BrowseTree.search(query).size }
                session.notifySearchResultChanged(browser, query, n, params)
            }
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, page: Int, pageSize: Int, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            Graph.scope.future { LibraryResult.ofItemList(if (page == 0) BrowseTree.search(query).take(pageSize) else emptyList(), params) }

        /** Wybór utworu w samochodzie albo polecenie głosowe zamienia się w całą listę z miejscem startu. */
        override fun onSetMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val only = mediaItems.singleOrNull()
            if (only == null || (only.requestMetadata.searchQuery == null && only.mediaId.toLongOrNull() != null)) {
                return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
            }
            return Graph.scope.future {
                val (list, at) = BrowseTree.queueFor(only) ?: (emptyList<Track>() to 0)
                MediaSession.MediaItemsWithStartPosition(list.map { it.toMediaItem() }, at, 0)
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(mediaItems.map { resolve(it) }.toMutableList())

        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
            SessionCommands.all.forEach { commands.add(it) }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands.build())
                .setMediaButtonPreferences(SessionCommands.buttons(player))
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                SessionCommands.LIKE -> player.currentMediaItem?.mediaId?.toLongOrNull()?.let { Graph.userData.toggleFavorite(it) }
                SessionCommands.SHUFFLE -> player.shuffleModeEnabled = !player.shuffleModeEnabled
                SessionCommands.REPEAT -> player.repeatMode = when (player.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
                SessionCommands.CLOSE -> closePlayer()
            }
            refreshButtons()
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    /** Element kolejki przekazany przez kontroler ma tylko identyfikator – tu dostaje adres pliku. */
    private fun resolve(item: MediaItem): MediaItem {
        if (item.localConfiguration != null) return item
        val id = item.mediaId.substringAfterLast('|').toLongOrNull()
        val track = id?.let { Graph.library.get(it) }
        return if (track != null) track.toMediaItem() else item.buildUpon()
            .setUri(item.requestMetadata.mediaUri ?: id?.let { Uri.parse("content://media/external/audio/media/$it") })
            .build()
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            // Widżety na pulpicie: nowy utwór, pauza, losowanie, powtarzanie…
            WidgetHub.publish(player)
            if (events.containsAny(
                    Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED,
                )
            ) refreshButtons()
            if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED)) {
                scheduleIdleClose()
            }
        }

        // Wywoływane przed onMediaItemTransition, więc zapis kolejki przy zmianie utworu ma już nową listę.
        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            queueChanged = true
        }

        /** Skok w trakcie przenikania (inny utwór, suwak) kończy je od razu. */
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason != Player.DISCONTINUITY_REASON_SEEK || crossfading || tailJob?.isActive != true) return
            fadeJob?.cancel()
            stopTail()
            player.volume = 1f
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            flushListen()
            pendingId = mediaItem?.mediaId?.toLongOrNull()
            listenedMs = 0
            counted = false
            Graph.settings.value.takeIf { it.scrobble }?.let { s ->
                pendingId?.let { Graph.library.get(it) }?.let { ListenBrainz.playingNow(s.listenBrainzToken, it) }
            }
            // Inteligentny korektor: preset dobrany do gatunku utworu.
            if (Graph.settings.value.smartEq) {
                val genre = mediaItem?.mediaId?.toLongOrNull()?.let { Graph.library.get(it)?.genre }
                    ?: mediaItem?.mediaMetadata?.genre?.toString()
                Smart.presetForGenre(genre ?: "")?.let { Dsp.applyPreset(it, undoable = false) }
            }
            if (Graph.sleepEndOfTrack.value && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                Graph.clearSleep()
                player.pause()
            }
            saveQueue()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) errorsInRow = 0
            if (!isPlaying) { saveQueue(); flushListen() }
            // Zabezpieczenie: gra bez trwającego wyciszania – głośność zawsze pełna (nic nie zostaje przyciszone).
            if (isPlaying && fadeJob?.isActive != true && player.volume < 1f) player.volume = 1f
            lastTick = System.currentTimeMillis()
        }

        /**
         * Plik, którego urządzenie nie odtworzy (format, uszkodzenie, brak dostępu): komunikat, wpis w dzienniku
         * i przejście do następnego utworu. Po kilku błędach z rzędu odtwarzanie staje, żeby nie kręcić się w kółko.
         */
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            val item = player.currentMediaItem
            val track = item?.mediaId?.toLongOrNull()?.let { Graph.library.get(it) }
            val name = track?.let { listOf(it.artist, it.title).filter { s -> s.isNotBlank() }.joinToString(" – ") } ?: item?.mediaMetadata?.title?.toString() ?: "?"
            val unsupported = error.errorCode in setOf(
                androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
                androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            )
            CrashLog.logPlayback(this@PlaybackService, "${error.errorCodeName}: $name (${track?.uri ?: item?.localConfiguration?.uri})", error)
            val msg = if (unsupported) tr("Nieobsługiwany plik: {0}", name) else tr("Nie można odtworzyć: {0}", name)
            android.widget.Toast.makeText(this@PlaybackService, msg, android.widget.Toast.LENGTH_LONG).show()
            if (++errorsInRow >= 5 || !player.hasNextMediaItem()) { errorsInRow = 0; return }
            player.seekToNextMediaItem()
            player.prepare()
            player.play()
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            AudioFx.attach(audioSessionId)
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            Graph.settings.update { it.copy(shuffle = shuffleModeEnabled) }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            val r = when (repeatMode) {
                Player.REPEAT_MODE_ONE -> RepeatMode.ONE
                Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                else -> RepeatMode.OFF
            }
            Graph.settings.update { it.copy(repeat = r) }
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            Graph.settings.update { it.copy(speed = playbackParameters.speed, pitch = playbackParameters.pitch) }
        }
    }

    private fun observeSettings() {
        scope.launch {
            Graph.settings.state.collectLatest { s ->
                player.skipSilenceEnabled = s.skipSilence
                player.setHandleAudioBecomingNoisy(s.pauseOnDisconnect)
            }
        }
    }

    /** Co sekundę: liczenie odtworzeń, wyłącznik czasowy, zapis pozycji. */
    private fun tickLoop() {
        scope.launch {
            var saveCounter = 0
            while (isActive) {
                delay(1000)
                val now = System.currentTimeMillis()
                if (player.isPlaying) {
                    val dt = (now - lastTick).coerceIn(0, 2000)
                    listenedMs += dt
                    pendingListen += dt
                    if (pendingId == null) pendingId = player.currentMediaItem?.mediaId?.toLongOrNull()
                    if (pendingListen > 60_000) flushListen()
                    val dur = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                    // Przy przenikaniu utwór kończy się w odtwarzaczu wcześniej – próg bliski 100% musi być osiągalny.
                    val need = minOf(dur * Graph.settings.value.countPlayPercent / 100, 4 * 60_000L, dur - Graph.settings.value.crossfadeSec * 1000L - 2000L).coerceAtLeast(1000)
                    if (!counted && listenedMs >= need) {
                        counted = true
                        player.currentMediaItem?.mediaId?.toLongOrNull()?.let { id ->
                            Graph.userData.recordPlay(id)
                            val s = Graph.settings.value
                            if (s.scrobble) Graph.library.get(id)?.let { ListenBrainz.scrobble(this@PlaybackService, s.listenBrainzToken, it, (now - listenedMs) / 1000) }
                        }
                    }
                    if (++saveCounter >= 10) { saveCounter = 0; saveQueue() }
                }
                lastTick = now
                WidgetHub.tick(player)
                val at = Graph.sleepAt.value
                if (at != null && now >= at) {
                    Graph.clearSleep()
                    fadeOutAndPause()
                }
            }
        }
    }

    private fun flushListen() {
        val id = pendingId
        if (id != null && pendingListen > 0) Graph.userData.recordListen(id, pendingListen)
        pendingListen = 0
    }

    // ---------- Płynne wyciszanie ----------
    // Jedyne miejsce, które zmienia głośność odtwarzacza. Wcześniej robiła to też aplikacja przez
    // MediaController (kroki po 25 ms przez IPC) – przerwane w połowie zostawiało odtwarzacz przyciszony.

    private var fadeJob: Job? = null

    private suspend fun ramp(to: Float, ms: Long) {
        val from = player.volume
        val steps = (ms / 20).coerceAtLeast(1).toInt()
        for (i in 1..steps) {
            player.volume = from + (to - from) * i / steps
            delay(ms / steps)
        }
    }

    // ---------- Przenikanie utworów ----------

    private val tail by lazy { TailPlayer(this) }
    private var tailJob: Job? = null

    private fun stopTail() {
        tailJob?.cancel()
        tailJob = null
        tail.release()
    }

    /** Długość przenikania z bieżącego utworu do następnego (0 – nie teraz). */
    private fun crossfadeMs(): Long {
        val s = Graph.settings.value
        if (s.crossfadeSec <= 0 || player.repeatMode == Player.REPEAT_MODE_ONE || Graph.sleepEndOfTrack.value || !player.hasNextMediaItem()) return 0
        fun track(i: Int) = player.getMediaItemAt(i).mediaId.toLongOrNull()?.let { Graph.library.get(it) }
        return Crossfade.length(s.crossfadeSec, track(player.currentMediaItemIndex), track(player.nextMediaItemIndex), player.duration.coerceAtLeast(0))
    }

    /** Przed końcem utworu przygotowuje drugi odtwarzacz, a w odpowiedniej chwili oddaje mu końcówkę. */
    private fun crossfadeLoop() {
        scope.launch {
            while (isActive) {
                delay(if (Graph.settings.value.crossfadeSec > 0 && player.isPlaying) 100 else 1000)
                if (!player.isPlaying || tailJob?.isActive == true || fadeJob?.isActive == true) continue
                val len = crossfadeMs()
                if (len == 0L) continue
                val item = player.currentMediaItem ?: continue
                val speed = player.playbackParameters.speed
                val left = player.duration - (len * speed).toLong() - player.currentPosition
                when {
                    left > 5000 * speed -> tail.release()
                    left > 300 * speed -> tail.prepare(item, player.currentPosition + left, player.playbackParameters, player.audioSessionId)
                    // Skok suwakiem w sam koniec albo wolny odczyt pliku: bez przygotowanego toru przejście jest zwykłe.
                    left > -500 * speed && tail.isPreparedFor(item) -> tailJob = scope.launch { crossfade(len, left, speed) }
                    else -> tail.release()
                }
            }
        }
    }

    private suspend fun crossfade(len: Long, left: Long, speed: Float) {
        val item = player.currentMediaItem ?: return
        if (left > 0) delay((left / speed).toLong())
        tail.play()
        // Drugi tor musi naprawdę zabrzmieć, zanim pierwszy przejdzie dalej – inaczej byłaby przerwa.
        val from = tail.position
        repeat(50) { if (tail.isPlaying && tail.position > from) return@repeat; delay(5) }
        if (!tail.isPlaying || !player.isPlaying || player.currentMediaItem !== item && player.currentMediaItem?.mediaId != item.mediaId || !player.hasNextMediaItem()) { tail.release(); return }
        tail.volume = 1f
        player.volume = 0f
        crossfading = true
        player.seekToNextMediaItem()
        crossfading = false
        fadeJob = scope.launch {
            // Krzywa o stałej mocy: suma głośności nie zapada się w połowie.
            val steps = (len / 25).coerceAtLeast(1).toInt()
            for (i in 1..steps) {
                val x = i / steps.toFloat() * (Math.PI / 2).toFloat()
                player.volume = kotlin.math.sin(x)
                tail.volume = kotlin.math.cos(x)
                delay(25)
            }
            player.volume = 1f
        }
        fadeJob?.join()
        tail.release()
    }

    /** Przejście wywołane przez samo przenikanie, a nie przez użytkownika. */
    private var crossfading = false

    private fun fadePlay() {
        if (fadeJob?.isActive == true && tailJob?.isActive == true && player.isPlaying) return
        fadeJob?.cancel()
        if (!Graph.settings.value.fade) {
            player.volume = 1f
            player.play()
            return
        }
        if (!player.isPlaying) player.volume = 0f
        player.play()
        fadeJob = scope.launch { ramp(1f, 250) }
    }

    private fun fadePause(ms: Long = 250) {
        fadeJob?.cancel()
        stopTail()
        if (!player.isPlaying || (!Graph.settings.value.fade && ms <= 250)) {
            player.pause()
            player.volume = 1f
            return
        }
        // Przerwane przez „graj” – fadePlay podnosi głośność od bieżącej wartości.
        fadeJob = scope.launch {
            ramp(0f, ms)
            player.pause()
            player.volume = 1f
        }
    }

    private fun fadeOutAndPause() = fadePause(2_000)

    /** Odtwarzacz widziany przez sesję: każde „graj” i „pauza” (aplikacja, powiadomienie, widżety, słuchawki) przechodzi przez wyciszanie. */
    private inner class FadingPlayer(p: Player) : androidx.media3.common.ForwardingPlayer(p) {
        override fun play() = fadePlay()
        override fun pause() = fadePause()
        override fun setPlayWhenReady(playWhenReady: Boolean) = if (playWhenReady) fadePlay() else fadePause()
    }

    private fun registerHeadset() {
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                if (!Graph.settings.value.resumeOnHeadset) return
                val headset = addedDevices.any {
                    it.isSink && it.type in setOf(
                        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_USB_HEADSET,
                    )
                }
                if (headset && player.mediaItemCount > 0 && !player.isPlaying) player.play()
            }
        }
        // Profil korektora wg aktualnego wyjścia (słuchawki / Bluetooth / USB / głośnik).
        val profiles = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = Dsp.switchProfile(currentOutputKind())
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = Dsp.switchProfile(currentOutputKind())
        }
        audioManager.registerAudioDeviceCallback(profiles, Handler(Looper.getMainLooper()))
        profileCallback = profiles
        Dsp.switchProfile(currentOutputKind())
        // Przy rejestracji system zgłasza już podłączone urządzenia – ignorujemy pierwsze wywołanie.
        Handler(Looper.getMainLooper()).postDelayed({
            if (session == null) return@postDelayed
            audioManager.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper()))
            headsetCallback = cb
        }, 1500)
    }

    private fun currentOutputKind(): String {
        val outs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }.toSet()
        return when {
            outs.any { it == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it == AudioDeviceInfo.TYPE_BLE_HEADSET || it == AudioDeviceInfo.TYPE_BLE_SPEAKER } -> "BLUETOOTH"
            outs.any { it == AudioDeviceInfo.TYPE_WIRED_HEADSET || it == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it == AudioDeviceInfo.TYPE_USB_HEADSET } -> "HEADPHONES"
            outs.any { it == AudioDeviceInfo.TYPE_USB_DEVICE || it == AudioDeviceInfo.TYPE_USB_ACCESSORY } -> "USB"
            else -> "SPEAKER"
        }
    }

    private fun prefs() = getSharedPreferences("openamp_queue", MODE_PRIVATE)

    private var queueChanged = false

    private fun saveQueue() {
        if (!Graph.settings.value.rememberQueue) return
        val e = prefs().edit()
        // Sama lista zmienia się rzadko, a pozycja zapisuje się co 10 s – tysięcy identyfikatorów nie składamy za każdym razem.
        if (queueChanged) {
            queueChanged = false
            e.putString("ids", (0 until player.mediaItemCount).joinToString(",") { player.getMediaItemAt(it).mediaId })
        }
        e.putInt("index", player.currentMediaItemIndex)
            .putLong("pos", player.currentPosition.coerceAtLeast(0))
            .apply()
    }

    private suspend fun restoreQueue() {
        if (!Graph.settings.value.rememberQueue || player.mediaItemCount > 0) return
        val ids = prefs().getString("ids", null)?.split(',')?.mapNotNull { it.toLongOrNull() } ?: return
        if (ids.isEmpty()) return
        withContext(Dispatchers.IO) { Graph.ensureScanned() }
        if (player.mediaItemCount > 0) return
        val saved = prefs().getInt("index", 0)
        val found = ids.withIndex().filter { Graph.library.get(it.value) != null }
        val items = found.mapNotNull { Graph.library.get(it.value)?.toMediaItem() }
        if (items.isEmpty()) return
        // Brakujące utwory przesuwają numerację – szukamy tego, który grał, albo następnego po nim.
        val index = found.indexOfFirst { it.index >= saved }.takeIf { it >= 0 } ?: 0
        player.setMediaItems(items, index, if (found[index].index == saved) prefs().getLong("pos", 0) else 0)
        player.prepare()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        saveQueue()
        if (!player.playWhenReady || player.mediaItemCount == 0) {
            cancelNotification()
            stopSelf()
        }
    }

    override fun onDestroy() {
        WidgetHub.serviceStopped()
        idleJob?.cancel()
        runCatching { unregisterReceiver(screenReceiver) }
        saveQueue()
        flushListen()
        headsetCallback?.let { audioManager.unregisterAudioDeviceCallback(it) }
        profileCallback?.let { audioManager.unregisterAudioDeviceCallback(it) }
        stopTail()
        Graph.userData.flush()
        scope.cancel()
        AudioFx.release()
        session?.run {
            player.release()
            release()
        }
        session = null
        cancelNotification()
        super.onDestroy()
    }
}

fun Track.toMediaItem(): MediaItem = MediaItem.Builder()
    .setMediaId(id.toString())
    .setUri(uri)
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setAlbumTitle(album)
            .setAlbumArtist(albumArtist)
            .setGenre(genre.ifBlank { null })
            .setTrackNumber(trackNumber.takeIf { it > 0 })
            .setReleaseYear(year.takeIf { it > 0 })
            .setDurationMs(durationMs)
            .setArtworkUri(artworkUriFor(id))
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .build(),
    )
    .build()

/** Wersja dla kontrolera: identyfikator + metadane (adres uzupełnia serwis). */
fun Track.toRequestItem(): MediaItem = toMediaItem().buildUpon()
    .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
    .build()
