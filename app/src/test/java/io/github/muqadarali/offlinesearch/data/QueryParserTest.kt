package io.github.muqadarali.offlinesearch.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueryParserTest {

    @Test
    fun plainTerms() {
        val q = QueryParser.parse("receipt  2025  coffee")
        assertEquals(listOf("receipt", "2025", "coffee"), q.terms)
        assertEquals(emptySet<Int>(), q.kinds)
        assertNull(q.after)
    }

    @Test
    fun unknownKeyIsATerm() {
        val q = QueryParser.parse("http://x time:10:30")
        assertTrue(q.terms.contains("time:10:30"))
    }

    @Test
    fun typeFilter() {
        assertEquals(setOf(Kind.IMAGE), QueryParser.parse("type:image").kinds)
        assertEquals(setOf(Kind.DOC), QueryParser.parse("type:pdf").kinds)
        assertEquals(setOf(Kind.IMAGE, Kind.DOC), QueryParser.parse("type:image type:doc").kinds)
    }

    @Test
    fun extAndPath() {
        val q = QueryParser.parse("ext:.PDF path:Download invoice")
        assertEquals("pdf", q.ext)
        assertEquals("Download", q.path)
        assertEquals(listOf("invoice"), q.terms)
    }

    @Test
    fun dateFilters() {
        val q = QueryParser.parse("after:2025-04 before:2025-04-12")
        assertNotNull(q.after)
        assertNotNull(q.before)
        assertEquals(1743465600000L, q.after) // 2025-04-01T00:00:00Z
        assertTrue(q.before!! > q.after!!)
    }

    @Test
    fun sizeFilter() {
        assertEquals((5L * 1024 * 1024), QueryParser.parse("size:>5mb").minSize)
        assertEquals((2L * 1024), QueryParser.parse("size:<2kb").maxSize)
        val bad = QueryParser.parse("size:12")
        assertNull(bad.minSize)
        assertEquals(listOf("size:12"), bad.terms)
    }

    @Test
    fun isAndHasFilters() {
        assertTrue(QueryParser.parse("is:fav").favOnly)
        assertTrue(QueryParser.parse("has:text").hasText)
        assertTrue(QueryParser.parse("is:text").hasText)
    }

    @Test
    fun emptyQueryIsEmpty() {
        assertTrue(QueryParser.parse("   ").isEmpty)
        assertTrue(QueryParser.parse("type:image").isEmpty.not())
    }
}
