package com.blacksingularities.openamp.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

enum class TagField(internal val v3: String, internal val v4: String, internal vararg val vorbis: String) {
    TITLE("TIT2", "TIT2", "TITLE"), ARTIST("TPE1", "TPE1", "ARTIST"), ALBUM("TALB", "TALB", "ALBUM"),
    ALBUM_ARTIST("TPE2", "TPE2", "ALBUMARTIST", "ALBUM ARTIST"), GENRE("TCON", "TCON", "GENRE"),
    YEAR("TYER", "TDRC", "DATE", "YEAR"), TRACK("TRCK", "TRCK", "TRACKNUMBER"), DISC("TPOS", "TPOS", "DISCNUMBER"),
}

/**
 * Znaczniki MP3 (ID3v2.3 i 2.4) oraz FLAC (komentarze Vorbis). Zmieniane są tylko wskazane pola – okładka, teksty,
 * ReplayGain i wszystko, czego nie znamy, przechodzi bez zmian. Dźwięku ten kod nie dotyka.
 */
object TagFile {
    /** Plik, którego nie da się bezpiecznie zapisać (inny format, uszkodzone lub bardzo stare znaczniki). */
    class Unsupported(message: String) : IOException(message)

    /** Nowy początek pliku; reszta zaczyna się w starym pliku od [bodyStart]. Równe długości – wystarczy podmienić początek. */
    class Plan(val head: ByteArray, val bodyStart: Long) {
        val inPlace: Boolean get() = head.size.toLong() == bodyStart
    }

    fun read(ch: FileChannel): Map<TagField, String> = open(ch).values()

    fun plan(ch: FileChannel, changes: Map<TagField, String>): Plan = open(ch).write(changes.mapValues { it.value.trim() })

    private interface Tags {
        fun values(): Map<TagField, String>
        fun write(changes: Map<TagField, String>): Plan
    }

    private fun open(ch: FileChannel): Tags {
        val h = ch.bytes(0, 10)
        val id3 = if (h.size == 10 && h.ascii(0, 3) == "ID3") 10L + synchsafe(h, 6) + (if (h[5].toInt() and 0x10 != 0) 10 else 0) else 0L
        if (id3 > ch.size()) throw Unsupported("ID3")
        val m = ch.bytes(id3, 4)
        if (m.size == 4 && m.ascii(0, 4) == "fLaC") return Flac(ch, id3)
        // Ramka MPEG warstwy III: 11 bitów synchronizacji i warstwa 01. Po znaczniku bywa jeszcze dopełnienie zerami.
        var at = id3
        while (at < id3 + 65536 && id3 > 0) { val b = ch.bytes(at, 1); if (b.isEmpty() || b[0] != 0.toByte()) break; at++ }
        val f = ch.bytes(at, 2)
        if (f.size < 2 || f[0].toInt() and 0xFF != 0xFF || f[1].toInt() and 0xE6 != 0xE2) throw Unsupported("format")
        return Id3(ch, id3)
    }

    // ---------- MP3 ----------

    private class Frame(val id: String, val flags: Int, val data: ByteArray)

    private class Id3(ch: FileChannel, private val end: Long) : Tags {
        private val major: Int
        private val frames = ArrayList<Frame>()

        init {
            if (end == 0L) major = 3 else {
                val h = ch.bytes(0, 10)
                major = h[3].toInt()
                if (major != 3 && major != 4) throw Unsupported("ID3v2.$major")
                val flags = h[5].toInt() and 0xFF
                var body = ch.bytes(10, synchsafe(h, 6))
                // W 2.3 usunięcie fałszywych synchronizacji obejmuje cały znacznik, w 2.4 – poszczególne ramki.
                if (major == 3 && flags and 0x80 != 0) body = resync(body)
                var at = 0
                if (flags and 0x40 != 0) at = if (major == 4) synchsafe(body, 0) else 4 + int32(body, 0)
                if (at < 0 || at > body.size) throw Unsupported("ID3")
                frames += parse(body, at, major == 4) ?: (if (major == 4) parse(body, at, false) else null) ?: throw Unsupported("ID3")
            }
        }

