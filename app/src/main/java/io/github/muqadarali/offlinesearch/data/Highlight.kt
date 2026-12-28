package io.github.muqadarali.offlinesearch.data

/**
 * Builds highlighted snippets for the UI. Pure Kotlin so it runs on JVM tests.
 *
 * Match markers are non-printing control characters that are stripped from the source text
 * first, so literal punctuation (including guillemets) is always shown as-is.
 */
object Highlight {

    const val MARK_START = '\u0001'
    const val MARK_END = '\u0002'

    /**
     * Marks every word-boundary occurrence of a query token (prefix match, case-insensitive)
     * in [text]. Returns the text unchanged (minus control markers) when nothing matches.
     */
    fun mark(text: String, tokens: List<String>): String = mark(text, tokens, MAX_MARKS)

    /** Like [mark], but does not cap the number of highlighted occurrences (for the viewer). */
    fun markAll(text: String, tokens: List<String>): String = mark(text, tokens, Int.MAX_VALUE)

    private fun mark(text: String, tokens: List<String>, maxMarks: Int): String {
        val clean = sanitize(text)
        if (clean.isEmpty() || tokens.isEmpty()) return clean
        val lower = clean.lowercase()
        val ranges = ArrayList<IntRange>()
        for (t in tokens) {
            if (t.isEmpty()) continue
            var from = 0
            while (ranges.size < maxMarks) {
                val at = lower.indexOf(t, from)
                if (at < 0) break
                // Only highlight at a word boundary.
                val boundary = at == 0 || !clean[at - 1].isLetterOrDigit()
                if (boundary) ranges += at until (at + t.length)
                from = at + 1
            }
        }
        if (ranges.isEmpty()) return clean
        return applyRanges(clean, merge(ranges))
    }

    /** Remove match markers, returning plain copyable text. */
    fun plain(marked: String): String {
        if (marked.none { it == MARK_START || it == MARK_END }) return marked
        return marked.filter { it != MARK_START && it != MARK_END }
    }

    /**
     * One-line context window around the first match: `…before MARK word MARK after…`.
     * Falls back to the start of the text when nothing matches.
     */
    fun snippet(text: String, tokens: List<String>, width: Int = 120): String {
        val clean = collapseWhitespace(sanitize(text))
        if (clean.isEmpty()) return ""
        val lower = clean.lowercase()
        var first = -1
        for (t in tokens) {
            if (t.isEmpty()) continue
            val at = lower.indexOf(t)
            if (at >= 0 && (first < 0 || at < first)) first = at
        }
        if (first < 0) return clean.take(width).trimEnd() + if (clean.length > width) "…" else ""
        val start = (first - width / 3).coerceAtLeast(0)
        val end = (start + width).coerceAtMost(clean.length)
        val window = clean.substring(start, end).let {
            (if (start > 0) "…" else "") + it + (if (end < clean.length) "…" else "")
        }
        return mark(window, tokens)
    }

    /** Replace control characters (except whitespace) with spaces; fast path avoids allocation. */
    private fun sanitize(text: String): String {
        var needs = false
        for (ch in text) {
            if (ch < ' ' && ch != '\n' && ch != '\t' && ch != '\r') {
                needs = true
                break
            }
        }
        if (!needs) return text
        val sb = StringBuilder(text.length)
        for (ch in text) sb.append(if (ch < ' ' && ch != '\n' && ch != '\t' && ch != '\r') ' ' else ch)
        return sb.toString()
    }

    private fun collapseWhitespace(text: String): String {
        val sb = StringBuilder(text.length)
        var pendingSpace = false
        for (ch in text) {
            if (ch.isWhitespace()) {
                pendingSpace = sb.isNotEmpty()
            } else {
                if (pendingSpace) {
                    sb.append(' ')
                    pendingSpace = false
                }
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun merge(ranges: List<IntRange>): List<IntRange> {
        val sorted = ranges.sortedBy { it.first }
        val out = ArrayList<IntRange>()
        for (r in sorted) {
            val last = out.lastOrNull()
            if (last != null && r.first <= last.last + 1) {
                out[out.size - 1] = last.first..maxOf(last.last, r.last)
            } else out += r
        }
        return out
    }

    private fun applyRanges(text: String, ranges: List<IntRange>): String {
        val sb = StringBuilder(text.length + ranges.size * 2)
        var pos = 0
        for (r in ranges) {
            if (r.first > pos) sb.append(text, pos, r.first)
            sb.append(MARK_START).append(text, r.first, r.last + 1).append(MARK_END)
            pos = r.last + 1
        }
        if (pos < text.length) sb.append(text, pos, text.length)
        return sb.toString()
    }

    private const val MAX_MARKS = 24
}
