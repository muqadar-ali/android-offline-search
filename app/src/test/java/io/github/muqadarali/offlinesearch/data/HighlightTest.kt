package io.github.muqadarali.offlinesearch.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightTest {

    @Test
    fun marksWordBoundaryMatches() {
        val out = Highlight.mark("REWE receipt 42", listOf("receipt"))
        assertEquals("REWE ${Highlight.MARK_START}receipt${Highlight.MARK_END} 42", out)
    }

    @Test
    fun doesNotMarkInsideWords() {
        val out = Highlight.mark("precepted", listOf("receipt"))
        assertEquals("precepted", out)
    }

    @Test
    fun guillemetsAndQuotesArePreserved() {
        val raw = "«draft» “quoted” receipt"
        val out = Highlight.mark(raw, listOf("receipt"))
        assertTrue(out.contains("«draft»"))
        assertTrue(out.contains("“quoted”"))
        assertTrue(out.contains("${Highlight.MARK_START}receipt${Highlight.MARK_END}"))
    }

    @Test
    fun literalControlMarkersAreStrippedNotInterpreted() {
        // Text that itself contains the sentinel chars must not produce fake highlights.
        val out = Highlight.mark("a${Highlight.MARK_START}b${Highlight.MARK_END}c", listOf("b"))
        assertEquals("a ${Highlight.MARK_START}b${Highlight.MARK_END} c", out)
    }

    @Test
    fun snippetCentersOnFirstMatchWithEllipsis() {
        val text = "lorem ".repeat(40) + "INVOICE total 42 EUR " + "ipsum ".repeat(40)
        val s = Highlight.snippet(text, listOf("invoice"), 60)
        assertTrue(s.contains("${Highlight.MARK_START}INVOICE${Highlight.MARK_END}"))
        assertTrue(s.startsWith("…"))
        assertTrue(s.endsWith("…"))
        assertTrue(s.length < 90)
    }

    @Test
    fun snippetWithoutMatchFallsBackToHead() {
        val s = Highlight.snippet("alpha beta gamma", listOf("zzz"), 100)
        assertEquals("alpha beta gamma", s)
        assertFalse(s.contains(Highlight.MARK_START))
    }

    @Test
    fun snippetCollapsesWhitespace() {
        val s = Highlight.snippet("a\n\n  b\t c", listOf("b"))
        assertEquals("a b c", s.replace(Highlight.MARK_START.toString(), "").replace(Highlight.MARK_END.toString(), ""))
    }
}
