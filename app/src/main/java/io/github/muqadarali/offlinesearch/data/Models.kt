package io.github.muqadarali.offlinesearch.data

/** Kinds of media we index. Ints are persisted — append only, never reorder. */
object Kind {
    const val IMAGE = 0
    const val DOC = 1      // txt, pdf, office
    const val VIDEO = 2
    const val AUDIO = 3
    const val OTHER = 4

    fun of(mime: String, name: String): Int {
        val m = mime.lowercase()
        val n = name.lowercase()
        return when {
            m.startsWith("image/") -> IMAGE
            m.startsWith("video/") -> VIDEO
            m.startsWith("audio/") -> AUDIO
            m == "application/pdf" -> DOC
            m.startsWith("text/") -> DOC
            n.endsWith(".txt") || n.endsWith(".md") || n.endsWith(".csv") || n.endsWith(".log") ||
                n.endsWith(".json") || n.endsWith(".xml") || n.endsWith(".pdf") ||
                n.endsWith(".epub") || n.endsWith(".html") || n.endsWith(".htm") -> DOC
            else -> OTHER
        }
    }
}

/** Snapshot of one MediaStore row, taken from a cursor. */
data class MediaRow(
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
) {
    val kind: Int = Kind.of(mime, name)
    val nameNorm: String = normalizeName(name)
}

/** One search result. */
data class Hit(
    val id: Long,
    val uri: String,
    val name: String,
    val relPath: String,
    val mime: String,
    val kind: Int,
    val size: Long,
    val dateModified: Long,
    val width: Int?,
    val height: Int?,
    val createdAt: Long,
    val hasText: Boolean,
    val nameSnippet: String,
    val textSnippet: String,
    val metaSnippet: String,
    val score: Double,
    val meta: String = "",
    val fav: Boolean = false,
)

/** One OCR line with its bounding box, normalized 0..1 against the decoded image. */
data class OcrBox(
    val text: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    /** 0 for images; 1-based PDF page number for PDF text lines. */
    val page: Int = 0,
)

/** Full text + OCR line boxes for the in-app viewer. */
data class ViewerText(
    val text: String,
    val source: String,
    val boxes: List<OcrBox> = emptyList(),
)

/** Progress of the background indexer, surfaced to the UI. */
data class IndexState(
    val indexed: Int = 0,
    val total: Int = 0,
    val extracting: Int = 0,
    val busy: Boolean = false,
) {
    val progress: Float get() = if (total <= 0) 0f else (indexed.toFloat() / total).coerceIn(0f, 1f)
}

/** Lowercase, diacritic-stripped, separator-free name for fuzzy matching. */
fun normalizeName(name: String): String =
    java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKD)
        .replace(Regex("\\p{Mn}+"), "")
        .lowercase()
        .filter { it.isLetterOrDigit() }
