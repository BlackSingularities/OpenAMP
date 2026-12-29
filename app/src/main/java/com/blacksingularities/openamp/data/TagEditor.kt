package com.blacksingularities.openamp.data

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Zapis znaczników w plikach użytkownika. Przed zmianą powstaje pełna kopia pliku w pamięci aplikacji; znika dopiero po
 * udanym zapisie. Gdy zapis się nie uda, plik wraca do poprzedniej postaci, a po zamknięciu aplikacji w trakcie kopia
 * czeka na przywrócenie ([interrupted]).
 */
object TagEditor {
    private lateinit var app: Context
    private val dir get() = File(app.filesDir, "tagedit")
    private val copy get() = File(dir, "original")
    private val note get() = File(dir, "file.json")

    fun init(context: Context) { app = context }

    fun read(uri: Uri): Map<TagField, String> =
        app.contentResolver.openFileDescriptor(uri, "r")!!.use { fd -> FileInputStream(fd.fileDescriptor).channel.use { TagFile.read(it) } }

    class Interrupted(val uri: Uri, val name: String, val path: String)

    fun interrupted(): Interrupted? = runCatching {
        if (!copy.exists() || !note.exists()) return null
        val o = JSONObject(note.readText())
        Interrupted(Uri.parse(o.getString("uri")), o.getString("name"), o.getString("path"))
    }.getOrNull()

    fun discard() { note.delete(); copy.delete() }

    fun restore(i: Interrupted) {
        writeBack(i.uri)
        discard()
        scan(i.path)
    }

    @Synchronized
    fun write(t: Track, changes: Map<TagField, String>) {
        if (changes.isEmpty()) return
        if (interrupted() != null) throw IOException("tagedit")
        dir.mkdirs()
        val cr = app.contentResolver
        cr.openFileDescriptor(t.uri, "r")!!.use { fd ->
            if (dir.usableSpace < fd.statSize + (16L shl 20)) throw IOException("ENOSPC")
            FileInputStream(fd.fileDescriptor).use { i -> FileOutputStream(copy).use { o -> i.copyTo(o); o.fd.sync() } }
        }
        try {
            FileInputStream(copy).channel.use { src ->
                val plan = TagFile.plan(src, changes)
                val body = src.size() - plan.bodyStart
                cr.openFileDescriptor(t.uri, "rw")!!.use { fd ->
                    // Od tej chwili przerwanie pracy zostawia ślad, z którego da się przywrócić plik.
                    note.writeText(JSONObject().put("uri", t.uri.toString()).put("name", t.path.substringAfterLast('/')).put("path", t.path).toString())
                    FileOutputStream(fd.fileDescriptor).channel.use { out ->
                        out.put(ByteBuffer.wrap(plan.head), 0)
                        if (!plan.inPlace) {
                            copyRange(src, plan.bodyStart, out, plan.head.size.toLong())
                            out.truncate(plan.head.size + body)
                        }
                        out.force(true)
                    }
                }
                // Odczyt kontrolny: rozmiar i nowe wartości muszą się zgadzać.
                cr.openFileDescriptor(t.uri, "r")!!.use { fd ->
                    FileInputStream(fd.fileDescriptor).channel.use { c ->
                        val now = TagFile.read(c)
                        if (c.size() != plan.head.size + body || changes.any { (k, v) -> now[k] != v.trim() }) throw IOException("verify")
                    }
                }
            }
        } catch (e: Exception) {
            // Bez wpisu nic nie zostało jeszcze zapisane. Nieudane przywrócenie zostawia kopię na później.
            if (note.exists()) writeBack(t.uri)
            discard()
            throw e
        }
        discard()
        scan(t.path)
    }

    private fun writeBack(uri: Uri) {
        FileInputStream(copy).channel.use { src ->
            app.contentResolver.openFileDescriptor(uri, "rw")!!.use { fd ->
                FileOutputStream(fd.fileDescriptor).channel.use { out ->
                    copyRange(src, 0, out, 0)
                    out.truncate(src.size())
                    out.force(true)
                }
            }
        }
    }

    private fun FileChannel.put(b: ByteBuffer, at: Long) {
        var p = at
        while (b.hasRemaining()) p += write(b, p)
    }

    private fun copyRange(src: FileChannel, from: Long, out: FileChannel, to: Long) {
        val b = ByteBuffer.allocate(1 shl 18)
        var p = from
        while (true) {
            b.clear()
            val n = src.read(b, p)
            if (n <= 0) break
            b.flip()
            out.put(b, to + p - from)
            p += n
        }
    }

    /** MediaStore musi odczytać plik od nowa – wtedy biblioteka odświeży się sama. */
    private fun scan(path: String) = MediaScannerConnection.scanFile(app, arrayOf(path), null, null)
}
