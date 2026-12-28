package io.github.muqadarali.offlinesearch.index

import android.content.Context
import android.net.Uri
import java.io.InputStream

/**
 * Cheap content identity: 64-bit FNV-1a over the first 64KB + file size.
 *
 * Why not a full-file SHA-256: hashing a 10MB photo costs ~30ms of CPU on every rename/copy
 * observation. The head + size pair is enough to recognise the same file across renames and
 * copies (the two cases where text-extraction reuse matters) and costs <0.5ms.
 * Content edits (crop/save) change the head bytes -> new key -> re-extract.
 */
object ContentKey {

    private const val SAMPLE = 64 * 1024
    private const val FNV_OFFSET = -3750763034362895579L // 14695981039346656037 unsigned
    private const val FNV_PRIME = 1099511628211L

    fun hash(head: ByteArray, len: Int, size: Long): String {
        var h = FNV_OFFSET
        for (i in 0 until len) {
            h = h xor (head[i].toLong() and 0xff)
            h *= FNV_PRIME
        }
        h = h xor size
        h *= FNV_PRIME
        // final avalanche so similar heads do not share low bits
        h = h xor (h ushr 33)
        h *= -5027200932616567319L
        h = h xor (h ushr 29)
        return java.lang.Long.toHexString(h)
    }

    /** Reads at most 64KB from [uri]. Returns null when the file cannot be opened. */
    fun of(ctx: Context, uri: Uri, size: Long): String? {
        return try {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(SAMPLE)
                val n = readFully(input, buf)
                if (n <= 0) null else hash(buf, n, size)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var off = 0
        while (off < buf.size) {
            val r = input.read(buf, off, buf.size - off)
            if (r < 0) break
            off += r
        }
        return off
    }
}