        /** null – rozmiary ramek się nie zgadzają (część programów zapisuje w 2.4 zwykłe liczby zamiast „synchsafe”). */
        private fun parse(b: ByteArray, from: Int, safe: Boolean): List<Frame>? {
            val out = ArrayList<Frame>()
            var p = from
            while (p + 10 <= b.size && b[p] != 0.toByte()) {
                val id = b.ascii(p, 4)
                if (!id.all { it in 'A'..'Z' || it in '0'..'9' }) return null
                if (safe && (4..7).any { b[p + it] < 0 }) return null
                val size = if (safe) synchsafe(b, p + 4) else int32(b, p + 4)
                if (size < 0 || size > b.size - p - 10) return null
                out += Frame(id, ((b[p + 8].toInt() and 0xFF) shl 8) or (b[p + 9].toInt() and 0xFF), b.copyOfRange(p + 10, p + 10 + size))
                p += 10 + size
            }
            return out
        }

        private fun ids(f: TagField) = setOf(f.v3, f.v4)

        override fun values() = TagField.entries.associateWith { f -> frames.firstOrNull { it.id in ids(f) }?.let { text(it) }.orEmpty() }

        private fun text(f: Frame): String {
            var d = f.data
            if (major == 4) {
                if (f.flags and 0x000C != 0) return ""
                if (f.flags and 0x0001 != 0 && d.size >= 4) d = d.copyOfRange(4, d.size)
                if (f.flags and 0x0002 != 0) d = resync(d)
            } else if (f.flags and 0x00C0 != 0) return ""
            if (d.isEmpty()) return ""
            val cs = when (d[0].toInt()) { 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; 3 -> Charsets.UTF_8; else -> Charsets.ISO_8859_1 }
            return String(d, 1, d.size - 1, cs).split('\u0000').map { it.removePrefix("\uFEFF").trim() }.filter { it.isNotEmpty() }.joinToString("; ")
        }

        override fun write(changes: Map<TagField, String>): Plan {
            val drop = changes.keys.flatMapTo(HashSet()) { ids(it) }
            val all = changes.filterValues { it.isNotEmpty() }.map { (f, v) ->
                val data = if (major == 4) byteArrayOf(3) + v.toByteArray() else byteArrayOf(1, 0xFF.toByte(), 0xFE.toByte()) + v.toByteArray(Charsets.UTF_16LE)
                Frame(if (major == 4) f.v4 else f.v3, 0, data)
            } + frames.filter { it.id !in drop }
            val out = ByteArrayOutputStream()
            all.forEach {
                out.write(it.id.toByteArray(Charsets.ISO_8859_1))
                out.write(if (major == 4) safeBytes(it.data.size) else intBytes(it.data.size))
                out.write(it.flags shr 8); out.write(it.flags)
                out.write(it.data)
            }
            val room = (end - 10).toInt()
            val size = if (end > 0 && out.size() <= room) room else out.size() + PADDING
            if (size >= 1 shl 28) throw Unsupported("ID3")
            val head = ByteArray(10 + size)
            "ID3".toByteArray().copyInto(head)
            head[3] = major.toByte()
            safeBytes(size).copyInto(head, 6)
            out.toByteArray().copyInto(head, 10)
            return Plan(head, end)
        }
    }

    // ---------- FLAC ----------

    private class Flac(ch: FileChannel, private val start: Long) : Tags {
        private class Block(val type: Int, val data: ByteArray)

        private val prefix = ch.bytes(0, start.toInt())
        private val blocks = ArrayList<Block>()
        private val end: Long
        private var vendor = ByteArray(0)
        private val comments = ArrayList<String>()

        init {
            var p = start + 4
            while (true) {
                val h = ch.bytes(p, 4)
                if (h.size < 4) throw Unsupported("FLAC")
                val size = int32(h, 0) and 0xFFFFFF
                val data = ch.bytes(p + 4, size)
                if (data.size != size) throw Unsupported("FLAC")
                blocks += Block(h[0].toInt() and 0x7F, data)
                p += 4 + size
                if (h[0] < 0) break
            }
            end = p
            if (blocks.first().type != 0) throw Unsupported("FLAC")
            blocks.firstOrNull { it.type == 4 }?.let { parse(it.data) }
        }

        private fun parse(d: ByteArray) {
            var p = 0
            fun chunk(): ByteArray {
                if (p + 4 > d.size) throw Unsupported("Vorbis")
                val n = le32(d, p)
                if (n < 0 || n > d.size - p - 4) throw Unsupported("Vorbis")
                return d.copyOfRange(p + 4, p + 4 + n).also { p += 4 + n }
            }
            vendor = chunk()
            if (p + 4 > d.size) throw Unsupported("Vorbis")
            val count = le32(d, p); p += 4
            repeat(count) { comments += String(chunk(), Charsets.UTF_8) }
        }

