package io.github.muqadarali.offlinesearch.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import io.github.muqadarali.offlinesearch.index.TextExtract

/**
 * On-device tests against the real SQLite FTS5 engine (the JVM cannot run FTS5).
 * Verifies the "change -> reflect" contract of docs/PLAN.md §10 at the database level:
 * rename/metadata edits never require re-extraction; deletes remove the FTS row; text in
 * images/docs is findable and ranked above metadata matches.
 */
@RunWith(AndroidJUnit4::class)
class SearchIndexTest {

    private lateinit var ctx: Context
    private lateinit var db: Db
    private lateinit var repo: SearchRepo

    private companion object {
        const val TEST_DB = "offlinesearch_test.db"
    }

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.deleteDatabase(TEST_DB)
        db = Db(ctx, TEST_DB)
        db.writableDatabase
        repo = SearchRepo(db)
        wipe()
    }

    @After
    fun tearDown() {
        db.close()
        ctx.deleteDatabase(TEST_DB)
    }

    /** Never touches the production index: the test runs against its own database file. */
    private fun hits(raw: String): List<Hit> = repo.search(raw).hits

    private fun wipe() {
        SearchIndex.clearCache()
        db.write { w ->
            for (t in listOf("post", "lex", "media", "text_cache", "exif", "state")) {
                w.execSQL("DELETE FROM $t")
            }
        }
    }

    /** Mirrors Indexer.writePrepared: one transaction per row, media + fts together. */
    private fun put(
        id: Long,
        name: String,
        mime: String = "image/jpeg",
        kind: Int = Kind.IMAGE,
        size: Long = 1024,
        dateModified: Long = System.currentTimeMillis(),
        meta: String = "dcim camera jpeg 2025-04-12",
        key: String = "key-$id",
        text: String = "",
        hasText: Int = if (text.isNotEmpty()) 1 else 0,
    ) {
        val row = MediaRow(
            id = id, volume = "external", uri = "content://media/external/file/$id",
            relPath = "DCIM/", name = name, mime = mime, size = size,
            dateAdded = dateModified, dateModified = dateModified, dateTaken = null,
            width = 100, height = 100, duration = null,
        )
        db.write { w ->
            w.execSQL(
                "INSERT OR REPLACE INTO media(id, volume, uri, rel_path, name, name_norm, mime, size, " +
                    "date_added, date_modified, kind, content_key, meta, has_text, fav) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,0)",
                arrayOf(
                    id, row.volume, row.uri, row.relPath, row.name, normalizeName(row.name), row.mime,
                    row.size, row.dateAdded, row.dateModified, row.kind, key, meta, hasText,
                ),
            )
            if (text.isNotEmpty()) {
                w.execSQL(
                    "INSERT OR REPLACE INTO text_cache(key, text, source, engine_ver, bytes, created) " +
                        "VALUES (?,?,?,?,?,?)",
                    arrayOf(key, text, "ocr", TextExtract.ENGINE_VER, size, dateModified),
                )
            }
            // Production writer: same call Indexer uses, so the real index path is exercised.
            SearchIndex.replace(w, id, row.name, text, meta)
        }
    }

    @Test
    fun findsTextInsideImageAndHighlightsSnippet() {
        put(1, "IMG_0001.jpg", text = "REWE Markt Receipt total 42,50 EUR")
        put(2, "holiday.jpg", text = "beach sunset")

        val hits = hits("receipt")
        assertEquals(1, hits.size)
        assertEquals(1L, hits[0].id)
        assertTrue(
            "snippet must mark match: ${hits[0].textSnippet}",
            hits[0].textSnippet.contains(Highlight.MARK_START),
        )
        assertTrue(hits[0].hasText)
    }

    @Test
    fun prefixSearchWhileTyping() {
        put(1, "IMG_1.jpg", text = "Starbucks coffee receipt")
        val hits = hits("starb")
        assertEquals(1, hits.size)
        assertEquals(1L, hits[0].id)
    }

    @Test
    fun rankingPrefersNameOverOcr() {
        put(1, "receipt.jpg", text = "unrelated text")
        put(2, "IMG_0002.jpg", text = "receipt inside")
        val hits = hits("receipt")
        assertEquals(2, hits.size)
        assertEquals("name match must rank first", 1L, hits[0].id)
    }

    @Test
    fun filtersNarrowResults() {
        put(1, "IMG_1.jpg", kind = Kind.IMAGE, text = "invoice alpha", meta = "dcim camera jpeg 2025-04-12 2.0mb")
        put(2, "invoice.pdf", mime = "application/pdf", kind = Kind.DOC, text = "invoice beta", meta = "download pdf document 2025-04-12")
        put(3, "old.jpg", text = "invoice gamma", dateModified = 1600000000000L, meta = "dcim jpeg 2020-09-13")

        assertEquals(setOf(1L, 2L), hits("invoice type:image type:doc after:2025-01").map { it.id }.toSet())
        assertEquals(listOf(2L), hits("invoice ext:pdf").map { it.id })
        assertEquals(listOf(2L), hits("type:doc has:text beta").map { it.id })
        assertEquals(setOf(1L, 2L), hits("invoice after:2025-06").map { it.id }.toSet())
        assertEquals(listOf(3L), hits("invoice before:2025-06").map { it.id })
    }

    @Test
    fun renameReflectsInstantlyAndKeepsText() {
        put(1, "old_name.jpg", text = "zug ticket berlin", key = "same-key")
        assertTrue(hits("old_name").isNotEmpty())

        // Same MediaStore id, same content key, same cached text -> only name/meta change.
        put(1, "new_name.jpg", text = "zug ticket berlin", key = "same-key")

        assertTrue("old name must be gone", hits("old_name").isEmpty())
        assertEquals(1L, hits("new_name").first().id)
        assertEquals(1L, hits("zug").first().id)
    }

    @Test
    fun deleteRemovesRowFromIndex() {
        put(1, "gone.jpg", text = "unique-term-xyz")
        assertTrue(hits("unique-term-xyz").isNotEmpty())

        db.write { w ->
            SearchIndex.delete(w, 1)
            w.execSQL("DELETE FROM media WHERE id=?", arrayOf(1))
        }

        assertTrue(hits("unique-term-xyz").isEmpty())
        assertFalse(hits("gone.jpg").any { it.id == 1L })
    }

    @Test
    fun fuzzyNameFallbackFindsSeparatorVariants() {
        put(1, "My_Vacation-2025.jpg")
        val hits = hits("myvacation")
        assertEquals(1L, hits.first().id)
    }

    @Test
    fun literalGuillemetsInNameAndTextArePreserved() {
        put(1, "«draft».txt", mime = "text/plain", kind = Kind.DOC, text = "quoted «text» inside")
        val byName = hits("draft").first()
        assertEquals("«draft».txt", byName.name)
        val byText = hits("text").first()
        assertTrue("literal guillemets must survive: ${byText.textSnippet}", byText.textSnippet.contains("«"))
        assertTrue(byText.textSnippet.contains("»"))
    }

    @Test
    fun emptyQueryListsRecentFirst() {
        val now = System.currentTimeMillis()
        put(1, "older.jpg", dateModified = now - 10_000)
        put(2, "newer.jpg", dateModified = now)
        val hits = hits("")
        assertEquals(2, hits.size)
        assertEquals(2L, hits[0].id)
    }

    @Test
    fun hostileQueryDoesNotThrowOrInject() {
        put(1, "a.jpg", text = "plain text")
        val weird = listOf("a OR b", "\"quoted\"", "col:val", "(", "*", "NEAR(a b)", "a: b", "-x", "\\")
        for (q in weird) {
            val hits = hits(q)
            assertTrue("query should be safe: $q", hits.all { it.id == 1L })
        }
    }

    @Test
    fun pdfAndTxtTextIsSearchable() {
        put(1, "statement.pdf", mime = "application/pdf", kind = Kind.DOC, text = "Kontoauszug März Kontostand 1200 EUR")
        put(2, "notes.txt", mime = "text/plain", kind = Kind.DOC, text = "todo: renew passport")
        assertEquals(1L, hits("Kontoauszug").first().id)
        assertEquals(2L, hits("passport").first().id)
    }
}
