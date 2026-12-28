package io.github.muqadarali.offlinesearch.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Single SQLite handle for the whole app. WAL + synchronous=NORMAL keeps writes cheap
 * (battery) while still durable against process death; fsync happens on checkpoint.
 *
 * Invariants (see AGENTS.md):
 *  - every write goes through [write] (one transaction per unit of work)
 *  - `search_fts.rowid == media.id`
 */
class Db(context: Context, name: String = NAME) : SQLiteOpenHelper(context.applicationContext, name, null, VERSION) {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        // PRAGMAs return a result row; on API 37 execSQL() rejects statements that return rows,
        // so run them through rawQuery and discard the cursor.
        pragma(db, "PRAGMA synchronous=NORMAL")
        pragma(db, "PRAGMA cache_size=-8000")
        pragma(db, "PRAGMA journal_size_limit=4194304")
        pragma(db, "PRAGMA temp_store=MEMORY")
    }

    private fun pragma(db: SQLiteDatabase, sql: String) {
        db.rawQuery(sql, null).use { it.moveToFirst() }
    }

    override fun onCreate(db: SQLiteDatabase) = createSchema(db)

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v2 replaced the FTS5 index (not available in Android 17 system SQLite) with the plain
        // `lex`/`post` inverted index. v2 was the first released schema, so only the
        // unreleased v1 rebuilds; v2 -> v3 adds the viewer's OCR boxes without touching data.
        if (oldVersion < 2) {
            createSchema(db, drop = true)
            return
        }
        if (oldVersion < 3) {
            createOcrBoxTable(db)
        } else if (oldVersion < 4) {
            db.execSQL("ALTER TABLE ocr_box ADD COLUMN page INTEGER NOT NULL DEFAULT 0")
        }
    }

    private fun createSchema(db: SQLiteDatabase, drop: Boolean = false) {
        if (drop) {
            db.execSQL("DROP TABLE IF EXISTS search_fts")
            db.execSQL("DROP TABLE IF EXISTS post")
            db.execSQL("DROP TABLE IF EXISTS lex")
            db.execSQL("DROP TABLE IF EXISTS media")
            db.execSQL("DROP TABLE IF EXISTS text_cache")
            db.execSQL("DROP TABLE IF EXISTS exif")
            db.execSQL("DROP TABLE IF EXISTS state")
        }
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS media(
              id            INTEGER PRIMARY KEY,
              volume        TEXT NOT NULL,
              uri           TEXT NOT NULL UNIQUE,
              rel_path      TEXT NOT NULL DEFAULT '',
              name          TEXT NOT NULL,
              name_norm     TEXT NOT NULL DEFAULT '',
              mime          TEXT NOT NULL DEFAULT '',
              size          INTEGER NOT NULL DEFAULT 0,
              date_added    INTEGER NOT NULL DEFAULT 0,
              date_modified INTEGER NOT NULL DEFAULT 0,
              date_taken    INTEGER,
              width         INTEGER,
              height        INTEGER,
              duration      INTEGER,
              kind          INTEGER NOT NULL DEFAULT 4,
              content_key   TEXT,
              meta          TEXT NOT NULL DEFAULT '',
              has_text      INTEGER NOT NULL DEFAULT 0,
              fav           INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_name_norm ON media(name_norm)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_date ON media(date_modified DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_kind_date ON media(kind, date_modified DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_key ON media(content_key)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_pending ON media(has_text, kind, date_modified DESC)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS text_cache(
              key        TEXT PRIMARY KEY,
              text       TEXT NOT NULL,
              source     TEXT NOT NULL,
              engine_ver INTEGER NOT NULL,
              bytes      INTEGER NOT NULL DEFAULT 0,
              created    INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS exif(
              media_id INTEGER PRIMARY KEY,
              make TEXT, model TEXT, lens TEXT,
              f_number REAL, exposure REAL, iso INTEGER, focal REAL,
              taken INTEGER, lat REAL, lon REAL, orient INTEGER
            )
            """.trimIndent()
        )
        // Inverted index in plain tables: works on every SQLite build (Android 17 ships
        // without FTS5). `lex` = unique terms, `post` = (term, column, media) postings.
        // Column ids: 0 = name, 1 = extracted text (OCR/PDF/TXT), 2 = metadata blob.
        db.execSQL("CREATE TABLE IF NOT EXISTS lex(id INTEGER PRIMARY KEY, term TEXT NOT NULL UNIQUE)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS post(
              term_id  INTEGER NOT NULL,
              col      INTEGER NOT NULL,
              media_id INTEGER NOT NULL,
              PRIMARY KEY(term_id, col, media_id)
            ) WITHOUT ROWID
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_post_media ON post(media_id)")
        db.execSQL("CREATE TABLE IF NOT EXISTS state(k TEXT PRIMARY KEY, v TEXT NOT NULL)")
        createOcrBoxTable(db)
    }

    private fun createOcrBoxTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ocr_box(
              key      TEXT NOT NULL,
              idx      INTEGER NOT NULL,
              text     TEXT NOT NULL,
              left_n   REAL NOT NULL,
              top_n    REAL NOT NULL,
              right_n  REAL NOT NULL,
              bottom_n REAL NOT NULL,
              page     INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(key, idx)
            ) WITHOUT ROWID
            """.trimIndent()
        )
    }

    /** One write transaction. Never nest: the caller owns the unit of work. */
    fun <T> write(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val r = block(db)
            db.setTransactionSuccessful()
            return r
        } finally {
            db.endTransaction()
        }
    }

    fun getState(key: String): String? =
        readableDatabase.rawQuery("SELECT v FROM state WHERE k=?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    fun setState(db: SQLiteDatabase, key: String, value: String) {
        db.execSQL("INSERT INTO state(k,v) VALUES(?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v", arrayOf(key, value))
    }

    companion object {
        const val NAME = "offlinesearch.db"
        const val VERSION = 4
    }
}
