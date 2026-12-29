package com.blacksingularities.openamp.data

/** Trwały ślad pliku: identyfikator MediaStore zmienia się po przebudowie bazy, ścieżka i rozmiar zwykle nie. */
data class TrackRef(val path: String, val size: Long) {
    val name: String get() = path.substringAfterLast('/')
}

/** Dopasowanie zapamiętanych utworów do plików, które są teraz na urządzeniu. */
class DeviceIndex(private val device: Map<Long, TrackRef>) {
    private val byPath = device.entries.associate { it.value.path.lowercase() to it.key }
    // Ta sama nazwa i rozmiar w dwóch miejscach nie rozstrzyga, o który plik chodzi.
    private val byNameSize = device.entries.groupBy { it.value.name.lowercase() to it.value.size }.filterValues { it.size == 1 }.mapValues { it.value[0].key }

    val isEmpty: Boolean get() = device.isEmpty()

    /** Obecny identyfikator pliku; [id] – poprzedni, ważny tylko wtedy, gdy wskazuje ten sam plik. */
    fun find(ref: TrackRef, id: Long? = null): Long? {
        byPath[ref.path.lowercase()]?.let { return it }
        val same = id?.let { device[it] }
        if (same != null && (same.size == ref.size || same.name.equals(ref.name, ignoreCase = true))) return id
        return byNameSize[ref.name.lowercase() to ref.size]
    }

    operator fun contains(id: Long) = id in device

    data class Plan(val moved: Map<Long, Long>, val gone: Set<Long>)

    /**
     * Co zrobić z zapamiętanymi utworami. Znika tylko plik, o którym wiadomo, że był na dostępnym nośniku i już go
     * nie ma ([deleted]); utwory z wyjętej karty i te bez zapisanej ścieżki zostają nietknięte.
     */
    fun plan(used: Set<Long>, refs: Map<Long, TrackRef>, deleted: (String) -> Boolean): Plan {
        if (isEmpty) return Plan(emptyMap(), emptySet())
        val moved = HashMap<Long, Long>()
        val gone = HashSet<Long>()
        used.forEach { id ->
            val ref = refs[id] ?: return@forEach
            val now = find(ref, id)
            if (now == null) { if (deleted(ref.path)) gone += id } else if (now != id) moved[id] = now
        }
        return Plan(moved, gone)
    }
}

/** Zamiana identyfikatorów: null – utwór usunięty. */
fun DeviceIndex.Plan.apply(id: Long): Long? = if (id in gone) null else moved[id] ?: id

fun UserData.relink(map: (Long) -> Long?): UserData {
    val st = HashMap<Long, PlayStat>()
    stats.forEach { (id, s) ->
        val n = map(id) ?: return@forEach
        val o = st[n]
        st[n] = if (o == null) s else PlayStat(o.count + s.count, maxOf(o.lastPlayed, s.lastPlayed), o.listenMs + s.listenMs)
    }
    return copy(
        stats = st,
        favorites = favorites.mapNotNullTo(HashSet(), map),
        disliked = disliked.mapNotNullTo(HashSet(), map),
        playlists = playlists.map { p -> p.copy(trackIds = p.trackIds.mapNotNull(map)) },
    )
}

/** Wszystkie utwory, do których odwołują się dane użytkownika. */
fun UserData.usedIds(): Set<Long> = HashSet<Long>().apply {
    addAll(stats.keys); addAll(favorites); addAll(disliked); playlists.forEach { addAll(it.trackIds) }
}
