package io.github.muqadarali.offlinesearch.index

import io.github.muqadarali.offlinesearch.data.MediaRow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IndexFilterTest {

    @Test
    fun hiddenFoldersAndTempArtifactsAreSkipped() {
        assertFalse(IndexFilter.isIndexable("abc.jpg", "Android/media/com.whatsapp/WhatsApp/.Shared/", "image/jpeg"))
        assertFalse(IndexFilter.isIndexable("x.webp", "Android/media/com.whatsapp/WhatsApp/Media/.wamocache/", "image/webp"))
        assertFalse(IndexFilter.isIndexable("thumb.tmp", "Download/", "application/octet-stream"))
        assertFalse(IndexFilter.isIndexable("msg.thumb", "Download/", "image/jpeg"))
        assertFalse(IndexFilter.isIndexable("msg.db.crypt14", "Android/media/com.whatsapp/WhatsApp/Databases/", "application/octet-stream"))
        assertFalse(IndexFilter.isIndexable(".hidden.txt", "Notes/", "text/plain"))
        assertFalse(IndexFilter.isIndexable("app.db", "Android/data/com.example/", "application/octet-stream"))
        // MediaStore.Files reports directories as rows with no MIME type.
        assertFalse(IndexFilter.isIndexable("DCIM", "/", ""))
        assertTrue(IndexFilter.isIndexable("IMG_0001.jpg", "DCIM/Camera/", "image/jpeg"))
        assertTrue(IndexFilter.isIndexable("notes.txt", "Notes/", "text/plain"))
        assertTrue(IndexFilter.isIndexable("photo.webp", "Pictures/WhatsApp/", "image/webp"))
    }

    @Test
    fun plainTextExtractionIsLimitedToDocumentExtensions() {
        fun row(name: String, mime: String) = MediaRow(
            1, "external", "u", "Notes/", name, mime, 10, 0, 0, null, null, null, null,
        )
        assertTrue(TextExtract.isPlainText(row("notes.txt", "text/plain")))
        assertTrue(TextExtract.isPlainText(row("budget.csv", "text/csv")))
        assertTrue(TextExtract.isPlainText(row("data.json", "application/json")))
        assertTrue(TextExtract.isPlainText(row("README", "text/plain")))
        assertFalse(TextExtract.isPlainText(row("script.py", "text/x-python")))
        assertFalse(TextExtract.isPlainText(row("app.js", "text/javascript")))
        assertFalse(TextExtract.isPlainText(row("letter.rtf", "text/rtf")))
        assertFalse(TextExtract.isPlainText(row("invite.ics", "text/calendar")))
    }
}
