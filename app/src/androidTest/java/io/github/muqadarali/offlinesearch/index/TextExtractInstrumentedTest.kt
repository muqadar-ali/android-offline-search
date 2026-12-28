package io.github.muqadarali.offlinesearch.index

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.muqadarali.offlinesearch.data.Kind
import io.github.muqadarali.offlinesearch.data.MediaRow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * Proves the three text pipelines actually run on-device, fully offline:
 * ML Kit bundled OCR on a generated PNG, PdfBox on a generated PDF, and plain text.
 * Runs against app-private cache files: no MediaStore rows and no production DB are touched.
 */
@RunWith(AndroidJUnit4::class)
class TextExtractInstrumentedTest {

    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
    }

    private fun row(file: File, mime: String): MediaRow = MediaRow(
        id = 1, volume = "external", uri = Uri.fromFile(file).toString(), relPath = "local/",
        name = file.name, mime = mime, size = file.length(), dateAdded = 0, dateModified = 0,
        dateTaken = null, width = null, height = null, duration = null,
    )

    @Test
    fun ocrReadsTextFromGeneratedImage() = runBlocking {
        val file = File(ctx.cacheDir, "ll-ocr-test.png")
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

        val r = row(file, "image/png")
        assertTrue("image must be supported", TextExtract.supports(r))
        val extracted = TextExtract.extract(ctx, r)
        file.delete()

        assertNotNull("OCR returned nothing", extracted)
        assertEquals("ocr", extracted!!.source)
        val upper = extracted.text.uppercase()
        assertTrue("expected HELLO in: ${extracted.text}", upper.contains("HELLO"))
        assertTrue("expected OFFLINESEARCH in: ${extracted.text}", upper.replace(" ", "").contains("OFFLINESEARCH"))
        assertTrue("OCR must return line boxes for viewer highlighting", extracted.boxes.isNotEmpty())
        assertTrue(
            "box text must include the drawn words",
            extracted.boxes.any { it.text.uppercase().contains("HELLO") },
        )
        assertTrue(
            "boxes must be normalized",
            extracted.boxes.all { b ->
                b.left in 0f..1f && b.right in 0f..1f && b.top in 0f..1f && b.bottom in 0f..1f
            },
        )
    }

    @Test
    fun pdfTextLayerIsExtracted() = runBlocking {
        val file = File(ctx.cacheDir, "ll-pdf-test.pdf")
        runCatching { PDFBoxResourceLoaderShim.init(ctx) }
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

        val r = row(file, "application/pdf")
        assertTrue(TextExtract.supports(r))
        val extracted = TextExtract.extract(ctx, r)
        file.delete()

        assertNotNull("PDF text extraction returned nothing", extracted)
        assertEquals("pdf", extracted!!.source)
        assertTrue("expected INVOICE in: ${extracted.text}", extracted.text.uppercase().contains("INVOICE"))
        assertTrue(extracted.text.contains("42"))
        assertTrue("PDF must expose line boxes for page highlighting", extracted.boxes.isNotEmpty())
        assertTrue(extracted.boxes.all { it.page == 1 })
    }

    @Test
    fun plainTextFileIsExtracted() = runBlocking {
        val file = File(ctx.cacheDir, "ll-txt-test.txt")
        file.writeText("Todo: renew passport before April\nGirokonto 1200 EUR")
        val r = row(file, "text/plain")
        assertTrue(TextExtract.supports(r))
        val extracted = TextExtract.extract(ctx, r)
        file.delete()

        assertNotNull(extracted)
        assertEquals("txt", extracted!!.source)
        assertTrue(extracted.text.contains("passport"))
        assertTrue(extracted.text.contains("1200"))
        assertEquals(Kind.DOC, r.kind)
    }

    @Test
    fun unsupportedTypesAreSkippedWithoutWork() {
        val f = File(ctx.cacheDir, "ll-skip.bin").apply { writeBytes(ByteArray(1024)) }
        assertTrue(!TextExtract.supports(row(f, "application/zip")))
        assertTrue(!TextExtract.supports(row(File(ctx.cacheDir, "tiny.png"), "image/png")))
        f.delete()
    }

    /** PDFBox needs its bundled resources initialised once per process. */
    private object PDFBoxResourceLoaderShim {
        fun init(ctx: Context) {
            com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(ctx.applicationContext)
        }
    }
}
