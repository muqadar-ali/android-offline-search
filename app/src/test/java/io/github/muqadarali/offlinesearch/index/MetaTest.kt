package io.github.muqadarali.offlinesearch.index

import io.github.muqadarali.offlinesearch.data.Kind
import io.github.muqadarali.offlinesearch.data.MediaRow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MetaTest {

    private fun row(name: String, path: String, mime: String, size: Long) = MediaRow(
        id = 1, volume = "external", uri = "content://media/external/file/1", relPath = path,
        name = name, mime = mime, size = size, dateAdded = 1744416000000L,
        dateModified = 1744416000000L, dateTaken = null, width = 10, height = 10, duration = null,
    )

    @Test
    fun metaIncludesSearchableMetadata() {
        val meta = Indexer.buildMeta(row("Screenshot_2025.png", "Pictures/Screenshots/", "image/png", 2L * 1024 * 1024), null)
        assertTrue(meta.contains("Screenshots"))
        assertTrue(meta.contains("screenshot"))
        assertTrue(meta.contains("image/png"))
        assertTrue(meta.contains("png"))
        assertTrue(meta.contains("photo"))
        assertTrue(meta.contains("2.0mb"))
        assertTrue(meta.contains("2025-04-12"))
        assertFalse(meta.contains("  "))
    }

    @Test
    fun metaIncludesExif() {
        val exif = ExifData(make = "Xiaomi", model = "23116PN5BC", fNumber = "f/1.6", exposure = "1/50s", iso = "iso400", focal = "23mm")
        val meta = Indexer.buildMeta(row("IMG_1.jpg", "DCIM/Camera/", "image/jpeg", 1024), exif)
        assertTrue(meta.contains("Xiaomi"))
        assertTrue(meta.contains("f/1.6"))
        assertTrue(meta.contains("iso400"))
        assertTrue(meta.contains("23mm"))
    }

    @Test
    fun kindLabels() {
        val doc = Indexer.buildMeta(row("a.pdf", "Download/", "application/pdf", 5_000_000), null)
        assertTrue(doc.contains("document"))
        assertTrue(doc.contains("pdf"))
        assertTrue(doc.contains("4.8mb"))
        val vid = MediaRow(2, "external", "u", "", "v.mp4", "video/mp4", 10, 0, 0, null, null, null, null)
        assertTrue(Indexer.buildMeta(vid, null).contains("video"))
        assertTrue(vid.kind == Kind.VIDEO)
    }
}
