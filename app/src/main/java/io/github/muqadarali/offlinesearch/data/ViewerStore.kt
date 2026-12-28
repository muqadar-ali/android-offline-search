package io.github.muqadarali.offlinesearch.data

import android.database.sqlite.SQLiteDatabase

/** Read/write helpers for the viewer's extracted text and OCR line boxes. */
object ViewerStore {

    fun load(db: Db, mediaId: Long, requiredEngineVer: Int? = null): ViewerText? {
        val key: String
        val text: String
        val source: String
        db.readableDatabase.rawQuery(
            "SELECT m.content_key, t.text, t.source, t.engine_ver FROM media m " +
                "JOIN text_cache t ON t.key = m.content_key WHERE m.id = ?",
            arrayOf(mediaId.toString()),
        ).use { c ->
            if (!c.moveToFirst()) return null
            if (requiredEngineVer != null && c.getInt(3) != requiredEngineVer) return null
            key = c.getString(0) ?: return null
            text = c.getString(1) ?: return null
            source = c.getString(2) ?: ""
        }
        val boxes = ArrayList<OcrBox>()
        db.readableDatabase.rawQuery(
            "SELECT text, left_n, top_n, right_n, bottom_n, page FROM ocr_box WHERE key = ? ORDER BY page, idx",
            arrayOf(key),
        ).use { c ->
            while (c.moveToNext()) {
                boxes += OcrBox(
                    text = c.getString(0),
                    left = c.getFloat(1),
                    top = c.getFloat(2),
                    right = c.getFloat(3),
                    bottom = c.getFloat(4),
                    page = c.getInt(5),
                )
            }
        }
        return ViewerText(text, source, boxes)
    }

    fun saveBoxes(w: SQLiteDatabase, key: String, boxes: List<OcrBox>) {
        w.execSQL("DELETE FROM ocr_box WHERE key=?", arrayOf(key))
        for ((i, b) in boxes.withIndex()) {
            w.execSQL(
                "INSERT INTO ocr_box(key, idx, text, left_n, top_n, right_n, bottom_n, page) " +
                    "VALUES (?,?,?,?,?,?,?,?)",
                arrayOf(key, i, b.text, b.left, b.top, b.right, b.bottom, b.page),
            )
        }
    }

    fun deleteBoxes(w: SQLiteDatabase, key: String) {
        w.execSQL("DELETE FROM ocr_box WHERE key=?", arrayOf(key))
    }
}
