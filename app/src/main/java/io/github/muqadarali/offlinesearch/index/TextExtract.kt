package io.github.muqadarali.offlinesearch.index

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import io.github.muqadarali.offlinesearch.data.Kind
import io.github.muqadarali.offlinesearch.data.MediaRow
import io.github.muqadarali.offlinesearch.data.OcrBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.InputStream
import kotlin.coroutines.resume

/** Result of a text extraction: source, text and OCR line boxes (normalized 0..1). */
data class Extracted(
    val source: String,
    val text: String,
    val boxes: List<OcrBox> = emptyList(),
)

/** EXIF fields we index; null fields simply do not contribute to the `meta` column. */
data class ExifData(
    val make: String? = null,
    val model: String? = null,
    val lens: String? = null,
    val fNumber: String? = null,
    val exposure: String? = null,
    val iso: String? = null,
    val focal: String? = null,
    val taken: Long? = null,
) {
    fun toMeta(): String = listOfNotNull(make, model, lens, fNumber, exposure, iso, focal)
        .joinToString(" ").replace(Regex("\\s+"), " ").trim()
}

/**
 * All text extraction lives here. Sequential by construction (caller holds a Mutex):
 * one decode/parse at a time keeps memory <100MB and the phone cool.
 */
object TextExtract {

    /** Bump to re-run extraction on old rows (cache keys become stale, see Indexer). */
    const val ENGINE_VER = 3
    const val MAX_CHARS = 32_000
    private const val MAX_TEXT_FILE = 512 * 1024
    private const val MAX_PDF_BYTES = 50L * 1024 * 1024
    private const val OCR_LONG_EDGE = 1600
    private const val MIN_IMAGE_BYTES = 8L * 1024
    private const val MAX_IMAGE_BYTES = 50L * 1024 * 1024
    private const val MAX_BOXES = 4_000

    private val recognizer: TextRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    /** true when this row has a text pipeline (image OCR, PDF text, plain text). */
    fun supports(row: MediaRow): Boolean = when (row.kind) {
        Kind.IMAGE -> row.mime.startsWith("image/") &&
            row.mime !in UNSUPPORTED_IMAGE_MIMES &&
            row.size in MIN_IMAGE_BYTES..MAX_IMAGE_BYTES
        Kind.DOC -> isPdf(row) || isPlainText(row)
        else -> false
    }

    private val UNSUPPORTED_IMAGE_MIMES = setOf(
        "image/svg+xml", "image/heif-sequence", "image/x-adobe-dng", "image/tiff",
    )

    fun isPdf(row: MediaRow): Boolean =
        row.mime == "application/pdf" || row.name.lowercase().endsWith(".pdf") && row.size <= MAX_PDF_BYTES

    fun isPlainText(row: MediaRow): Boolean {
        val n = row.name.lowercase()
        val ext = if (n.contains('.')) n.substringAfterLast('.') else ""
        if (ext.isNotEmpty()) return ".$ext" in TEXT_EXTS
        // Extensionless notes such as README are plain text only when MediaStore says so.
        return row.mime == "text/plain" || row.mime == "text/markdown"
    }

    private val TEXT_EXTS = setOf(".txt", ".md", ".csv", ".log", ".json", ".xml", ".html", ".htm")

    suspend fun extract(ctx: Context, row: MediaRow): Extracted? = withContext(Dispatchers.Default) {
        runCatching {
            when {
                row.kind == Kind.IMAGE -> ocr(ctx, row)
                isPdf(row) -> pdf(ctx, row)
                isPlainText(row) -> plain(ctx, row)
                else -> null
            }
        }.getOrNull()?.takeIf { it.text.isNotBlank() }
    }

