package com.blacksingularities.openamp.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

data class PlayStat(val count: Int = 0, val lastPlayed: Long = 0L, val listenMs: Long = 0L)

data class UserData(
    val stats: Map<Long, PlayStat> = emptyMap(),
    val favorites: Set<Long> = emptySet(),
    /** „Nie lubię” – pomijane w miksach i sprytnym mieszaniu. */
    val disliked: Set<Long> = emptySet(),
    val playlists: List<Playlist> = emptyList(),
    /** Inteligentne playlisty z regułami użytkownika. */
    val rulePlaylists: List<RulePlaylist> = emptyList(),
    /** Czas słuchania w poszczególnych dniach (numer dnia od 1970 → ms). */
    val daily: Map<Long, Long> = emptyMap(),
    /** Czas słuchania w poszczególnych godzinach doby (0–23 → ms), zbierany od wersji 2.1. */
    val hourly: Map<Int, Long> = emptyMap(),
)

/**
 * Statystyki odtworzeń, ulubione i playlisty użytkownika – jeden plik JSON w pamięci aplikacji.
 * Zapis odbywa się w tle (zmiany z krótkiego czasu razem), atomowo, z zachowaniem poprzedniej wersji pliku.
 */
class UserDataStore(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "userdata.json"))

    private val backup = File(file.parentFile, file.name + ".bak")

    /** Skąd wzięte dane, gdy właściwego pliku nie dało się odczytać. */
    enum class Recovery { NONE, FROM_BACKUP, LOST }
    var recovery = Recovery.NONE
        private set

    /** Ścieżki zapamiętanych utworów – pozwalają je odnaleźć, gdy MediaStore nada im nowe identyfikatory. */
    @Volatile
    var refs: Map<Long, TrackRef> = emptyMap()
        private set

    /** Pliki na urządzeniu z ostatniego skanu – ścieżki dla utworów dodanych po nim. */
    @Volatile
    var device: Map<Long, TrackRef> = emptyMap()

    private val saver = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "userdata").apply { isDaemon = true } }
    private var pending: ScheduledFuture<*>? = null
    private val _state = MutableStateFlow(load())
    val state: StateFlow<UserData> = _state.asStateFlow()
    val value: UserData get() = _state.value

    init {
        // Odzyskane dane od razu trafiają do właściwego pliku – inaczej komunikat wracałby przy każdym starcie.
        if (recovery != Recovery.NONE) scheduleSave()
    }

    @Synchronized
    private fun update(block: (UserData) -> UserData) {
        val next = block(_state.value)
        if (next == _state.value) return
        _state.value = next
        scheduleSave()
    }

    @Synchronized
    private fun scheduleSave() {
        if (pending?.isDone == false) return
        pending = saver.schedule({ runCatching { write() } }, 500, TimeUnit.MILLISECONDS)
    }

    /** Zapisuje od razu – przed przejściem aplikacji w tło i zamknięciem serwisu. */
    fun flush() {
        val waiting = synchronized(this) { pending?.takeIf { !it.isDone } }
        if (waiting != null) { waiting.cancel(false); runCatching { write() } }
    }

    // Ujemne identyfikatory mają pliki otwarte spoza biblioteki – nie trafiają do statystyk ani list.
    fun recordPlay(trackId: Long) = if (trackId < 0) Unit else update { d ->
        val s = d.stats[trackId] ?: PlayStat()
        d.copy(stats = d.stats + (trackId to s.copy(count = s.count + 1, lastPlayed = System.currentTimeMillis())))
    }

    /** Dopisuje faktycznie przesłuchany czas (do statystyk i wykresu dni). */
    fun recordListen(trackId: Long, ms: Long) {
        if (ms <= 0 || trackId < 0) return
        update { d ->
            val s = d.stats[trackId] ?: PlayStat()
            val day = Math.floorDiv(System.currentTimeMillis() + java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()), 86_400_000L)
            val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            d.copy(
                stats = d.stats + (trackId to s.copy(listenMs = s.listenMs + ms)),
                daily = d.daily + (day to ((d.daily[day] ?: 0L) + ms)),
                hourly = d.hourly + (hour to ((d.hourly[hour] ?: 0L) + ms)),
            )
        }
    }

    /** Nowe identyfikatory przeniesionych plików i usunięcie tych, których na pewno już nie ma. */
    fun relink(plan: DeviceIndex.Plan) {
        if (plan.moved.isEmpty() && plan.gone.isEmpty()) return
        synchronized(this) { refs = refs.entries.mapNotNull { (id, r) -> plan.apply(id)?.let { it to r } }.toMap() }
        update { it.relink(plan::apply) }
    }

    /** Po dopasowaniu do urządzenia: aktualne ścieżki używanych utworów ([extra] – z analizy AI). */
    @Synchronized
    fun refreshRefs(extra: Set<Long>) {
        val next = (value.usedIds() + extra).mapNotNull { id -> (device[id] ?: refs[id])?.let { id to it } }.toMap()
        if (next == refs) return
        refs = next
        scheduleSave()
    }

    fun replace(data: UserData) = update { data }

    fun clearStats() = update { it.copy(stats = emptyMap(), daily = emptyMap(), hourly = emptyMap()) }

    fun toggleFavorite(trackId: Long) = update { d ->
        if (trackId < 0) d else d.copy(favorites = if (trackId in d.favorites) d.favorites - trackId else d.favorites + trackId)
    }

    fun toggleDislike(trackId: Long) = update { d ->
        if (trackId < 0) d else d.copy(disliked = if (trackId in d.disliked) d.disliked - trackId else d.disliked + trackId, favorites = d.favorites - trackId)
    }

    fun createPlaylist(name: String, ids: List<Long> = emptyList()): String {
        val id = UUID.randomUUID().toString()
        update { it.copy(playlists = it.playlists + Playlist(id, name, ids.filter { it >= 0 })) }
        return id
    }

    fun renamePlaylist(id: String, name: String) = update { d ->
        d.copy(playlists = d.playlists.map { if (it.id == id) it.copy(name = name) else it })
    }

    fun deletePlaylist(id: String) = update { d -> d.copy(playlists = d.playlists.filterNot { it.id == id }) }

    fun restorePlaylist(p: Playlist, at: Int) = update { d ->
        if (d.playlists.any { it.id == p.id }) d else d.copy(playlists = d.playlists.toMutableList().apply { add(at.coerceIn(0, size), p) })
    }

    fun addToPlaylist(id: String, ids: List<Long>) = update { d ->
        d.copy(playlists = d.playlists.map { if (it.id == id) it.copy(trackIds = it.trackIds + ids.filter { t -> t >= 0 }) else it })
    }

    /** [index] – miejsce w [Playlist.trackIds]; [trackId] pilnuje, że to nadal ten sam utwór. */
    fun removeFromPlaylist(id: String, index: Int, trackId: Long) = update { d ->
        d.copy(playlists = d.playlists.map {
            if (it.id == id && it.trackIds.getOrNull(index) == trackId) it.copy(trackIds = it.trackIds.toMutableList().apply { removeAt(index) }) else it
        })
    }

    fun movePlaylistItem(id: String, from: Int, to: Int) = update { d ->
        d.copy(playlists = d.playlists.map {
            if (it.id != id || from !in it.trackIds.indices || to !in it.trackIds.indices) it
            else it.copy(trackIds = it.trackIds.toMutableList().apply { add(to, removeAt(from)) })
        })
    }

    fun saveRules(p: RulePlaylist) = update { d ->
        d.copy(rulePlaylists = if (d.rulePlaylists.any { it.id == p.id }) d.rulePlaylists.map { if (it.id == p.id) p else it } else d.rulePlaylists + p)
    }

    fun deleteRules(id: String) = update { d -> d.copy(rulePlaylists = d.rulePlaylists.filterNot { it.id == id }) }

    private fun read(f: File): UserData? = runCatching {
        val (data, r) = UserDataCodec.decode(JSONObject(f.readText()))
        refs = r
        data
    }.getOrNull()

    private fun load(): UserData {
        if (!file.exists() && !backup.exists()) return UserData()
        if (file.exists()) read(file)?.let { return it }
        // Uszkodzony plik zostaje pod inną nazwą, żeby następny zapis go nie zniszczył.
        if (file.exists()) runCatching { Files.move(file.toPath(), File(file.parentFile, "userdata-corrupt.json").toPath(), StandardCopyOption.REPLACE_EXISTING) }
        val old = if (backup.exists()) read(backup) else null
        recovery = if (old != null) Recovery.FROM_BACKUP else Recovery.LOST
        return old ?: UserData()
    }

    private val writeLock = Any()

    private fun write() = synchronized(writeLock) {
        val d = value
        val used = d.usedIds()
        val r = refs + used.filter { it !in refs }.mapNotNull { id -> device[id]?.let { id to it } }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(UserDataCodec.encode(d, r).toString())
        if (file.exists()) Files.move(file.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}
