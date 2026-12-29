package com.blacksingularities.openamp.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.blacksingularities.openamp.i18n.tr

/** Plik audio otwarty z innej aplikacji: utwór z biblioteki, a gdy go w niej nie ma – odtwarzany wprost z podanego adresu. */
object ExternalFile {
    fun resolve(context: Context, library: MediaLibrary, uri: Uri): Track? {
        val last = uri.lastPathSegment.orEmpty()
        // Identyfikator coś znaczy tylko w adresach systemowej bazy multimediów.
        if (uri.authority == "media" || uri.authority == "com.android.providers.media.documents") {
            last.substringAfterLast(':').toLongOrNull()?.let { library.get(it) }?.let { return it }
        }
        var name = last.substringAfterLast('/')
        var size = -1L
        if (uri.scheme == "file") {
            library.tracks.value.firstOrNull { it.path == uri.path }?.let { return it }
            size = java.io.File(uri.path.orEmpty()).length()
        } else runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        if (size > 0) library.tracks.value.firstOrNull { it.size == size && it.path.substringAfterLast('/') == name }?.let { return it }

        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uri)
            fun s(k: Int) = r.extractMetadata(k)?.trim().orEmpty()
            val artist = s(MediaMetadataRetriever.METADATA_KEY_ARTIST).ifEmpty { tr("Nieznany wykonawca") }
            // Stały dla pliku i zawsze ujemny – nie pomyli się z biblioteką, a pamięć podręczna tekstów i fal pasuje.
            val id = -1L - (uri.toString().fold(size) { h, c -> h * 31 + c.code } and 0x3FFF_FFFF_FFFF_FFFFL)
            Track(
                id = id,
                title = s(MediaMetadataRetriever.METADATA_KEY_TITLE).ifEmpty { name.substringBeforeLast('.') },
                artist = artist,
                album = s(MediaMetadataRetriever.METADATA_KEY_ALBUM).ifEmpty { tr("Nieznany album") },
                albumId = id,
                albumArtist = s(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST).ifEmpty { artist },
                genre = s(MediaMetadataRetriever.METADATA_KEY_GENRE),
                composer = s(MediaMetadataRetriever.METADATA_KEY_COMPOSER),
                year = s(MediaMetadataRetriever.METADATA_KEY_YEAR).toIntOrNull() ?: 0,
                trackNumber = s(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER).substringBefore('/').toIntOrNull() ?: 0,
                discNumber = 1,
                durationMs = s(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0,
                dateAdded = 0,
                size = size.coerceAtLeast(0),
                path = if (uri.scheme == "file") uri.path.orEmpty() else name,
                mime = s(MediaMetadataRetriever.METADATA_KEY_MIMETYPE),
                externalUri = uri.toString(),
            ).also { library.addExternal(it) }
        } catch (_: Exception) {
            null
        } finally {
            r.release()
        }
    }
}
