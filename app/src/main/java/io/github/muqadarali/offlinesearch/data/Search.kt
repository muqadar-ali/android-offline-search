package io.github.muqadarali.offlinesearch.data

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.util.Log
import java.time.LocalDate
import java.time.ZoneOffset

/** Query parsed from the search box: free-text terms + structured filters. */
data class ParsedQuery(
    val terms: List<String> = emptyList(),
    val kinds: Set<Int> = emptySet(),
    val ext: String? = null,
    val after: Long? = null,
    val before: Long? = null,
    val path: String? = null,
    val favOnly: Boolean = false,
    val hasText: Boolean = false,
    val minSize: Long? = null,
    val maxSize: Long? = null,
) {
    val isEmpty: Boolean
        get() = terms.isEmpty() && kinds.isEmpty() && ext == null && after == null && before == null &&
            path == null && !favOnly && !hasText && minSize == null && maxSize == null
}

/** Pure parsing logic; no Android imports so it is unit-testable on the JVM. */
object QueryParser {

    private val SIZE_RE = Regex("""^size:(>|<)(\d+(?:\.\d+)?)(kb|mb|gb|b)?$""")

    fun parse(raw: String): ParsedQuery {
        val terms = ArrayList<String>()
        val kinds = LinkedHashSet<Int>()
        var ext: String? = null
        var after: Long? = null
        var before: Long? = null
        var path: String? = null
        var favOnly = false
        var hasText = false
        var minSize: Long? = null
        var maxSize: Long? = null

        for (tok in raw.trim().split(Regex("\\s+"))) {
            if (tok.isEmpty()) continue
            val colon = tok.indexOf(':')
            val key = if (colon > 0) tok.substring(0, colon).lowercase() else ""
            val value = if (colon > 0) tok.substring(colon + 1) else ""
            // Recognised filter -> consumed; unknown keys ("time:10", "http://x") stay search terms.
            var consumed = false
            when (key) {
                "type" -> when (value.lowercase()) {
                    "image", "photo", "photos", "img" -> { kinds += Kind.IMAGE; consumed = true }
                    "doc", "document", "pdf", "txt" -> { kinds += Kind.DOC; consumed = true }
                    "video" -> { kinds += Kind.VIDEO; consumed = true }
                    "audio" -> { kinds += Kind.AUDIO; consumed = true }
                }
                "is" -> when (value.lowercase()) {
                    "fav", "favorite", "starred" -> { favOnly = true; consumed = true }
                    "text" -> { hasText = true; consumed = true }
                }
                "has" -> if (value.lowercase() == "text") { hasText = true; consumed = true }
                "ext" -> if (value.isNotEmpty()) { ext = value.lowercase().removePrefix("."); consumed = true }
                "path" -> if (value.isNotEmpty()) { path = value; consumed = true }
                "after" -> {
                    val d = parseDate(value)
                    if (d != null) { after = d; consumed = true }
                }
                "before" -> {
                    val d = parseDate(value)
                    if (d != null) { before = d; consumed = true }
                }
                "size" -> {
                    val m = SIZE_RE.matchEntire(tok.lowercase())
                    val n = if (m != null) {
                        parseSize("${m.groupValues[2]}${m.groupValues[3].ifEmpty { "b" }}")
                    } else null
                    if (m != null && n != null) {
                        if (m.groupValues[1] == ">") minSize = n else maxSize = n
                        consumed = true
                    }
                }
            }
            if (!consumed) terms += tok
        }
        return ParsedQuery(terms, kinds, ext, after, before, path, favOnly, hasText, minSize, maxSize)
    }