        private fun matches(c: String, f: TagField) = f.vorbis.any { c.substringBefore('=').equals(it, ignoreCase = true) }

        override fun values() = TagField.entries.associateWith { f -> comments.filter { matches(it, f) }.map { it.substringAfter('=', "") }.filter { it.isNotBlank() }.distinct().joinToString("; ") }

        override fun write(changes: Map<TagField, String>): Plan {
            val list = changes.filterValues { it.isNotEmpty() }.map { (f, v) -> "${f.vorbis[0]}=$v" } + comments.filter { c -> changes.keys.none { matches(c, it) } }
            val vc = ByteArrayOutputStream()
            vc.write(leBytes(vendor.size)); vc.write(vendor); vc.write(leBytes(list.size))
            list.forEach { c -> c.toByteArray().let { vc.write(leBytes(it.size)); vc.write(it) } }
            if (vc.size() > 0xFFFFFF) throw Unsupported("FLAC")
            // Strumień musi zaczynać się od STREAMINFO; komentarze zostają na swoim miejscu albo trafiają zaraz za nim.
            val keep = blocks.filter { it.type != 1 }.toMutableList()
            val at = keep.indexOfFirst { it.type == 4 }
            if (at >= 0) keep[at] = Block(4, vc.toByteArray()) else keep.add(1, Block(4, vc.toByteArray()))
            val used = start + 4 + keep.sumOf { 4 + it.data.size }
            val left = end - used
            val pad = if (left >= 4 && left - 4 <= 0xFFFFFF) (left - 4).toInt() else if (left == 0L) -1 else PADDING
            if (pad >= 0) keep += Block(1, ByteArray(pad))
            val out = ByteArrayOutputStream()
            out.write(prefix); out.write("fLaC".toByteArray())
            keep.forEachIndexed { i, b ->
                out.write(intBytes(b.data.size or ((b.type or (if (i == keep.lastIndex) 0x80 else 0)) shl 24)))
                out.write(b.data)
            }
            return Plan(out.toByteArray(), end)
        }
    }

    // ---------- Liczby i bajty ----------

    private const val PADDING = 4096

    private fun FileChannel.bytes(at: Long, n: Int): ByteArray {
        if (n < 0) throw Unsupported("size")
        val b = ByteBuffer.allocate(minOf(n.toLong(), (size() - at).coerceAtLeast(0)).toInt())
        while (b.hasRemaining()) if (read(b, at + b.position()) < 0) break
        return b.array().copyOf(b.position())
    }

    private fun ByteArray.ascii(at: Int, n: Int) = String(this, at, n, Charsets.ISO_8859_1)
    private fun u(b: ByteArray, i: Int) = b.getOrElse(i) { throw Unsupported("ID3") }.toInt() and 0xFF
    private fun int32(b: ByteArray, i: Int) = (u(b, i) shl 24) or (u(b, i + 1) shl 16) or (u(b, i + 2) shl 8) or u(b, i + 3)
    private fun le32(b: ByteArray, i: Int) = (u(b, i + 3) shl 24) or (u(b, i + 2) shl 16) or (u(b, i + 1) shl 8) or u(b, i)
    private fun synchsafe(b: ByteArray, i: Int) = ((u(b, i) and 0x7F) shl 21) or ((u(b, i + 1) and 0x7F) shl 14) or ((u(b, i + 2) and 0x7F) shl 7) or (u(b, i + 3) and 0x7F)
    private fun intBytes(n: Int) = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
    private fun leBytes(n: Int) = intBytes(n).reversedArray()
    private fun safeBytes(n: Int) = byteArrayOf((n shr 21 and 0x7F).toByte(), (n shr 14 and 0x7F).toByte(), (n shr 7 and 0x7F).toByte(), (n and 0x7F).toByte())

    /** Usuwa zera wstawione po bajtach 0xFF. */
    private fun resync(b: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(b.size)
        var i = 0
        while (i < b.size) {
            out.write(b[i].toInt())
            if (b[i] == 0xFF.toByte() && i + 1 < b.size && b[i + 1] == 0.toByte()) i++
            i++
        }
        return out.toByteArray()
    }
}
