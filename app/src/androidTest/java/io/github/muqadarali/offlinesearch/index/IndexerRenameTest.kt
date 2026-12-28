package io.github.muqadarali.offlinesearch.index

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.muqadarali.offlinesearch.data.Db
import io.github.muqadarali.offlinesearch.data.Kind
import io.github.muqadarali.offlinesearch.data.MediaRow
import io.github.muqadarali.offlinesearch.data.Prefs
import io.github.muqadarali.offlinesearch.data.SearchRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Drives the real [Indexer.upsertRow] path to prove the no-re-extraction invariant
 * (docs/PLAN.md §10): a rename that keeps the same content key and current cached text must
 * come back with needsText == false, and stale names must disappear from FTS immediately.
 */
@RunWith(AndroidJUnit4::class)
class IndexerRenameTest {

    private lateinit var ctx: Context
    private lateinit var db: Db
    private lateinit var indexer: Indexer
    private lateinit var repo: SearchRepo
    private lateinit var file: File

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.deleteDatabase(TEST_DB)
        db = Db(ctx, TEST_DB)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        indexer = Indexer(ctx, db, Prefs(ctx), scope)
        repo = SearchRepo(db)
        file = File(ctx.cacheDir, "ll-rename-test.bin").apply {
            writeBytes(ByteArray(20_000) { (it % 251).toByte() })
        }
    }

    @After
    fun tearDown() {
        db.close()
        ctx.deleteDatabase(TEST_DB)
        file.delete()
    }

    private fun row(id: Long, name: String) = MediaRow(
        id = id, volume = "external", uri = Uri.fromFile(file).toString(), relPath = "DCIM/Camera/",
        name = name, mime = "image/jpeg", size = file.length(), dateAdded = NOW, dateModified = NOW,
        dateTaken = null, width = 100, height = 100, duration = null,
    )

    @Test
    fun renameReusesCachedTextWithoutExtraction() = runBlocking {
        val uri = Uri.fromFile(file)
        val key = ContentKey.of(ctx, uri, file.length())!!
        // Simulate a previous OCR run that already cached the text for this content key.
        db.write { w ->
            w.execSQL(
                "INSERT INTO text_cache(key, text, source, engine_ver, bytes, created) VALUES (?,?,?,?,?,?)",
                arrayOf(key, "zug ticket berlin hauptbahnhof", "ocr", TextExtract.ENGINE_VER, file.length(), NOW),
            )
        }

        val first = row(42, "old_name.jpg")
        assertFalse("cached text must be reused, not re-extracted", indexer.upsertRow(first))
        assertEquals(1, repo.search("zug").hits.size)
        assertEquals(1, repo.search("old_name").hits.size)

        // Same MediaStore id + same bytes -> rename.
        val renamed = row(42, "new_name.jpg")
        assertFalse("rename must never re-extract", indexer.upsertRow(renamed))

        assertTrue("old name must be gone", repo.search("old_name").hits.isEmpty())
        assertEquals(1, repo.search("new_name").hits.size)
        assertEquals(1, repo.search("zug").hits.size)

        val hasText = db.readableDatabase
            .rawQuery("SELECT has_text FROM media WHERE id=42", null)
            .use { c -> if (c.moveToFirst()) c.getInt(0) else -99 }
        assertEquals(1, hasText)

        // New content (different bytes) under the same id -> key changes -> needs extraction again.
        file.writeBytes(ByteArray(20_000) { ((it + 7) % 251).toByte() })
        val edited = row(42, "new_name.jpg")
        assertTrue("edited bytes must trigger a new extraction", indexer.upsertRow(edited))
    }

    private companion object {
        const val TEST_DB = "offlinesearch_indexer_test.db"
        const val NOW = 1_744_416_000_000L
    }
}
