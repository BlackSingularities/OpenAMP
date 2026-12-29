package com.blacksingularities.openamp

import com.blacksingularities.openamp.data.TagField
import com.blacksingularities.openamp.data.TagFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class TagFileTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val audio = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0) + ByteArray(5000) { (it * 7).toByte() }

    private fun be(n: Int) = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
    private fun le(n: Int) = be(n).reversedArray()
    private fun safe(n: Int) = byteArrayOf((n shr 21).toByte(), (n shr 14 and 127).toByte(), (n shr 7 and 127).toByte(), (n and 127).toByte())
    private fun frame(id: String, data: ByteArray, v4: Boolean = false) = id.toByteArray() + (if (v4) safe(data.size) else be(data.size)) + byteArrayOf(0, 0) + data
    private fun id3(major: Int, body: ByteArray, flags: Int = 0) = "ID3".toByteArray() + byteArrayOf(major.toByte(), 0, flags.toByte()) + safe(body.size) + body

    private fun edit(file: ByteArray, changes: Map<TagField, String>): Pair<ByteArray, Boolean> {
        val f = File(tmp.root, "f").apply { writeBytes(file) }
        val plan = RandomAccessFile(f, "r").channel.use { TagFile.plan(it, changes) }
        return plan.head + file.copyOfRange(plan.bodyStart.toInt(), file.size) to plan.inPlace
    }

    private fun read(file: ByteArray) = File(tmp.root, "r").apply { writeBytes(file) }.let { f -> RandomAccessFile(f, "r").channel.use { TagFile.read(it) } }

    private fun ByteArray.contains(x: ByteArray) = (0..size - x.size).any { i -> x.indices.all { this[i + it] == x[it] } }

    private val cover = "APIC-okładka".toByteArray() + ByteArray(300) { 0xFF.toByte() }

    @Test
    fun mp3KeepsAudioAndOtherFrames() {
        for (major in 3..4) {
            val v4 = major == 4
            val src = id3(major, frame("TIT2", byteArrayOf(0) + "Old".toByteArray(), v4) + frame("TPE1", byteArrayOf(0) + "Art".toByteArray(), v4) + frame("APIC", cover, v4) + ByteArray(200)) + audio
            val (out, inPlace) = edit(src, mapOf(TagField.TITLE to "Żółć", TagField.YEAR to "1999"))
            assertTrue(inPlace)
            assertEquals(src.size, out.size)
            val t = read(out)
            assertEquals(listOf("Żółć", "Art", "1999"), listOf(t[TagField.TITLE], t[TagField.ARTIST], t[TagField.YEAR]))
            assertTrue(out.contains(cover))
            assertArrayEquals(audio, out.copyOfRange(out.size - audio.size, out.size))
        }
    }

    @Test
    fun mp3GrowsWhenThereIsNoRoomAndTagCanBeAdded() {
        listOf(audio, id3(3, frame("TPE1", byteArrayOf(0) + "Art".toByteArray())) + audio).forEach { src ->
            val (out, inPlace) = edit(src, mapOf(TagField.TITLE to "x".repeat(500)))
            assertTrue(!inPlace)
            assertEquals("x".repeat(500), read(out)[TagField.TITLE])
            assertArrayEquals(audio, out.copyOfRange(out.size - audio.size, out.size))
            // Druga zmiana mieści się w dopełnieniu.
            assertTrue(edit(out, mapOf(TagField.ALBUM to "Album")).second)
        }
    }

    @Test
    fun emptyValueRemovesField() {
        val src = id3(3, frame("TIT2", byteArrayOf(0) + "Old".toByteArray()) + ByteArray(50)) + audio
        val out = edit(src, mapOf(TagField.TITLE to " ")).first
        assertEquals("", read(out)[TagField.TITLE])
        assertTrue(!out.contains("TIT2".toByteArray()))
    }

    @Test
    fun plainSizesInV24AndUnsyncInV23() {
        val big = byteArrayOf(0) + "y".repeat(200).toByteArray()
        assertEquals("y".repeat(200), read(id3(4, frame("TIT2", big, false) + frame("TPE1", byteArrayOf(3) + "A".toByteArray(), false)) + audio)[TagField.TITLE])
        val utf = byteArrayOf(1, 0xFF.toByte(), 0xFE.toByte()) + "Ab".toByteArray(Charsets.UTF_16LE)
        val body = frame("TIT2", utf)
        val unsync = body.flatMap { b -> if (b == 0xFF.toByte()) listOf(b, 0) else listOf(b) }.toByteArray()
        assertEquals("Ab", read(id3(3, unsync, 0x80) + audio)[TagField.TITLE])
    }

    private fun flac(blocks: List<Pair<Int, ByteArray>>) = "fLaC".toByteArray() +
        blocks.mapIndexed { i, (t, d) -> be(d.size or ((t or if (i == blocks.lastIndex) 0x80 else 0) shl 24)) + d }.reduce(ByteArray::plus) + audio

    private fun vorbis(vararg c: String) = le(3) + "ref".toByteArray() + le(c.size) + c.map { le(it.toByteArray().size) + it.toByteArray() }.fold(ByteArray(0), ByteArray::plus)

    @Test
    fun flac() {
        val info = ByteArray(34) { it.toByte() }
        val tags = vorbis("title=Old", "ARTIST=A", "ARTIST=B", "REPLAYGAIN_TRACK_GAIN=-5 dB")
        val seek = 3 to ByteArray(18) { 9 }
        val padded = flac(listOf(0 to info, seek, 4 to tags, 6 to cover, 1 to ByteArray(500)))
        val (a, inPlace) = edit(padded, mapOf(TagField.TITLE to "Nowy tytuł", TagField.TRACK to "7"))
        assertTrue(inPlace)
        assertEquals(padded.size, a.size)
        val (b, grown) = edit(flac(listOf(0 to info, seek, 4 to tags, 6 to cover)), mapOf(TagField.TITLE to "Nowy tytuł", TagField.TRACK to "7"))
        assertTrue(!grown)
        listOf(a, b).forEach { f ->
            val t = read(f)
            assertEquals(listOf("Nowy tytuł", "A; B", "7"), listOf(t[TagField.TITLE], t[TagField.ARTIST], t[TagField.TRACK]))
            assertTrue(f.contains(cover) && f.contains("REPLAYGAIN_TRACK_GAIN=-5 dB".toByteArray()) && f.contains(seek.second))
            assertArrayEquals(audio, f.copyOfRange(f.size - audio.size, f.size))
        }
        assertEquals("X", read(edit(flac(listOf(0 to info)), mapOf(TagField.ALBUM to "X")).first)[TagField.ALBUM])
    }

    @Test
    fun otherAndDamagedFilesAreRefused() {
        val bad = listOf(
            ByteArray(0), ByteArray(100), "RIFFxxxxWAVE".toByteArray(), byteArrayOf(0, 0, 0, 32) + "ftypM4A ".toByteArray(),
            id3(2, ByteArray(20)) + audio, id3(3, "TIT2".toByteArray() + be(9999) + ByteArray(20)) + audio,
            "ID3".toByteArray() + byteArrayOf(3, 0, 0) + safe(1 shl 20), "fLaC".toByteArray() + be(1000),
        )
        bad.forEach { assertTrue(runCatching { edit(it, mapOf(TagField.TITLE to "x")) }.exceptionOrNull() is TagFile.Unsupported) }
    }
}
