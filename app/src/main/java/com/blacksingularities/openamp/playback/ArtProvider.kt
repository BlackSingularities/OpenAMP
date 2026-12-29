package com.blacksingularities.openamp.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.blacksingularities.openamp.BuildConfig
import com.blacksingularities.openamp.Graph
import com.blacksingularities.openamp.ui.ArtworkLoader
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileNotFoundException

/** Okładki dla Android Auto, które wczytuje je z własnego procesu. Tylko odczyt obrazków utworów z biblioteki. */
class ArtProvider : ContentProvider() {
    override fun onCreate() = true

    override fun getType(uri: Uri) = "image/jpeg"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("r")
        val ctx = context ?: throw FileNotFoundException()
        val id = uri.lastPathSegment?.toLongOrNull() ?: throw FileNotFoundException(uri.toString())
        val file = runBlocking {
            Graph.ensureScanned()
            val track = Graph.library.get(id) ?: return@runBlocking null
            val f = File(File(ctx.cacheDir, "auto-art").apply { mkdirs() }, "${track.albumId}_${track.size}.jpg")
            if (!f.exists()) {
                val bmp = ArtworkLoader.load(ctx, track, 400) ?: return@runBlocking null
                val tmp = File.createTempFile("art", null, f.parentFile)
                tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
                tmp.renameTo(f)
            }
            f
        } ?: throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        fun uri(trackId: Long): Uri = Uri.parse("content://${BuildConfig.APPLICATION_ID}.art/track/$trackId")
    }
}
