package io.github.muqadarali.offlinesearch.data

import io.github.muqadarali.offlinesearch.index.ContentKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {

    @Test
    fun kindOfByMimeAndName() {
        assertEquals(Kind.IMAGE, Kind.of("image/jpeg", "IMG_0001.jpg"))
        assertEquals(Kind.DOC, Kind.of("application/pdf", "a.pdf"))
        assertEquals(Kind.DOC, Kind.of("application/octet-stream", "notes.txt"))
        assertEquals(Kind.DOC, Kind.of("text/plain", "README"))
        assertEquals(Kind.VIDEO, Kind.of("video/mp4", "clip.mp4"))
        assertEquals(Kind.OTHER, Kind.of("application/zip", "x.zip"))
    }

    @Test
    fun normalizeNameStripsSeparatorsAndDiacritics() {
        assertEquals("myvacation2025", normalizeName("My_Vacation-2025"))
        assertEquals("cafe", normalizeName("Café"))
    }

    @Test
    fun contentKeyStableAndSizeSensitive() {
        val a = ContentKey.hash("hello".toByteArray(), 5, 100)
        val b = ContentKey.hash("hello".toByteArray(), 5, 100)
        val c = ContentKey.hash("hello".toByteArray(), 5, 101)
        val d = ContentKey.hash("hellp".toByteArray(), 5, 100)
        assertEquals(a, b)
        assertNotEquals(a, c)
        assertNotEquals(a, d)
        assertTrue(a.isNotEmpty())
    }
}
