package io.github.muqadarali.offlinesearch.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerLogicTest {

    @Test
    fun tokensIgnoreStructuredFiltersAndMatchSearchTokenizer() {
        val tokens = ViewerLogic.tokens("Receipt type:image size:>1mb Café")
        assertEquals(listOf("receipt", "cafe"), tokens)
    }

    @Test
    fun markAllHighlightsEveryOccurrenceBeyondSnippetCap() {
        val text = (1..40).joinToString(" ") { "receipt$it" }
        val marked = ViewerLogic.markAll(text, listOf("receipt"))
        assertEquals(40, marked.count { it == Highlight.MARK_START })
        assertEquals(40, ViewerLogic.matchCount(text, listOf("receipt")))
    }

    @Test
    fun markAllRespectsWordBoundariesAndCase() {
        val marked = ViewerLogic.markAll("RECEIPT precepted receipt", listOf("receipt"))
        assertEquals(2, marked.count { it == Highlight.MARK_START })
        assertFalse(marked.contains(Highlight.MARK_START + "cepted"))
    }

    @Test
    fun copyableTextReturnsCompletePlainText() {
        val raw = "Line 1 receipt\nLine 2 invoice — «quoted»"
        val marked = ViewerLogic.markAll(raw, listOf("receipt"))
        val copy = ViewerLogic.copyableText(marked)
        assertEquals(raw, copy)
        assertTrue(copy.contains("\n"))
    }

    @Test
    fun matchBoxesSelectsOnlyBoxesWithMatchingWords() {
        val boxes = listOf(
            OcrBox("REWE Markt receipt 42", 0.1f, 0.2f, 0.8f, 0.3f),
            OcrBox("precepted something", 0.1f, 0.4f, 0.8f, 0.5f),
            OcrBox("CoFfEe total", 0.1f, 0.6f, 0.8f, 0.7f),
        )
        val matches = ViewerLogic.matchBoxes(boxes, listOf("receipt", "coff"))
        assertEquals(2, matches.size)
        assertEquals("REWE Markt receipt 42", matches[0].text)
        assertEquals("CoFfEe total", matches[1].text)
        assertTrue(ViewerLogic.matchBoxes(boxes, emptyList()).isEmpty())
    }

    @Test
    fun matchBoxesUsesSearchTokenPrefixAndDiacritics() {
        val boxes = listOf(
            OcrBox("Café receipt", 0.1f, 0.2f, 0.8f, 0.3f),
            OcrBox("unrelated", 0.1f, 0.4f, 0.8f, 0.5f),
        )
        assertEquals(1, ViewerLogic.matchBoxes(boxes, listOf("cafe")).size)
        assertEquals(1, ViewerLogic.matchBoxes(boxes, listOf("rece")).size)
        assertTrue(ViewerLogic.matchBoxes(boxes, listOf("xyz")).isEmpty())
    }

    @Test
    fun firstMatchPageAndBoxesForPageUsePdfPageNumbers() {
        val boxes = listOf(
            OcrBox("page one alpha", 0.1f, 0.1f, 0.5f, 0.2f, page = 1),
            OcrBox("page two zebra", 0.1f, 0.1f, 0.5f, 0.2f, page = 2),
            OcrBox("page two zebra again", 0.1f, 0.3f, 0.5f, 0.4f, page = 2),
        )
        assertEquals(2, ViewerLogic.firstMatchPage(boxes, listOf("zebra")))
        assertEquals(1, ViewerLogic.firstMatchPage(boxes, listOf("alpha")))
        assertEquals(2, ViewerLogic.boxesForPage(boxes, listOf("zebra"), 2).size)
        assertTrue(ViewerLogic.boxesForPage(boxes, listOf("zebra"), 1).isEmpty())
        assertEquals(null, ViewerLogic.firstMatchPage(boxes, listOf("missing")))
    }

    @Test
    fun firstMatchIndexPointsIntoPlainText() {
        val text = "one\ntwo receipt here\nthree receipt"
        val idx = ViewerLogic.firstMatchIndex(text, listOf("receipt"))
        assertEquals(text.indexOf("receipt"), idx)
        assertEquals(-1, ViewerLogic.firstMatchIndex(text, listOf("missing")))
    }

    @Test
    fun boxRectMapsNormalizedCoordinatesAndClamps() {
        val rect = ViewerLogic.boxRect(
            OcrBox("x", left = -0.1f, top = 0.25f, right = 0.5f, bottom = 1.2f),
            width = 200f,
            height = 100f,
        )
        assertEquals(0f, rect.left, 0.001f)
        assertEquals(25f, rect.top, 0.001f)
        assertEquals(100f, rect.right, 0.001f)
        assertEquals(100f, rect.bottom, 0.001f)
    }

    @Test
    fun highlightPaletteDefaultsToYellowAndHasChoices() {
        assertEquals(0xFFFFEB3B.toInt(), HighlightPalette.DEFAULT)
        assertEquals("Yellow", HighlightPalette.nameOf(HighlightPalette.DEFAULT))
        assertTrue(HighlightPalette.choices.size >= 4)
        assertEquals(1, HighlightPalette.choices.count { it.argb == HighlightPalette.DEFAULT })
    }

    @Test
    fun supportsTextForImagesAndDocsOnly() {
        assertTrue(ViewerLogic.supportsText(Kind.IMAGE))
        assertTrue(ViewerLogic.supportsText(Kind.DOC))
        assertFalse(ViewerLogic.supportsText(Kind.VIDEO))
        assertFalse(ViewerLogic.supportsText(Kind.AUDIO))
        assertFalse(ViewerLogic.supportsText(Kind.OTHER))
    }
}