    suspend fun readExif(ctx: Context, uri: Uri): ExifData? = withContext(Dispatchers.IO) {
        runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { s ->
                val e = ExifInterface(s)
                ExifData(
                    make = e.getAttribute("Make")?.trim(),
                    model = e.getAttribute("Model")?.trim(),
                    lens = e.getAttribute("LensModel")?.trim(),
                    fNumber = e.getAttribute("FNumber")?.let { f ->
                        parseRatio(f)?.let { "f/${trimNum(it)}" }
                    },
                    exposure = e.getAttribute("ExposureTime")?.let { x ->
                        parseRatio(x)?.let { r ->
                            if (r > 0.0 && r < 1.0) "1/${(1.0 / r).toInt()}s" else "${trimNum(r)}s"
                        }
                    },
                    iso = e.getAttribute("ISOSpeedRatings")?.let { "iso$it" },
                    focal = e.getAttribute("FocalLength")?.let { f ->
                        parseRatio(f)?.let { "${trimNum(it)}mm" }
                    },
                    taken = e.getAttribute("DateTimeOriginal")?.let { parseExifDate(it) },
                )
            }
        }.getOrNull()
    }

    // --- plain text -------------------------------------------------------------------------

    private fun plain(ctx: Context, row: MediaRow): Extracted? {
        val bytes = ctx.contentResolver.openInputStream(Uri.parse(row.uri))?.use { input ->
            readUpTo(input, MAX_TEXT_FILE)
        } ?: return null
        return Extracted("txt", clean(decodeText(bytes)))
    }

    private fun decodeText(b: ByteArray): String = when {
        b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> String(b, 2, b.size - 2, Charsets.UTF_16BE)
        b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> String(b, 2, b.size - 2, Charsets.UTF_16LE)
        b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte() ->
            String(b, 3, b.size - 3, Charsets.UTF_8)
        else -> String(b, Charsets.UTF_8)
    }

    // --- pdf --------------------------------------------------------------------------------

    private fun pdf(ctx: Context, row: MediaRow): Extracted? {
        if (row.size > MAX_PDF_BYTES) return null
        runCatching { PDFBoxResourceLoader.init(ctx.applicationContext) }
        ctx.contentResolver.openInputStream(Uri.parse(row.uri))?.use { input ->
            PDDocument.load(input).use { doc ->
                val pages = minOf(doc.numberOfPages, 60)
                val allText = StringBuilder()
                val boxes = ArrayList<OcrBox>()
                for (pageNo in 1..pages) {
                    val stripper = PositionedTextStripper(pageNo)
                    stripper.startPage = pageNo
                    stripper.endPage = pageNo
                    stripper.sortByPosition = false
                    val pageText = stripper.getText(doc) ?: ""
                    if (pageText.isNotBlank()) {
                        if (allText.isNotEmpty()) allText.append('\n')
                        allText.append(pageText)
                    }
                    for (box in stripper.boxes) {
                        if (boxes.size >= MAX_BOXES) break
                        boxes += box
                    }
                    if (allText.length > MAX_CHARS * 2 || boxes.size >= MAX_BOXES) break
                }
                return Extracted("pdf", clean(allText.toString()), boxes)
            }
        }
        return null
    }

    /** Captures per-line normalized boxes while PDFTextStripper emits the text layer. */
    private class PositionedTextStripper(private val pageNo: Int) : PDFTextStripper() {
        val boxes = ArrayList<OcrBox>()

        override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
            super.writeString(text, textPositions)
            val line = text?.trim().orEmpty()
            if (line.isEmpty() || textPositions.isNullOrEmpty()) return
            val pw = textPositions.first().pageWidth
            val ph = textPositions.first().pageHeight
            if (pw <= 0f || ph <= 0f) return
            val minX = textPositions.minOf { it.xDirAdj }
            val maxX = textPositions.maxOf { it.xDirAdj + it.widthDirAdj }
            val minTop = textPositions.minOf { it.yDirAdj - it.heightDir }
            val maxBottom = textPositions.maxOf { it.yDirAdj }
            if (maxX <= minX || maxBottom <= minTop) return
            boxes += OcrBox(
                text = line,
                left = (minX / pw).coerceIn(0f, 1f),
                top = (minTop / ph).coerceIn(0f, 1f),
                right = (maxX / pw).coerceIn(0f, 1f),
                bottom = (maxBottom / ph).coerceIn(0f, 1f),
                page = pageNo,
            )
        }
    }

    // --- image ocr --------------------------------------------------------------------------

    private suspend fun ocr(ctx: Context, row: MediaRow): Extracted? {
        val bmp = decode(ctx, Uri.parse(row.uri)) ?: return null
        try {
            val result = recognize(bmp) ?: return null
            return Extracted(
                source = "ocr",
                text = clean(result.text),
                boxes = boxesOf(result, bmp.width, bmp.height),
            )
        } finally {
            bmp.recycle()
        }
    }

    private fun boxesOf(
        result: com.google.mlkit.vision.text.Text,
        width: Int,
        height: Int,
    ): List<OcrBox> {
        if (width <= 0 || height <= 0) return emptyList()
        val out = ArrayList<OcrBox>()
        for (block in result.textBlocks) {
            for (line in block.lines) {
                val r = line.boundingBox ?: continue
                val text = line.text.trim()
                if (text.isEmpty()) continue
                out += OcrBox(
                    text = text,
                    left = (r.left.toFloat() / width).coerceIn(0f, 1f),
                    top = (r.top.toFloat() / height).coerceIn(0f, 1f),
                    right = (r.right.toFloat() / width).coerceIn(0f, 1f),
                    bottom = (r.bottom.toFloat() / height).coerceIn(0f, 1f),
                )
            }
        }
        return out
    }

    private fun decode(ctx: Context, uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        val src = ImageDecoder.createSource(ctx.contentResolver, uri)
        return ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val longEdge = maxOf(w, h)
            if (longEdge > OCR_LONG_EDGE) {
                val s = OCR_LONG_EDGE.toFloat() / longEdge
                decoder.setTargetSize((w * s).toInt().coerceAtLeast(1), (h * s).toInt().coerceAtLeast(1))
            }
            // ML Kit reads the bitmap on CPU; hardware bitmaps throw.
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM)
        }
    }

    private suspend fun recognize(bmp: Bitmap): com.google.mlkit.vision.text.Text? = suspendCancellableCoroutine { cont ->
        val image = InputImage.fromBitmap(bmp, 0)
        recognizer.process(image)
            .addOnSuccessListener { result -> if (cont.isActive) cont.resume(result) }
            .addOnFailureListener { if (cont.isActive) cont.resume(null) }
    }

    // --- helpers ----------------------------------------------------------------------------

    private fun clean(text: String): String {
        val collapsed = text.replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), " ")
            .replace(Regex("[ \\t\\x0B\\f\\r]+"), " ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
        return if (collapsed.length > MAX_CHARS) collapsed.substring(0, MAX_CHARS) else collapsed
    }

    private fun readUpTo(input: InputStream, cap: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (total < cap) {
            val n = input.read(buf, 0, minOf(buf.size, cap - total))
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    /** "1/125" or "2.8" → double. */
    private fun parseRatio(s: String): Double? {
        val t = s.trim()
        return try {
            if (t.contains('/')) {
                val (a, b) = t.split('/', limit = 2)
                val num = a.toDouble()
                val den = b.toDouble()
                if (den == 0.0) null else num / den
            } else t.toDouble()
        } catch (_: Exception) {
            null
        }
    }

    private fun trimNum(d: Double): String {
        val rounded = kotlin.math.round(d * 10) / 10
        return if (rounded == rounded.toLong().toDouble()) rounded.toLong().toString() else rounded.toString()
    }

    /** "2025:04:12 18:33:01" → epoch millis (local time). */
    private fun parseExifDate(s: String): Long? = try {
        val t = s.trim()
        if (t.length >= 19) {
            val y = t.substring(0, 4).toInt()
            val mo = t.substring(5, 7).toInt()
            val d = t.substring(8, 10).toInt()
            val h = t.substring(11, 13).toInt()
            val mi = t.substring(14, 16).toInt()
            val se = t.substring(17, 19).toInt()
            java.time.LocalDateTime.of(y, mo, d, h, mi, se)
                .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        } else null
    } catch (_: Exception) {
        null
    }
}
