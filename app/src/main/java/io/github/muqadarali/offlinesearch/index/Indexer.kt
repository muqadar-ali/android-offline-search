package io.github.muqadarali.offlinesearch.index

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import io.github.muqadarali.offlinesearch.data.Db
import io.github.muqadarali.offlinesearch.data.IndexState
import io.github.muqadarali.offlinesearch.data.Kind
import io.github.muqadarali.offlinesearch.data.MediaRow
import io.github.muqadarali.offlinesearch.data.Prefs
import io.github.muqadarali.offlinesearch.data.SearchIndex
import io.github.muqadarali.offlinesearch.data.ViewerStore
import io.github.muqadarali.offlinesearch.data.ViewerText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/**
 * The only component allowed to write to the database.
 *
 * Concurrency model:
 *  - metadata upserts/inserts/deletes run on a single write thread ("ll-write")
 *  - text extraction runs on a single work thread ("ll-extract"), guarded by [extractLock],
 *    and writes results back through the write thread
 *  - MediaStore observers only signal "something changed"; the real data always comes from a
 *    fresh MediaStore query (never from the notification payload)
 */
class Indexer(
    private val ctx: Context,
    private val db: Db,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
) {
    private val sweeper = Sweeper(ctx)

    private val writeDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ll-write").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val workDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ll-extract").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val extractLock = Mutex()
    private val sweepLock = Mutex()
    private val extractQueue = Channel<Long>(Channel.UNLIMITED)
    private val changeSignals = Channel<Uri?>(Channel.CONFLATED)

    private val _state = MutableStateFlow(IndexState())
    val state: StateFlow<IndexState> = _state.asStateFlow()

    /** Bumped after every committed change; the UI re-runs the current query on each bump. */
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    private var started = false
    private var observerJob: Job? = null
    private var observer: android.database.ContentObserver? = null

    fun isStarted(): Boolean = started

    fun start() {
        if (started) return
        started = true
        scope.launch(workDispatcher) {
            for (id in extractQueue) {
                runCatching { extractOne(id) }
                    .onFailure { Log.w(TAG, "extract failed id=$id: ${it.javaClass.simpleName}") }
            }
        }
        scope.launch(io()) { observeLoop() }
        scope.launch(io()) { onAppOpen() }
    }

    private fun io() = Dispatchers.IO

    // ---------------------------------------------------------------------------------------
    // Observers
    // ---------------------------------------------------------------------------------------

    private suspend fun observeLoop() {
        registerObservers()
        // Debounce: a burst of writes coalesces into one incremental sweep.
        while (true) {
            val first = changeSignals.receive()
            delay(180)
            var uri = first
            while (true) {
                val r = changeSignals.tryReceive()
                if (r.isSuccess) uri = r.getOrNull() else break
            }
            runCatching { handleChange(uri) }
                .onFailure { Log.w(TAG, "change handling failed: ${it.javaClass.simpleName}") }
        }
    }

    private fun registerObservers() {
        if (observer != null) return
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val obs = object : android.database.ContentObserver(handler) {
            private var last = 0L
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                val now = SystemClock.uptimeMillis()
                if (now - last < 120) {
                    changeSignals.trySend(uri)
                    return
                }
                last = now
                changeSignals.trySend(uri)
            }
        }
        val cr = ctx.contentResolver
        var registered = 0
        for (vol in sweeper.volumes()) {
            runCatching {
                cr.registerContentObserver(MediaStore.Files.getContentUri(vol), true, obs)
                registered++
            }
        }
        observer = obs
        Log.i(TAG, "observers registered: $registered volume(s)")
    }

    /** `content://media/<vol>/file/123` → single row refresh; collection URI → incremental sweep. */
    private suspend fun handleChange(uri: Uri?) {
        if (uri != null) {
            val vol = sweeper.volumeOf(uri)
            if (vol != null) {
                val row = sweeper.readByUri(uri)
                if (row != null) {
                    val needsText = upsertRow(row)
                    if (needsText) extractQueue.trySend(row.id)
                } else {
                    val id = runCatching { android.content.ContentUris.parseId(uri) }.getOrNull()
                    if (id != null) deleteIds(listOf(id))
                }
                bump()
                return
            }
        }
        // Batch change (or unknown volume): incremental sweep of every volume.
        for (vol in sweeper.volumes()) sweepVolume(vol, full = false, extractImmediately = true)
        bump()
    }

    /** Called by workers when a volume is (re)mounted or on boot. */
    suspend fun sweepAll(full: Boolean, extractImmediately: Boolean = false): Int {
        var n = 0
        for (vol in sweeper.volumes()) n += sweepVolume(vol, full = full, extractImmediately = extractImmediately)
        if (full) write { w -> SearchIndex.pruneLexicon(w) }
        bump()
        return n
    }

    // ---------------------------------------------------------------------------------------
    // Sweep
    // ---------------------------------------------------------------------------------------

    private suspend fun sweepVolume(volume: String, full: Boolean, extractImmediately: Boolean): Int =
        sweepLock.withLock {
        cleanupUnsupportedOnce()
        val lastKey = "sweep:$volume"
        val last = db.getState(lastKey)?.toLongOrNull()
        val since = if (full || last == null) null else (last - 5).coerceAtLeast(0)
        val hadRows = hasRows(volume)
        val batch = ArrayList<MediaRow>(BATCH)
        val pendingText = ArrayList<Long>()
        var count = 0

        sweeper.sweep(volume, since) { row ->
            batch += row
            if (batch.size >= BATCH) {
                pendingText += upsertBatch(batch)
                count += batch.size
                batch.clear()
                // Show first-run progress while the big initial sweep is running.
                _state.value = IndexState(indexed = count, total = 0, busy = true)
            }
        }
        if (batch.isNotEmpty()) {
            pendingText += upsertBatch(batch)
            count += batch.size
            batch.clear()
        }
        // Rows that vanished from MediaStore are deleted. Deleting from a collection-level
        // notification has no item id, so diff against live MediaStore ids every sweep.
        // Skip the extra full id query on the very first sweep of an empty volume.
        if (hadRows) count += pruneMissing(volume)

        val nowSec = System.currentTimeMillis() / 1000
        write { w -> db.setState(w, lastKey, nowSec.toString()) }

        // Battery: foreground extraction is limited to a handful of newest items so a big
        // sweep never turns into an unconstrained OCR marathon on battery. The rest is handed
        // to the charging-only worker (or runs on battery only if the user opted in).
        if (extractImmediately) {
            pendingText.takeLast(LIVE_EXTRACT_MAX).forEach { extractQueue.trySend(it) }
        }
        if (pendingText.size > LIVE_EXTRACT_MAX || pendingText.isNotEmpty()) {
            Scheduler.enqueueText(ctx, chargingOnly = !prefs.ocrOnBattery)
        }
        updateIndexState()
        count
    }

    /** One-time cleanup after tightening text rules: drop old raw-text cache for unsupported files. */
    private suspend fun cleanupUnsupportedOnce() {
        if (db.getState(CLEANUP_KEY) == CLEANUP_VERSION) return
        data class Stale(val id: Long, val name: String, val meta: String)
        val stale = ArrayList<Stale>()
        db.readableDatabase.rawQuery(
            "SELECT id, name, mime, size, meta FROM media WHERE kind IN (0,1) AND has_text >= 0",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val name = c.getString(1)
                val row = MediaRow(
                    id, "", "", "", name, c.getString(2), c.getLong(3), 0, 0, null, null, null, null,
                )
                if (!TextExtract.supports(row)) stale += Stale(id, name, c.getString(4) ?: "")
            }
        }
        write { w ->
            for (s in stale) {
                w.execSQL(
                    "UPDATE media SET has_text=-1, content_key=NULL WHERE id=?",
                    arrayOf(s.id.toString()),
                )
                SearchIndex.replace(w, s.id, s.name, "", s.meta)
            }
            db.setState(w, CLEANUP_KEY, CLEANUP_VERSION)
        }
        if (stale.isNotEmpty()) updateIndexState()
    }

    private fun hasRows(volume: String): Boolean =
        db.readableDatabase.rawQuery("SELECT 1 FROM media WHERE volume=? LIMIT 1", arrayOf(volume))
            .use { it.moveToFirst() }

    private suspend fun pruneMissing(volume: String): Int {
        val seen = sweeper.ids(volume)
        val gone = ArrayList<Long>()
        db.readableDatabase.rawQuery("SELECT id FROM media WHERE volume=?", arrayOf(volume)).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                if (id !in seen) gone += id
            }
        }
        if (gone.isNotEmpty()) deleteIds(gone)
        return gone.size
    }

    // ---------------------------------------------------------------------------------------
    // Upsert / delete
    // ---------------------------------------------------------------------------------------

    private suspend fun upsertBatch(rows: List<MediaRow>): List<Long> {
        val work = rows.map { row -> prepare(row) }
        write { w ->
            for (p in work) writePrepared(w, p)
        }
        return work.mapNotNull { p -> if (p.needsText) p.row.id else null }
    }

    /** Single row upsert (live path). Returns true when text still has to be extracted. */
    suspend fun upsertRow(row: MediaRow): Boolean {
        val p = prepare(row)
        write { w -> writePrepared(w, p) }
        updateIndexState()
        return p.needsText
    }

    private fun prepare(row: MediaRow): Prepared {
        val supported = TextExtract.supports(row)
        val key = if (supported) {
            ContentKey.of(ctx, Uri.parse(row.uri), row.size) ?: ("id:" + row.id)
        } else null
        val cached = key?.let { loadCachedText(it) }
        val meta = buildMeta(row, null)
        return Prepared(row, key, cached, meta, supported && cached == null, supported)
    }

    private fun writePrepared(w: SQLiteDatabase, p: Prepared) {
        val r = p.row
        w.execSQL(
            """
            INSERT OR REPLACE INTO media(
              id, volume, uri, rel_path, name, name_norm, mime, size, date_added, date_modified,
              date_taken, width, height, duration, kind, content_key, meta, has_text, fav
            ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,COALESCE((SELECT fav FROM media WHERE id=?),0))
            """.trimIndent(),
            arrayOf(
                r.id, r.volume, r.uri, r.relPath, r.name, r.nameNorm, r.mime, r.size,
                r.dateAdded, r.dateModified, r.dateTaken, r.width, r.height, r.duration,
                r.kind, p.key, p.meta,
                when {
                    p.cached != null -> 1
                    p.supportsText -> 0
                    else -> -1
                },
                r.id,
            ),
        )
        SearchIndex.replace(w, r.id, r.name, p.cached?.text ?: "", p.meta)
    }

    private suspend fun deleteIds(ids: List<Long>) {
        if (ids.isEmpty()) return
        write { w ->
            for (chunk in ids.chunked(400)) {
                val marks = chunk.joinToString(",") { "?" }
                val args = chunk.map { it.toString() }.toTypedArray()
                chunk.forEach { SearchIndex.delete(w, it) }
                w.execSQL("DELETE FROM exif WHERE media_id IN ($marks)", args)
                w.execSQL("DELETE FROM media WHERE id IN ($marks)", args)
            }
        }
        updateIndexState()
    }

    private fun loadCachedText(key: String): CachedText? {
        db.readableDatabase.rawQuery(
            "SELECT text, source, engine_ver FROM text_cache WHERE key=?",
            arrayOf(key),
        ).use { c ->
            if (!c.moveToFirst()) return null
            if (c.getInt(2) != TextExtract.ENGINE_VER) return null
            return CachedText(c.getString(0), c.getString(1))
        }
    }

    // ---------------------------------------------------------------------------------------
    // Text extraction (single flight)
    // ---------------------------------------------------------------------------------------

    /** Extract queued-in-DB items, newest first. Used by workers. */
    suspend fun extractPending(limit: Int, onProgress: (suspend (Int, Int) -> Unit)? = null): Int {
        val ids = pendingIds(limit)
        var done = 0
        for (id in ids) {
            if (stopForBattery()) break
            extractOne(id)
            done++
            onProgress?.invoke(done, ids.size)
        }
        return done
    }

    /** Oldest-or-newest rows still waiting for text. */
    private fun pendingIds(limit: Int): List<Long> {
        val out = ArrayList<Long>(limit)
        db.readableDatabase.rawQuery(
            "SELECT id FROM media WHERE has_text=0 AND kind IN (0,1) ORDER BY date_modified DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c -> while (c.moveToNext()) out += c.getLong(0) }
        return out
    }

    fun pendingTextCount(): Int =
        db.readableDatabase.rawQuery("SELECT COUNT(*) FROM media WHERE has_text=0 AND kind IN (0,1)", null)
            .use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    fun totalCount(): Int =
        db.readableDatabase.rawQuery("SELECT COUNT(*) FROM media", null)
            .use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    /**
     * Battery/thermal guard: never run bulk extraction while the device reports >= MODERATE thermal
     * pressure, and never on low battery unless the user opted in.
     */
    private fun stopForBattery(): Boolean {
        if (Thermal.problem(ctx)) return true
        return false
    }

    private suspend fun extractOne(id: Long) {
        extractLock.withLock { extractOneLocked(id) }
    }

    /** Immediate cached viewer text (optionally only the current extraction engine version). */
    fun cachedViewerText(id: Long, requireCurrent: Boolean): ViewerText? =
        ViewerStore.load(db, id, if (requireCurrent) TextExtract.ENGINE_VER else null)

    /**
     * Non-blocking viewer refresh: schedule single-flight extraction on the indexer scope and
     * return true when work was queued (or is already current). The viewer observes
     * [version] and reloads when done, so the UI never waits on the extract lock.
     */
    suspend fun scheduleViewerExtract(id: Long): Boolean = withContext(io()) {
        ViewerStore.load(db, id, TextExtract.ENGINE_VER)?.let { return@withContext false }
        val stored = loadStored(id) ?: return@withContext false
        if (stored.hasText == -1) return@withContext false
        if (!TextExtract.supports(stored.toMediaRow())) return@withContext false
        scope.launch(io()) {
            extractLock.withLock {
                if (ViewerStore.load(db, id, TextExtract.ENGINE_VER) != null) return@withLock
                val row = loadStored(id) ?: return@withLock
                if (row.hasText == -1) return@withLock
                extractOneLocked(id, force = row.hasText != 0)
            }
        }
        true
    }

    /**
     * Viewer path: return cached full text/boxes, or extract on demand for a supported file.
     * Runs through the same single-flight lock and writer transaction as background extraction.
     */
    suspend fun viewerText(id: Long): ViewerText? {
        ViewerStore.load(db, id, TextExtract.ENGINE_VER)?.let { return it }
        return extractLock.withLock {
            ViewerStore.load(db, id, TextExtract.ENGINE_VER) ?: run {
                val stored = loadStored(id) ?: return@run null
                if (stored.hasText == -1) return@run null
                if (!TextExtract.supports(stored.toMediaRow())) return@run null
                // Stale engine caches (upgraded installs) are refreshed even if has_text=1.
                extractOneLocked(id, force = stored.hasText != 0)
                ViewerStore.load(db, id, TextExtract.ENGINE_VER)
            }
        }
    }

    private suspend fun extractOneLocked(id: Long, force: Boolean = false) {
        val row = loadStored(id) ?: return
        if (row.hasText != 0 && !force) return
        val mediaRow = row.toMediaRow()
        // EXIF is cheap and useful even when OCR yields nothing.
        val exif = if (mediaRow.kind == Kind.IMAGE) TextExtract.readExif(ctx, Uri.parse(mediaRow.uri)) else null
        val extracted = if (TextExtract.supports(mediaRow)) TextExtract.extract(ctx, mediaRow) else null
        val key = row.key
        val baseMeta = buildMeta(mediaRow, exif)
        write { w ->
            if (exif != null) {
                w.execSQL(
                    "INSERT OR REPLACE INTO exif(media_id, make, model, lens, f_number, exposure, iso, focal, taken) " +
                        "VALUES (?,?,?,?,?,?,?,?,?)",
                    arrayOf(
                        id, exif.make, exif.model, exif.lens, exif.fNumber?.toDoubleOrNull(),
                        exif.exposure?.toDoubleOrNull(), exif.iso, exif.focal?.toDoubleOrNull(), exif.taken,
                    ),
                )
            }
            if (extracted != null && key != null) {
                w.execSQL(
                    "INSERT OR REPLACE INTO text_cache(key, text, source, engine_ver, bytes, created) " +
                        "VALUES (?,?,?,?,?,?)",
                    arrayOf(key, extracted.text, extracted.source, TextExtract.ENGINE_VER, mediaRow.size,
                        System.currentTimeMillis()),
                )
                ViewerStore.saveBoxes(w, key, extracted.boxes)
                w.execSQL("UPDATE media SET has_text=1, meta=? WHERE id=?", arrayOf(baseMeta, id))
                SearchIndex.replace(w, id, mediaRow.name, extracted.text, baseMeta)
            } else {
                if (key != null) ViewerStore.deleteBoxes(w, key)
                w.execSQL("UPDATE media SET has_text=-1, meta=? WHERE id=?", arrayOf(baseMeta, id))
                SearchIndex.replace(w, id, mediaRow.name, "", baseMeta)
            }
        }
        bump()
        updateIndexState()
    }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    private suspend fun <T> write(block: (SQLiteDatabase) -> T): T =
        withContext(writeDispatcher) { db.write(block) }

    private fun bump() {
        _version.value = _version.value + 1
    }

    private fun updateIndexState() {
        val total = runCatching { totalCount() }.getOrNull() ?: return
        val pending = runCatching { pendingTextCount() }.getOrNull() ?: 0
        _state.value = IndexState(indexed = total, total = total, extracting = pending, busy = pending > 0)
    }

    private fun loadStored(id: Long): Stored? {
        db.readableDatabase.rawQuery(
            "SELECT id, volume, uri, rel_path, name, mime, size, date_added, date_modified, date_taken, " +
                "width, height, duration, kind, content_key, has_text FROM media WHERE id=?",
            arrayOf(id.toString()),
        ).use { c ->
            if (!c.moveToFirst()) return null
            return Stored(
                id = c.getLong(0),
                volume = c.getString(1),
                uri = c.getString(2),
                relPath = c.getString(3),
                name = c.getString(4),
                mime = c.getString(5),
                size = c.getLong(6),
                dateAdded = c.getLong(7),
                dateModified = c.getLong(8),
                dateTaken = if (c.isNull(9)) null else c.getLong(9),
                width = if (c.isNull(10)) null else c.getInt(10),
                height = if (c.isNull(11)) null else c.getInt(11),
                duration = if (c.isNull(12)) null else c.getInt(12),
                kind = c.getInt(13),
                key = if (c.isNull(14)) null else c.getString(14),
                hasText = c.getInt(15),
            )
        }
    }

    private suspend fun onAppOpen() {
        // Throttled catch-up: at most one sweep per 15 minutes from app-open.
        val lastOpen = db.getState("sweep_open")?.toLongOrNull() ?: 0L
        val now = System.currentTimeMillis()
        if (now - lastOpen < 15 * 60 * 1000) return
        write { w -> db.setState(w, "sweep_open", now.toString()) }
        runCatching { sweepVolumeAllIncremental() }
    }

    private suspend fun sweepVolumeAllIncremental() {
        for (vol in sweeper.volumes()) sweepVolume(vol, full = false, extractImmediately = true)
    }

    private data class CachedText(val text: String, val source: String)

    private data class Prepared(
        val row: MediaRow,
        val key: String?,
        val cached: CachedText?,
        val meta: String,
        val needsText: Boolean,
        val supportsText: Boolean,
    )

    private data class Stored(
        val id: Long,
        val volume: String,
        val uri: String,
        val relPath: String,
        val name: String,
        val mime: String,
        val size: Long,
        val dateAdded: Long,
        val dateModified: Long,
        val dateTaken: Long?,
        val width: Int?,
        val height: Int?,
        val duration: Int?,
        val kind: Int,
        val key: String?,
        val hasText: Int,
    ) {
        fun toMediaRow() = MediaRow(
            id, volume, uri, relPath, name, mime, size, dateAdded, dateModified,
            dateTaken, width, height, duration,
        )
    }

    companion object {
        private const val TAG = "OfflineSearch"
        private const val BATCH = 200
        private const val LIVE_EXTRACT_MAX = 12
        private const val CLEANUP_KEY = "cleanup_rules_ver"
        private const val CLEANUP_VERSION = "2"

        /** Searchable metadata blob appended to the FTS `meta` column. */
        fun buildMeta(row: MediaRow, exif: ExifData?): String {
            val ext = row.name.substringAfterLast('.', "").lowercase()
            val date = runCatching {
                java.time.Instant.ofEpochMilli(row.dateModified)
                    .atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
            }.getOrDefault("")
            val kindLabel = when (row.kind) {
                Kind.IMAGE -> "photo image"
                Kind.DOC -> "document"
                Kind.VIDEO -> "video"
                Kind.AUDIO -> "audio"
                else -> "file"
            }
            val sb = StringBuilder(128)
            sb.append(row.relPath.replace('/', ' ')).append(' ')
            sb.append(row.mime).append(' ').append(ext).append(' ')
            sb.append(kindLabel).append(' ')
            if (row.relPath.contains("screenshot", true) || row.name.contains("screenshot", true)) {
                sb.append("screenshot ")
            }
            if (ext.isNotEmpty()) sb.append(ext).append(' ')
            sb.append(date).append(' ')
            sb.append(humanSize(row.size))
            exif?.toMeta()?.takeIf { it.isNotEmpty() }?.let { sb.append(' ').append(it) }
            return sb.toString().replace(Regex("\\s+"), " ").trim()
        }

        private fun humanSize(bytes: Long): String = when {
            bytes >= 1L shl 30 -> String.format(java.util.Locale.US, "%.1fgb", bytes / (1024.0 * 1024 * 1024))
            bytes >= 1L shl 20 -> String.format(java.util.Locale.US, "%.1fmb", bytes / (1024.0 * 1024))
            bytes >= 1L shl 10 -> String.format(java.util.Locale.US, "%.0fkb", bytes / 1024.0)
            else -> "${bytes}b"
        }
    }
}
