package io.github.muqadarali.offlinesearch.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri

/** One rendered PDF page plus the document page count. */
class PdfPage(val bitmap: Bitmap, val count: Int)

/** Renders a PDF page with the platform PdfRenderer (no extra dependency, fully offline). */
object PdfRender {

    fun render(ctx: Context, uri: Uri, pageIndex: Int, targetWidth: Int = 1000): PdfPage? {
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: return null
        try {
            val renderer = PdfRenderer(pfd)
            try {
                val count = renderer.pageCount
                if (count <= 0) return null
                val idx = pageIndex.coerceIn(0, count - 1)
                val page = renderer.openPage(idx)
                try {
                    val w = targetWidth
                    val h = ((w.toFloat() * page.height / page.width).toInt()).coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    return PdfPage(bmp, count)
                } finally {
                    page.close()
                }
            } finally {
                renderer.close()
            }
        } finally {
            pfd.close()
        }
    }
}
