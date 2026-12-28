package io.github.muqadarali.offlinesearch.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenizerTest {

    @Test
    fun splitsPunctuationAndLowercases() {
        assertEquals(listOf("rewe", "markt", "2025", "eur"), Tokenizer.tokenize("REWE-Markt_2025.EUR"))
    }

    @Test
    fun stripsDiacritics() {
        assertEquals(listOf("cafe", "uber"), Tokenizer.tokenize("Café ÜBER"))
    }

    @Test
    fun cjkIsOneTokenPerCharacter() {
        assertEquals(listOf("发", "票", "2025"), Tokenizer.tokenize("发票2025"))
    }

    @Test
    fun markersAndControlCharsNeverBecomeTokens() {
        val t = Tokenizer.tokenize("receipt${Highlight.MARK_START}total${Highlight.MARK_END}\u0000")
        assertEquals(listOf("receipt", "total"), t)
    }

    @Test
    fun quoteOnlyInputHasNoTokens() {
        assertTrue(Tokenizer.tokenize("(((*&^%!").isEmpty())
        assertTrue(Tokenizer.queryTokens("  ").isEmpty())
    }

    @Test
    fun overlongRunsAreDropped() {
        val long = "a".repeat(200)
        assertFalse(Tokenizer.tokenize(long).any { it.length > 64 })
    }

    @Test
    fun prefixRangeCoversEveryTermStartingWithPrefix() {
        val lo = "rec"
        val hi = Tokenizer.prefixUpper(lo)
        for (w in listOf("rec", "receipt", "record", "reczzz")) {
            assertTrue("$w must be in [$lo,$hi)", w >= lo && w < hi)
        }
        assertFalse("redo" >= lo && "redo" < hi)
    }
}