    /** `2025` | `2025-04` | `2025-04-12` → epoch millis (UTC start of range). */
    internal fun parseDate(s: String): Long? {
        return try {
            when {
                Regex("""^\d{4}$""").matches(s) ->
                    LocalDate.of(s.toInt(), 1, 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
                Regex("""^\d{4}-\d{2}$""").matches(s) -> {
                    val (y, m) = s.split("-").map { it.toInt() }
                    LocalDate.of(y, m, 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
                }
                Regex("""^\d{4}-\d{2}-\d{2}$""").matches(s) -> {
                    val (y, m, d) = s.split("-").map { it.toInt() }
                    LocalDate.of(y, m, d).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseSize(s: String): Long? {
        val m = Regex("""^(\d+(?:\.\d+)?)(kb|mb|gb|b)$""").matchEntire(s) ?: return null
        val v = m.groupValues[1].toDouble()
        val mult = when (m.groupValues[2]) {
            "kb" -> 1024.0
            "mb" -> 1024.0 * 1024
            "gb" -> 1024.0 * 1024 * 1024
            else -> 1.0
        }
        return (v * mult).toLong()
    }
}

/**
 * Search result. [error] is non-null only when the database itself failed — the UI shows it
 * instead of pretending there were no matches.
 */
data class SearchOutcome(val hits: List<Hit>, val error: String? = null)

/**
 * Read-side repository over our own inverted index (`lex` + `post`).
 *
 * No SQLite FTS module is used: Android 17's system SQLite has no FTS5, so the index is plain
 * tables that work on every SQLite build. Ranking: every query token must match at least one
 * column; name hits weigh 3.0, text 1.0, metadata 1.5, plus small recency/favourite bonuses.
 */
class SearchRepo(private val db: Db) {

    fun search(raw: String, limit: Int = 200): SearchOutcome {
        val q = QueryParser.parse(raw)
        val tokens = q.terms.flatMap { Tokenizer.queryTokens(it) }.distinct()
        return try {
            if (tokens.isEmpty()) {
                if (q.terms.isEmpty()) SearchOutcome(list(q, limit))
                else SearchOutcome(fuzzyName(q, limit).ifEmpty { list(q, limit) })
            } else {
                val hits = searchIndex(q, tokens, limit)
                if (hits.isNotEmpty()) SearchOutcome(hits) else SearchOutcome(fuzzyName(q, limit))
            }
        } catch (e: SQLiteException) {
            Log.e(TAG, "search failed: ${e.javaClass.simpleName}", e)
            SearchOutcome(emptyList(), "Search failed — database error. Try again.")
        }
    }

    // ---------------------------------------------------------------------------------------
    // Index search
    // ---------------------------------------------------------------------------------------

    private fun searchIndex(q: ParsedQuery, tokens: List<String>, limit: Int): List<Hit> {
        // For each token: mediaId -> IntArray(3) of per-column matched-term counts.
        var acc: HashMap<Long, IntArray>? = null
        for (t in tokens) {
            val cur = postings(t)
            if (cur.isEmpty()) return emptyList()
            val prev = acc
            acc = if (prev == null) {
                cur
            } else {
                val next = HashMap<Long, IntArray>(minOf(prev.size, cur.size) * 2)
                for ((id, counts) in prev) {
                    val other = cur[id] ?: continue
                    next[id] = intArrayOf(counts[0] + other[0], counts[1] + other[1], counts[2] + other[2])
                }
                next
            }
            if (acc.isEmpty()) return emptyList()
        }
        val matched = acc ?: return emptyList()
        if (matched.isEmpty()) return emptyList()

        // Candidate cap: a broad prefix ("word1") can match tens of thousands of docs. Rank by
        // term score first, hydrate only the top slice from SQLite, then apply recency/fav
        // bonuses and build snippets for the final page only.
        val candidates = matched.entries
            .sortedByDescending { termScore(it.value) }
            .take(CANDIDATES)
            .map { it.key }

        val rows = readMedia(q, candidates)
        val recent = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
        val scored = ArrayList<Hit>(rows.size)
        for (hit in rows) {
            val c = matched[hit.id] ?: continue
            var score = termScore(c)
            if (hit.dateModified > recent) score += 0.15
            if (hit.fav) score += 0.05
            scored += hit.copy(score = score)
        }

        val top = scored
            .sortedWith(compareByDescending<Hit> { it.score }.thenByDescending { it.dateModified })
            .take(limit)
        return attachSnippets(top, tokens)
    }

    private fun termScore(counts: IntArray): Double =
        counts[0] * W_NAME + counts[1] * W_TEXT + counts[2] * W_META

    /** All (media, column) pairs whose lexicon term starts with [token]. */
    private fun postings(token: String): HashMap<Long, IntArray> {
        val out = HashMap<Long, IntArray>()
        val sql = """
            SELECT p.media_id, p.col FROM lex l JOIN post p ON p.term_id = l.id
            WHERE l.term >= ? AND l.term < ?
            LIMIT $MAX_POSTINGS
        """.trimIndent()
        db.readableDatabase.rawQuery(sql, arrayOf(token, Tokenizer.prefixUpper(token))).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val col = c.getInt(1).coerceIn(0, 2)
                val counts = out.getOrPut(id) { IntArray(3) }
                counts[col] += 1
            }
        }
        return out
    }

    private fun attachSnippets(hits: List<Hit>, tokens: List<String>): List<Hit> {
        if (hits.isEmpty()) return emptyList()
        val byId = HashMap<Long, Hit>(hits.size)
        hits.forEach { byId[it.id] = it }
        val texts = HashMap<Long, String>()
        for (chunk in hits.map { it.id }.chunked(400)) {
            val marks = chunk.joinToString(",") { "?" }
            val args = chunk.map { it.toString() }.toTypedArray()
            db.readableDatabase.rawQuery(
                "SELECT m.id, t.text FROM media m JOIN text_cache t ON t.key = m.content_key " +
                    "WHERE m.id IN ($marks)",
                args,
            ).use { c ->
                while (c.moveToNext()) texts[c.getLong(0)] = c.getString(1)
            }
        }
        return hits.map { h ->
            val text = texts[h.id].orEmpty()
            val name = Highlight.mark(h.name, tokens)
            val textSnip = if (text.isNotEmpty()) Highlight.snippet(text, tokens, 160) else ""
            val metaSnip = Highlight.snippet(h.meta ?: "", tokens, 100)
            h.copy(nameSnippet = name, textSnippet = textSnip, metaSnippet = metaSnip)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Listing + filters
    // ---------------------------------------------------------------------------------------

    private fun list(q: ParsedQuery, limit: Int): List<Hit> {
        val args = ArrayList<String>()
        val where = StringBuilder("WHERE 1=1")
        appendFilters(q, where, args)
        val sql = """
            SELECT $MEDIA_COLS FROM media m
            $where
            ORDER BY m.date_modified DESC
            LIMIT $limit
        """.trimIndent()
        return db.readableDatabase.rawQuery(sql, args.toTypedArray()).use { c -> c.mapToHits() }
    }

    private fun readMedia(q: ParsedQuery, ids: List<Long>): List<Hit> {
        val out = ArrayList<Hit>()
        for (chunk in ids.chunked(400)) {
            val args = ArrayList<String>()
            val where = StringBuilder("WHERE m.id IN (${chunk.joinToString(",") { "?" }})")
            chunk.forEach { args += it.toString() }
            appendFilters(q, where, args)
            val sql = "SELECT $MEDIA_COLS FROM media m $where"
            db.readableDatabase.rawQuery(sql, args.toTypedArray()).use { c -> out += c.mapToHits() }
        }
        return out
    }

    private fun fuzzyName(q: ParsedQuery, limit: Int): List<Hit> {
        val needle = normalizeName(q.terms.joinToString(""))
        if (needle.length < 2) return emptyList()
        val args = ArrayList<String>()
        val where = StringBuilder("WHERE m.name_norm LIKE ?")
        args += "%$needle%"
        appendFilters(q, where, args)
        val sql = """
            SELECT $MEDIA_COLS FROM media m
            $where
            ORDER BY m.date_modified DESC
            LIMIT $limit
        """.trimIndent()
        return db.readableDatabase.rawQuery(sql, args.toTypedArray()).use { c ->
            c.mapToHits().map { it.copy(nameSnippet = it.name) }
        }
    }

    private fun appendFilters(q: ParsedQuery, where: StringBuilder, args: MutableList<String>) {
        if (q.kinds.isNotEmpty()) {
            where.append(" AND m.kind IN (").append(q.kinds.joinToString(",") { "CAST(? AS INTEGER)" }).append(")")
            q.kinds.forEach { args += it.toString() }
        }
        q.ext?.let {
            where.append(" AND m.name LIKE ?")
            args += "%.$it"
        }
        q.path?.let {
            where.append(" AND m.rel_path LIKE ?")
            args += "%$it%"
        }
        q.after?.let {
            where.append(" AND COALESCE(m.date_taken, m.date_modified) >= CAST(? AS INTEGER)")
            args += it.toString()
        }
        q.before?.let {
            where.append(" AND COALESCE(m.date_taken, m.date_modified) < CAST(? AS INTEGER)")
            args += it.toString()
        }
        if (q.favOnly) where.append(" AND m.fav = 1")
        if (q.hasText) where.append(" AND m.has_text = 1")
        q.minSize?.let {
            where.append(" AND m.size >= CAST(? AS INTEGER)")
            args += it.toString()
        }
        q.maxSize?.let {
            where.append(" AND m.size < CAST(? AS INTEGER)")
            args += it.toString()
        }
    }

    private fun android.database.Cursor.mapToHits(): List<Hit> {
        val out = ArrayList<Hit>(count)
        val idxId = getColumnIndexOrThrow("id")
        val idxUri = getColumnIndexOrThrow("uri")
        val idxName = getColumnIndexOrThrow("name")
        val idxPath = getColumnIndexOrThrow("rel_path")
        val idxMime = getColumnIndexOrThrow("mime")
        val idxKind = getColumnIndexOrThrow("kind")
        val idxSize = getColumnIndexOrThrow("size")
        val idxMod = getColumnIndexOrThrow("date_modified")
        val idxW = getColumnIndexOrThrow("width")
        val idxH = getColumnIndexOrThrow("height")
        val idxAdded = getColumnIndexOrThrow("date_added")
        val idxHasText = getColumnIndexOrThrow("has_text")
        val idxMeta = getColumnIndexOrThrow("meta")
        val idxFav = getColumnIndexOrThrow("fav")
        while (moveToNext()) {
            val name = getString(idxName)
            out += Hit(
                id = getLong(idxId),
                uri = getString(idxUri),
                name = name,
                relPath = getString(idxPath),
                mime = getString(idxMime),
                kind = getInt(idxKind),
                size = getLong(idxSize),
                dateModified = getLong(idxMod),
                width = if (isNull(idxW)) null else getInt(idxW),
                height = if (isNull(idxH)) null else getInt(idxH),
                createdAt = getLong(idxAdded),
                hasText = getInt(idxHasText) == 1,
                nameSnippet = name,
                textSnippet = "",
                metaSnippet = "",
                score = 0.0,
                meta = getString(idxMeta) ?: "",
                fav = getInt(idxFav) == 1,
            )
        }
        return out
    }

    companion object {
        private const val TAG = "OfflineSearch"
        private const val W_NAME = 3.0
        private const val W_TEXT = 1.0
        private const val W_META = 1.5
        private const val MAX_POSTINGS = 6_000
        private const val CANDIDATES = 500

        private const val MEDIA_COLS =
            "m.id, m.uri, m.name, m.rel_path, m.mime, m.kind, m.size, m.date_modified, " +
                "m.width, m.height, m.date_added, m.has_text, m.meta, m.fav"
    }
}

/**
 * Write side of the inverted index. Every call runs inside the caller's transaction
 * (see `Db.write`); postings are replaced wholesale per media row.
 */
object SearchIndex {

    fun replace(w: SQLiteDatabase, mediaId: Long, name: String, text: String, meta: String) {
        w.execSQL("DELETE FROM post WHERE media_id = ?", arrayOf(mediaId))
        insertColumn(w, mediaId, 0, name)
        if (text.isNotEmpty()) insertColumn(w, mediaId, 1, text)
        if (meta.isNotEmpty()) insertColumn(w, mediaId, 2, meta)
    }

    fun delete(w: SQLiteDatabase, mediaId: Long) {
        w.execSQL("DELETE FROM post WHERE media_id = ?", arrayOf(mediaId))
    }

    /** Test hook / after schema rebuild: forget cached term ids. */
    fun clearCache() {
        lexCache.clear()
    }

    /** Housekeeping: drop lexicon entries that no longer have postings. */
    fun pruneLexicon(w: SQLiteDatabase) {
        w.execSQL("DELETE FROM lex WHERE id NOT IN (SELECT DISTINCT term_id FROM post)")
        lexCache.clear()
    }

    // Single-writer thread only (Indexer), so a plain map is safe. Avoids one SELECT per token
    // during bulk indexing, which otherwise dominates seeding time.
    private val lexCache = HashMap<String, Long>(4096)
    private const val LEX_CACHE_MAX = 60_000

    private fun insertColumn(w: SQLiteDatabase, mediaId: Long, col: Int, text: String) {
        for (term in Tokenizer.tokenize(text)) {
            val termId = lexId(w, term)
            w.execSQL(
                "INSERT OR IGNORE INTO post(term_id, col, media_id) VALUES (?,?,?)",
                arrayOf(termId, col, mediaId),
            )
        }
    }

    private fun lexId(w: SQLiteDatabase, term: String): Long {
        lexCache[term]?.let { return it }
        val id = w.rawQuery("SELECT id FROM lex WHERE term = ?", arrayOf(term)).use { c ->
            if (c.moveToFirst()) c.getLong(0) else -1L
        }.let { found ->
            if (found >= 0) found else {
                w.execSQL("INSERT INTO lex(term) VALUES (?)", arrayOf(term))
                android.database.DatabaseUtils.longForQuery(w, "SELECT last_insert_rowid()", null)
            }
        }
        if (lexCache.size >= LEX_CACHE_MAX) lexCache.clear()
        lexCache[term] = id
        return id
    }
}
