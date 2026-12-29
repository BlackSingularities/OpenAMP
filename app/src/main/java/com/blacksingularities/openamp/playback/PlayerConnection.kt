package com.blacksingularities.openamp.playback

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.blacksingularities.openamp.Graph
import com.blacksingularities.openamp.data.RepeatMode
import com.blacksingularities.openamp.data.Smart
import com.blacksingularities.openamp.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PlayerUiState(
    val connected: Boolean = false,
    val trackId: Long? = null,
    val isPlaying: Boolean = false,
    val buffering: Boolean = false,
    val durationMs: Long = 0,
    val queue: List<Long> = emptyList(),
    val index: Int = -1,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    val speed: Float = 1f,
    val pitch: Float = 1f,
    /** Sąsiedzi w kolejności odtwarzania (z uwzględnieniem losowania i powtarzania). */
    val nextId: Long? = null,
    /** Indeksy kolejki w faktycznej kolejności grania (przy losowaniu – wylosowanej). */
    val order: List<Int> = emptyList(),
    val prevId: Long? = null,
)

/** Kontroler sesji po stronie interfejsu; stan odtwarzacza jako StateFlow. */
class PlayerConnection(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var controller: MediaController? = null
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()
    private val _position = MutableStateFlow(0L)
    val position: StateFlow<Long> = _position.asStateFlow()

    private var connectJob: Job? = null
    private var released = false

    fun connect() {
        if (controller != null || connectJob?.isActive == true) return
        released = false
        connectJob = scope.launch {
            val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
            val c = runCatching {
                MediaController.Builder(context, token)
                    // Serwis zakończył pracę (zamknięcie, samoczynne zamknięcie po pauzie): martwy kontroler
                    // ignorował każde polecenie, m.in. przewijanie – łączymy się od nowa.
                    .setListener(object : MediaController.Listener {
                        override fun onDisconnected(controller: MediaController) = onLost(controller)
                    })
                    .buildAsync().await()
            }.getOrNull()
            if (c == null) {
                if (!released) { delay(1000); connectJob = null; connect() }
                return@launch
            }
            if (released) { c.release(); return@launch }
            controller = c
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) =
                    refresh(queueChanged = events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED))
            })
            refresh()
            while (isActive && controller === c) {
                _position.value = c.currentPosition
                delay(if (c.isPlaying) 50 else 250)
            }
        }
    }

    private fun onLost(c: MediaController) {
        if (controller !== c) return
        controller = null
        c.release()
        _state.value = _state.value.copy(connected = false, isPlaying = false, buffering = false)
        if (released) return
        connectJob?.cancel()
        connectJob = scope.launch {
            delay(500)
            connectJob = null
            if (!released) connect()
        }
    }

    fun release() {
        released = true
        connectJob?.cancel()
        connectJob = null
        controller?.release()
        controller = null
    }

    /** Lista i kolejność grania są przepisywane tylko po ich zmianie – przy długiej kolejce to większość pracy. */
    private fun refresh(queueChanged: Boolean = true) {
        val c = controller ?: return
        val old = _state.value
        _state.value = PlayerUiState(
            connected = true,
            trackId = c.currentMediaItem?.mediaId?.toLongOrNull(),
            isPlaying = c.isPlaying || (c.playWhenReady && c.playbackState == Player.STATE_BUFFERING),
            buffering = c.playbackState == Player.STATE_BUFFERING,
            durationMs = c.duration.coerceAtLeast(0),
            queue = if (!queueChanged) old.queue else List(c.mediaItemCount) { c.getMediaItemAt(it).mediaId.toLongOrNull() ?: -1 },
            index = c.currentMediaItemIndex,
            shuffle = c.shuffleModeEnabled,
            repeat = when (c.repeatMode) {
                Player.REPEAT_MODE_ONE -> RepeatMode.ONE
                Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                else -> RepeatMode.OFF
            },
            speed = c.playbackParameters.speed,
            pitch = c.playbackParameters.pitch,
            order = if (!queueChanged) old.order else playOrder(c),
            nextId = c.nextMediaItemIndex.takeIf { it >= 0 }?.let { c.getMediaItemAt(it).mediaId.toLongOrNull() },
            prevId = c.previousMediaItemIndex.takeIf { it >= 0 }?.let { c.getMediaItemAt(it).mediaId.toLongOrNull() },
        )
        _position.value = c.currentPosition
    }

    private fun playOrder(c: MediaController): List<Int> {
        val tl = c.currentTimeline
        if (tl.isEmpty) return emptyList()
        val sh = c.shuffleModeEnabled
        val out = ArrayList<Int>(tl.windowCount)
        var i = tl.getFirstWindowIndex(sh)
        while (i != androidx.media3.common.C.INDEX_UNSET && out.size < tl.windowCount) {
            out += i
            i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, sh)
        }
        return out
    }

    private fun items(tracks: List<Track>): List<MediaItem> = tracks.map { it.toRequestItem() }

    fun play(tracks: List<Track>, start: Int = 0, shuffle: Boolean? = null) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        // Sprytne mieszanie: kolejność układa OpenAMP (bez powtórek wykonawcy, rzadziej grane wcześniej).
        if (shuffle == true && Graph.settings.value.smartShuffle) {
            c.shuffleModeEnabled = false
            c.setMediaItems(items(Smart.shuffle(tracks, Graph.userData.value)), 0, 0)
            c.prepare(); c.play()
            return
        }
        if (shuffle != null) c.shuffleModeEnabled = shuffle
        val startIndex = if (shuffle == true) tracks.indices.random() else start.coerceIn(0, tracks.size - 1)
        c.setMediaItems(items(tracks), startIndex, 0)
        c.prepare()
        c.play()
    }

    fun playNext(tracks: List<Track>) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) return play(tracks)
        c.addMediaItems(c.currentMediaItemIndex + 1, items(tracks))
    }

    fun enqueue(tracks: List<Track>) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) return play(tracks)
        c.addMediaItems(items(tracks))
    }

    fun toggle() {
        val c = controller ?: return
        if (c.isPlaying || c.playWhenReady) pause() else resume()
    }

    fun resume() {
        val c = controller ?: return
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        if (c.playbackState == Player.STATE_ENDED) c.seekTo(0)
        // Płynne pojawianie się dźwięku robi serwis (to samo dla powiadomienia, widżetów i przycisków).
        c.play()
    }

    fun pause() {
        val c = controller ?: return
        c.pause()
    }

    fun next() = controller?.seekToNext() ?: Unit
    /** Poprzedni utwór zawsze (bez „od początku bieżącego”) – dla gestu przesunięcia. */
    fun previousTrack() {
        val c = controller ?: return
        if (c.hasPreviousMediaItem()) c.seekToPreviousMediaItem() else c.seekTo(0)
    }

    fun previous() {
        val c = controller ?: return
        // Na początku utworu – poprzedni; dalej – od początku bieżącego.
        if (c.currentPosition > 3000 || !c.hasPreviousMediaItem()) c.seekTo(0) else c.seekToPreviousMediaItem()
    }

    fun seekTo(ms: Long) {
        controller?.seekTo(ms)
        _position.value = ms
    }

    fun skipTo(index: Int) {
        val c = controller ?: return
        c.seekTo(index, 0)
        if (!c.isPlaying) resume()
    }

    fun removeAt(index: Int) = controller?.removeMediaItem(index) ?: Unit
    fun move(from: Int, to: Int) = controller?.moveMediaItem(from, to) ?: Unit
    /** Czyści kolejkę; zwraca funkcję, która ją przywraca razem z miejscem odtwarzania. */
    fun clearQueue(): (() -> Unit)? {
        val c = controller ?: return null
        if (c.mediaItemCount == 0) return null
        val tracks = _state.value.queue
        val index = c.currentMediaItemIndex
        val pos = c.currentPosition
        val playing = c.playWhenReady
        c.clearMediaItems()
        return {
            controller?.let { now ->
                val found = tracks.withIndex().mapNotNull { (i, id) -> Graph.library.get(id)?.let { i to it } }
                val at = found.indexOfFirst { it.first >= index }.coerceAtLeast(0)
                if (found.isNotEmpty()) {
                    now.setMediaItems(items(found.map { it.second }), at, if (found[at].first == index) pos else 0)
                    now.prepare()
                    if (playing) now.play()
                }
            }
        }
    }

    fun toggleShuffle() {
        val c = controller ?: return
        c.shuffleModeEnabled = !c.shuffleModeEnabled
    }

    fun setShuffle(on: Boolean) = controller?.let { it.shuffleModeEnabled = on } ?: Unit

    fun setRepeat(mode: com.blacksingularities.openamp.data.RepeatMode) = controller?.let {
        it.repeatMode = when (mode) {
            com.blacksingularities.openamp.data.RepeatMode.OFF -> Player.REPEAT_MODE_OFF
            com.blacksingularities.openamp.data.RepeatMode.ALL -> Player.REPEAT_MODE_ALL
            com.blacksingularities.openamp.data.RepeatMode.ONE -> Player.REPEAT_MODE_ONE
        }
    } ?: Unit

    fun cycleRepeat() {
        val c = controller ?: return
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun setSpeedPitch(speed: Float, pitch: Float) {
        controller?.playbackParameters = PlaybackParameters(speed, pitch)
    }
}
