package io.github.muqadarali.offlinesearch.index

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import io.github.muqadarali.offlinesearch.data.MediaRow

/**
 * Reads MediaStore rows. Stateless: the caller (Indexer / worker) decides what to do with them.
 */
class Sweeper(private val ctx: Context) {

    private val projection = arrayOf(
        MediaStore.MediaColumns._ID,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.MIME_TYPE,
        MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.DATE_ADDED,
        MediaStore.MediaColumns.DATE_MODIFIED,
        MediaStore.MediaColumns.RELATIVE_PATH,
        MediaStore.MediaColumns.WIDTH,
        MediaStore.MediaColumns.HEIGHT,
        MediaStore.MediaColumns.DURATION,
    )

    /** Volumes that currently exist: primary + SD cards / USB (no duplicate primary alias). */
    fun volumes(): List<String> {
        val out = LinkedHashSet<String>()
        runCatching {
            for (vol in MediaStore.getExternalVolumeNames(ctx)) {
                out += if (vol == "external_primary") "external" else vol
            }
        }
        out += "external"
        return out.toList()
    }

    /**
     * Reads every row of [volume] whose date_modified >= [sinceSec] (or all rows when null),
     * calling [onRow] per row. Order: oldest-modified first so the cursor is resumable.
     */
    suspend fun sweep(volume: String, sinceSec: Long?, onRow: suspend (MediaRow) -> Unit) {
        val base = MediaStore.Files.getContentUri(volume)
        val selection = if (sinceSec != null) "${MediaStore.MediaColumns.DATE_MODIFIED} >= ?" else null
        val args = if (sinceSec != null) arrayOf(sinceSec.toString()) else null
        ctx.contentResolver.query(
            base, projection, selection, args,
            "${MediaStore.MediaColumns.DATE_MODIFIED} ASC, ${MediaStore.MediaColumns._ID} ASC",
        )?.use { c -> readAll(c, volume, onRow) }
    }

    /** Every live, indexable MediaStore id on [volume]. Used for deletion/cleanup diffing. */
    fun ids(volume: String): Set<Long> {
        val out = HashSet<Long>()
        val cols = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.RELATIVE_PATH,
        )
        ctx.contentResolver.query(MediaStore.Files.getContentUri(volume), cols, null, null, null)
            ?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    if (id <= 0) continue
                    val name = c.getStringOrNull(1) ?: continue
                    val mime = c.getStringOrNull(2) ?: ""
                    val relPath = c.getStringOrNull(3) ?: ""
                    if (IndexFilter.isIndexable(name, relPath, mime)) out += id
                }
            }
        return out
    }

    /** Reads one row by id, or null when it is gone. */
    fun readOne(volume: String, id: Long): MediaRow? {
        val base = MediaStore.Files.getContentUri(volume)
        ctx.contentResolver.query(base, projection, "${MediaStore.MediaColumns._ID} = ?", arrayOf(id.toString()), null)
            ?.use { c -> return if (c.moveToFirst()) readRow(c, volume) else null }
        return null
    }

    /** Reads one row directly from a notification uri (`content://media/<vol>/file/<id>`). */
    fun readByUri(uri: Uri): MediaRow? {
        val volume = volumeOf(uri) ?: return null
        val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return null
        return readOne(volume, id)
    }

    fun presumablyCollection(uri: Uri): Boolean {
        return runCatching { ContentUris.parseId(uri) }.isFailure
    }

    /** `content://media/<volume>/file/123` → `<volume>`; null for the collection root. */
    fun volumeOf(uri: Uri): String? {
        val segs = uri.pathSegments ?: return null
        // path: [<volume>, "file", "<id>"]
        return if (segs.size >= 3 && segs[1] == "file") segs[0] else null
    }

    private suspend fun readAll(c: Cursor, volume: String, onRow: suspend (MediaRow) -> Unit) {
        while (c.moveToNext()) {
            val row = readRow(c, volume)
            if (row != null) onRow(row)
        }
    }

    private fun readRow(c: Cursor, volume: String): MediaRow? {
        val id = c.getLong(0)
        if (id <= 0) return null
        val name = c.getStringOrNull(1) ?: return null
        val mime = c.getStringOrNull(2) ?: ""
        val size = c.getLongOr(3, 0L)
        val added = c.getLongOr(4, 0L).let { if (it < 1_000_000_000_000L) it * 1000 else it }
        val modified = c.getLongOr(5, 0L).let { if (it < 1_000_000_000_000L) it * 1000 else it }
        val relPath = c.getStringOrNull(6) ?: ""
        if (!IndexFilter.isIndexable(name, relPath, mime)) return null
        val width = c.getIntOrNull(7)
        val height = c.getIntOrNull(8)
        val duration = c.getIntOrNull(9)
        val uri = ContentUris.withAppendedId(MediaStore.Files.getContentUri(volume), id).toString()
        return MediaRow(
            id = id,
            volume = volume,
            uri = uri,
            relPath = relPath,
            name = name,
            mime = mime,
            size = size,
            dateAdded = added,
            dateModified = modified,
            dateTaken = null,
            width = width,
            height = height,
            duration = duration,
        )
    }

    private fun Cursor.getStringOrNull(i: Int): String? =
        if (i >= 0 && !isNull(i)) getString(i) else null

    private fun Cursor.getLongOr(i: Int, def: Long): Long =
        if (i >= 0 && !isNull(i)) getLong(i) else def

    private fun Cursor.getIntOrNull(i: Int): Int? =
        if (i >= 0 && !isNull(i)) getInt(i) else null
}
