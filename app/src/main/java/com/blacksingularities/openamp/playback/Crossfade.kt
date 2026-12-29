package com.blacksingularities.openamp.playback

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.blacksingularities.openamp.data.Track

/** Kiedy i jak długo nakładać utwory. */
object Crossfade {
    /**
     * Długość przenikania w ms; 0 – zwykłe przejście. Kolejne utwory jednego albumu grają bez nakładania, bo ich
     * granice bywają częścią nagrania. Krótkie utwory przenikają się najwyżej przez ćwierć swojej długości.
     */
    fun length(seconds: Int, current: Track?, next: Track?, durationMs: Long): Long {
        if (seconds <= 0 || current == null || next == null || durationMs <= 0) return 0
        if (current.albumId == next.albumId && next.trackNumber > 0 && next.discNumber == current.discNumber && next.trackNumber == current.trackNumber + 1) return 0
        val shortest = if (next.durationMs > 0) minOf(durationMs, next.durationMs) else durationMs
        return minOf(seconds * 1000L, shortest / 4).let { if (it < 500) 0 else it }
    }
}

/**
 * Drugi odtwarzacz: dogrywa końcówkę poprzedniego utworu, gdy główny zaczyna już następny.
 * Ma własny tor dźwięku z tymi samymi ustawieniami korektora i zapamiętanym wyrównaniem głośności.
 */
class TailPlayer(private val context: Context) {
    private var player: ExoPlayer? = null
    private var preparedId: String? = null

    val isPlaying: Boolean get() = player?.isPlaying == true
    val position: Long get() = player?.currentPosition ?: 0
    var volume: Float
        get() = player?.volume ?: 0f
        set(v) { player?.volume = v }

    fun isPreparedFor(item: MediaItem) = preparedId == item.mediaId && player?.playbackState == Player.STATE_READY

    /** Wczytuje utwór [item] od [fromMs] i czeka wyciszony. */
    fun prepare(item: MediaItem, fromMs: Long, params: PlaybackParameters, audioSession: Int) {
        if (preparedId == item.mediaId) return
        release()
        val gain = FixedGain(Dsp.rgTrack, Dsp.rgAlbum)
        player = ExoPlayer.Builder(context, OpenAmpRenderersFactory(context, SpectrumProcessor(publish = false), gain), DefaultMediaSourceFactory(context, audioExtractors()))
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build().apply {
                if (audioSession != C.AUDIO_SESSION_ID_UNSET) setAudioSessionId(audioSession)
                volume = 0f
                playbackParameters = params
                setMediaItem(item, fromMs)
                prepare()
            }
        preparedId = item.mediaId
    }

    fun play() { player?.play() }

    fun release() {
        player?.release()
        player = null
        preparedId = null
    }
}
