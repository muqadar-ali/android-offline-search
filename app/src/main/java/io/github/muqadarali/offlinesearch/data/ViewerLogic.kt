package io.github.muqadarali.offlinesearch.data

/** Pixel rectangle for drawing a normalized OCR box on screen. */
data class PixelRect(val left: Float, val top: Float, val right: Float, val bottom: Float)

/**
 * Pure viewer logic: query token extraction, full-text highlighting and OCR box matching.
 * Kept free of Android imports so every rule is covered by JVM unit tests.
 */
object ViewerLogic {

    /** Same tokenization as search, so viewer highlights match what the search found. */
    fun tokens(rawQuery: String): List<String> =
        QueryParser.parse(rawQuery).terms
            .flatMap { Tokenizer.queryTokens(it) }
            .distinct()

    /** Full text marked with [Highlight.MARK_START]/[Highlight.MARK_END] around every match. */
    fun markAll(text: String, tokens: List<String>): String = Highlight.markAll(text, tokens)

    /** Raw text ready for the clipboard: no marker control characters. */
    fun copyableText(text: String): String = Highlight.plain(text)

    /** Number of highlighted occurrences in [text]. */
    fun matchCount(text: String, tokens: List<String>): Int =
        markAll(text, tokens).count { it == Highlight.MARK_START }

    /**
     * OCR/PDF line boxes whose tokenized text matches a query token by prefix (same semantics
     * as the search index: case-folded, diacritic-stripped, punctuation split).
     */
    fun matchBoxes(boxes: List<OcrBox>, tokens: List<String>): List<OcrBox> {
        val wanted = tokens.filter { it.isNotEmpty() }
        if (wanted.isEmpty()) return emptyList()
        return boxes.filter { box ->
            val words = Tokenizer.tokenize(box.text)
            words.any { word -> wanted.any { q -> word.startsWith(q) } }
        }
    }

    /** 1-based PDF page of the first matched box (or 0 for image boxes); null when none. */
    fun firstMatchPage(boxes: List<OcrBox>, tokens: List<String>): Int? =
        matchBoxes(boxes, tokens).minByOrNull { it.page }?.page

    fun boxesForPage(boxes: List<OcrBox>, tokens: List<String>, page: Int): List<OcrBox> =
        matchBoxes(boxes, tokens).filter { it.page == page }

    /** Character offset in the plain text of the first highlighted occurrence, or -1. */
    fun firstMatchIndex(text: String, tokens: List<String>): Int {
        if (text.isEmpty() || tokens.isEmpty()) return -1
        val marked = Highlight.markAll(text, tokens)
        val marker = marked.indexOf(Highlight.MARK_START)
        if (marker < 0) return -1
        var plain = 0
        for (i in 0 until marker) {
            val ch = marked[i]
            if (ch != Highlight.MARK_START && ch != Highlight.MARK_END) plain++
        }
        return plain
    }

    /** Map a normalized box to pixels inside a [width] x [height] view, clamped to its bounds. */
    fun boxRect(box: OcrBox, width: Float, height: Float): PixelRect = PixelRect(
        left = (box.left.coerceIn(0f, 1f) * width),
        top = (box.top.coerceIn(0f, 1f) * height),
        right = (box.right.coerceIn(0f, 1f) * width),
        bottom = (box.bottom.coerceIn(0f, 1f) * height),
    )

    /** True when this kind can ever have extracted text in Offline Search. */
    fun supportsText(kind: Int): Boolean = kind == Kind.IMAGE || kind == Kind.DOC
}


/** Selectable highlight colours for viewer matches; default is yellow. */
data class HighlightChoice(val name: String, val argb: Int)

object HighlightPalette {
    const val DEFAULT: Int = 0xFFFFEB3B.toInt() // yellow

    val choices: List<HighlightChoice> = listOf(
        HighlightChoice("Yellow", DEFAULT),
        HighlightChoice("Orange", 0xFFFF9800.toInt()),
        HighlightChoice("Green", 0xFF4CAF50.toInt()),
        HighlightChoice("Cyan", 0xFF00BCD4.toInt()),
        HighlightChoice("Pink", 0xFFE91E63.toInt()),
        HighlightChoice("White", 0xFFFFFFFF.toInt()),
    )

    fun nameOf(argb: Int): String = choices.firstOrNull { it.argb == argb }?.name ?: "Custom"
}
