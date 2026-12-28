package io.github.muqadarali.offlinesearch.index

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.muqadarali.offlinesearch.data.Db
import io.github.muqadarali.offlinesearch.data.Highlight
import io.github.muqadarali.offlinesearch.data.HighlightPalette
import io.github.muqadarali.offlinesearch.data.Kind
import io.github.muqadarali.offlinesearch.data.MediaRow
import io.github.muqadarali.offlinesearch.data.normalizeName
import io.github.muqadarali.offlinesearch.data.Prefs
import io.github.muqadarali.offlinesearch.data.ViewerLogic
import io.github.muqadarali.offlinesearch.data.ViewerStore
import io.github.muqadarali.offlinesearch.ui.PdfRender
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * On-device contract for the in-app viewer: opening a result loads its full extracted text
 * (cached or on-demand), OCR boxes are persisted for highlighting, and copy/highlight helpers
 * operate on the complete text rather than just a snippet.
 */
@RunWith(AndroidJUnit4::class)
class ViewerInstrumentedTest {

    private lateinit var ctx: Context
    private lateinit var db: Db
    private lateinit var indexer: Indexer

    private companion object {
        const val TEST_DB = "offlinesearch_viewer_test.db"
        const val MIG_DB = "offlinesearch_migration_test.db"
        const val NOW = 1_700_000_000_000L
    }

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.deleteDatabase(TEST_DB)
        ctx.deleteDatabase(MIG_DB)
        db = Db(ctx, TEST_DB)
        db.writableDatabase
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        indexer = Indexer(ctx, db, Prefs(ctx), scope)
    }

    @After
    fun tearDown() {
        db.close()
        ctx.deleteDatabase(TEST_DB)
        ctx.deleteDatabase(MIG_DB)
    }

    private fun row(id: Long, file: File, mime: String) = MediaRow(
        id = id, volume = "external", uri = Uri.fromFile(file).toString(), relPath = "local/",
        name = file.name, mime = mime, size = file.length(), dateAdded = NOW, dateModified = NOW,
        dateTaken = null, width = null, height = null, duration = null,
    )

    @Test
    fun viewerLoadsFullTextAndCopyableTextForPlainFile() = runBlocking {
        val file = File(ctx.cacheDir, "ll-viewer.txt")
        val raw = "Line one: REWE receipt 42\nLine two: invoice total\nLine three: receipt again"
        file.writeText(raw)
        val r = row(1, file, "text/plain")
        assertTrue("new row still needs extraction", indexer.upsertRow(r))

        val vt = indexer.viewerText(1)
        file.delete()
        assertNotNull("viewer must extract on demand", vt)
        assertEquals("txt", vt!!.source)
        assertTrue(vt.text.contains("Line one"))
        assertTrue(vt.text.contains("Line three"))
        assertEquals(raw.replace("\n", "\n"), ViewerLogic.copyableText(vt.text))
        val tokens = ViewerLogic.tokens("receipt")
        assertEquals(2, ViewerLogic.matchCount(vt.text, tokens))
        val marked = ViewerLogic.markAll(vt.text, tokens)
        assertEquals(2, marked.count { it == Highlight.MARK_START })
        assertEquals(raw, ViewerLogic.copyableText(marked))

        // Cached path: opening again must return the same full text without re-extracting.
        val cached = indexer.viewerText(1)
        assertEquals(vt.text, cached?.text)
        assertEquals(vt.boxes, cached?.boxes)
    }

    @Test
    fun viewerStoresAndMatchesOcrBoxesForImages() = runBlocking {
        val file = File(ctx.cacheDir, "ll-viewer-ocr.png")
        val bmp = Bitmap.createBitmap(900, 320, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 64f
            isFakeBoldText = true
        }
        canvas.drawText("HELLO OFFLINESEARCH 2025", 30f, 190f, paint)
        FileOutputStream(file).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
        bmp.recycle()

        val r = row(2, file, "image/png")
        assertTrue(indexer.upsertRow(r))
        val vt = indexer.viewerText(2)
        file.delete()
        assertNotNull("viewer must OCR on demand", vt)
        assertEquals("ocr", vt!!.source)
        assertTrue("OCR boxes must be stored", vt.boxes.isNotEmpty())
        assertTrue(
            "box text must contain OCR words: ${vt.boxes.map { it.text }}",
            vt.boxes.any { it.text.uppercase().contains("HELLO") },
        )
        for (b in vt.boxes) {
            assertTrue(b.left in 0f..1f && b.right in 0f..1f)
            assertTrue(b.top in 0f..1f && b.bottom in 0f..1f)
        }
        val matches = ViewerLogic.matchBoxes(vt.boxes, ViewerLogic.tokens("hello"))
        assertTrue("search term must locate its OCR box", matches.isNotEmpty())

        // Boxes survive the DB round-trip (viewer reopens from cache).
        val stored = ViewerStore.load(db, 2)
        assertNotNull(stored)
        assertEquals(vt.boxes.size, stored!!.boxes.size)
        assertEquals(vt.boxes.first().text, stored.boxes.first().text)
    }

    @Test
    fun viewerLoadsPdfTextAndHighlightsMatches() = runBlocking {
        val file = File(ctx.cacheDir, "ll-viewer.pdf")
        runCatching { com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(ctx.applicationContext) }
        com.tom_roush.pdfbox.pdmodel.PDDocument().use { doc ->
            val page = com.tom_roush.pdfbox.pdmodel.PDPage()
            doc.addPage(page)
            com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA, 18f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("INVOICE total 42 EUR")
                cs.endText()
            }
            doc.save(file)
        }
        val r = row(3, file, "application/pdf")
        assertTrue(indexer.upsertRow(r))
        val vt = indexer.viewerText(3)
        file.delete()
        assertNotNull(vt)
        assertEquals("pdf", vt!!.source)
        assertTrue(vt.text.uppercase().contains("INVOICE"))
        val tokens = ViewerLogic.tokens("invoice")
        assertTrue(ViewerLogic.markAll(vt.text, tokens).contains(Highlight.MARK_START))
        assertEquals(1, ViewerLogic.matchCount(vt.text, tokens))
        assertTrue("PDF extraction must store line boxes", vt.boxes.isNotEmpty())
        assertEquals(1, ViewerLogic.firstMatchPage(vt.boxes, tokens))
        assertTrue(ViewerLogic.boxesForPage(vt.boxes, tokens, 1).isNotEmpty())
    }

    @Test
    fun pdfMultiPageMapsMatchToItsPage() = runBlocking {
        val file = File(ctx.cacheDir, "ll-viewer-2pages.pdf")
        runCatching { com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(ctx.applicationContext) }
        com.tom_roush.pdfbox.pdmodel.PDDocument().use { doc ->
            val texts = listOf("ALPHA page one", "ZEBRA page two")
            for (t in texts) {
                val page = com.tom_roush.pdfbox.pdmodel.PDPage()
                doc.addPage(page)
                com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA, 18f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText(t)
                    cs.endText()
                }
            }
            doc.save(file)
        }
        val r = row(5, file, "application/pdf")
        assertTrue(indexer.upsertRow(r))
        val vt = indexer.viewerText(5)
        file.delete()
        assertNotNull(vt)
        assertEquals(1, ViewerLogic.firstMatchPage(vt!!.boxes, ViewerLogic.tokens("alpha")))
        assertEquals(2, ViewerLogic.firstMatchPage(vt.boxes, ViewerLogic.tokens("zebra")))
        val page2 = ViewerLogic.boxesForPage(vt.boxes, ViewerLogic.tokens("zebra"), 2)
        assertTrue("zebra box must be on page 2", page2.isNotEmpty())
        assertTrue(page2.all { it.page == 2 })
    }

    @Test
    fun viewerRefreshesStaleEngineCacheOnOpen() = runBlocking {
        val file = File(ctx.cacheDir, "ll-stale.txt")
        file.writeText("fresh viewer receipt")
        val r = row(4, file, "text/plain")
        val key = ContentKey.of(ctx, Uri.fromFile(file), file.length())!!
        db.write { w ->
            w.execSQL(
                "INSERT INTO media(id, volume, uri, rel_path, name, name_norm, mime, size, " +
                    "date_added, date_modified, kind, content_key, meta, has_text, fav) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,1,0)",
                arrayOf(4, "external", r.uri, r.relPath, r.name, normalizeName(r.name), r.mime,
                    r.size, NOW, NOW, Kind.DOC, key, "",),
            )
            w.execSQL(
                "INSERT INTO text_cache(key, text, source, engine_ver, bytes, created) VALUES (?,?,?,?,?,?)",
                arrayOf(key, "old stale text", "txt", TextExtract.ENGINE_VER - 1, r.size, NOW),
            )
        }
        val vt = indexer.viewerText(4)
        file.delete()
        assertNotNull(vt)
        assertTrue("stale cache must be refreshed: ${vt!!.text}", vt.text.contains("fresh viewer receipt"))
        assertTrue(!vt.text.contains("old stale text"))
    }

    @Test
    fun scheduledViewerExtractReturnsImmediatelyAndRefreshesCache() = runBlocking {
        val file = File(ctx.cacheDir, "ll-scheduled.txt")
        file.writeText("scheduled viewer receipt")
        val r = row(6, file, "text/plain")
        assertTrue(indexer.upsertRow(r))
        assertTrue(indexer.scheduleViewerExtract(6))
        var vt = indexer.cachedViewerText(6, requireCurrent = true)
        val deadline = System.currentTimeMillis() + 5_000
        while (vt == null && System.currentTimeMillis() < deadline) {
            delay(50)
            vt = indexer.cachedViewerText(6, requireCurrent = true)
        }
        file.delete()
        assertNotNull("scheduled extraction must finish and cache text", vt)
        assertTrue(vt!!.text.contains("scheduled viewer receipt"))
        assertFalse("already-current cache should not schedule again", indexer.scheduleViewerExtract(6))
    }

    @Test
    fun highlightPreferencesDefaultYellowAndPersist() {
        val name = "offlinesearch_viewer_prefs_test"
        ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        val p = Prefs(ctx, name)
        assertEquals(HighlightPalette.DEFAULT, p.highlightColor)
        assertEquals(true, p.highlightColor == 0xFFFFEB3B.toInt())
        p.highlightColor = 0xFF00BCD4.toInt()
        val reloaded = Prefs(ctx, name)
        assertEquals(0xFF00BCD4.toInt(), reloaded.highlightColor)
        ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun pdfPageRendererProducesPreviewBitmap() {
        val file = File(ctx.cacheDir, "ll-render.pdf")
        runCatching { com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(ctx.applicationContext) }
        com.tom_roush.pdfbox.pdmodel.PDDocument().use { doc ->
            val page = com.tom_roush.pdfbox.pdmodel.PDPage()
            doc.addPage(page)
            com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA, 18f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("PREVIEW ME")
                cs.endText()
            }
            doc.save(file)
        }
        val rendered = PdfRender.render(ctx, Uri.fromFile(file), pageIndex = 0, targetWidth = 320)
        file.delete()
        assertNotNull("PDF preview page must render", rendered)
        assertEquals(1, rendered!!.count)
        assertTrue(rendered.bitmap.width > 0 && rendered.bitmap.height > 0)
        rendered.bitmap.recycle()
    }

    @Test
    fun schemaUpgradeFromV3AddsPageColumnWithoutDroppingBoxes() {
        val path = ctx.getDatabasePath(MIG_DB)
        path.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(path, null).use { old ->
            old.version = 3
            old.execSQL("CREATE TABLE media(id INTEGER PRIMARY KEY, uri TEXT NOT NULL UNIQUE)")
            old.execSQL("INSERT INTO media(id, uri) VALUES (1, 'keep-me')")
            old.execSQL(
                "CREATE TABLE ocr_box(key TEXT NOT NULL, idx INTEGER NOT NULL, text TEXT NOT NULL, " +
                    "left_n REAL NOT NULL, top_n REAL NOT NULL, right_n REAL NOT NULL, " +
                    "bottom_n REAL NOT NULL, PRIMARY KEY(key, idx)) WITHOUT ROWID",
            )
            old.execSQL(
                "INSERT INTO ocr_box(key, idx, text, left_n, top_n, right_n, bottom_n) VALUES (?,?,?,?,?,?,?)",
                arrayOf("k", 0, "old box", 0.1f, 0.2f, 0.3f, 0.4f),
            )
        }
        val upgraded = Db(ctx, MIG_DB)
        upgraded.readableDatabase.rawQuery("SELECT text, page FROM ocr_box WHERE key='k'", null).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("old box", c.getString(0))
            assertEquals(0, c.getInt(1))
        }
        upgraded.close()
    }

    @Test
    fun schemaUpgradeFromV2AddsOcrBoxTableWithoutDroppingMedia() {
        val path = ctx.getDatabasePath(MIG_DB)
        path.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(path, null).use { old ->
            old.version = 2
            old.execSQL("CREATE TABLE media(id INTEGER PRIMARY KEY, uri TEXT NOT NULL UNIQUE)")
            old.execSQL("INSERT INTO media(id, uri) VALUES (1, 'keep-me')")
        }
        val upgraded = Db(ctx, MIG_DB)
        upgraded.writableDatabase.use { w ->
            w.execSQL(
                "INSERT INTO ocr_box(key, idx, text, left_n, top_n, right_n, bottom_n) VALUES (?,?,?,?,?,?,?)",
                arrayOf("k", 0, "hello", 0.1f, 0.2f, 0.3f, 0.4f),
            )
            w.rawQuery("SELECT uri FROM media WHERE id=1", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("keep-me", c.getString(0))
            }
        }
        upgraded.close()
    }
}
