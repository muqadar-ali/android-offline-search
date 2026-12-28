package io.github.muqadarali.offlinesearch.data

import java.text.Normalizer

/**
 * Tokenizer used for both indexing and querying (must stay identical for both sides).
 *
 * Rules: NFKD normalise -> drop combining marks (diacritics) -> lowercase -> split on anything
 * that is not a letter/digit. CJK characters are emitted one token per character so that
 * searching a prefix or a single character works the same way as for Latin words.
 */
object Tokenizer {

    private const val MAX_TERM_LENGTH = 64

    fun tokenize(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val norm = Normalizer.normalize(text, Normalizer.Form.NFKD)
        val out = LinkedHashSet<String>()
        val sb = StringBuilder()
        fun flush() {
            if (sb.isNotEmpty()) {
                if (sb.length <= MAX_TERM_LENGTH) out += sb.toString()
                sb.setLength(0)
            }
        }
        var i = 0
        while (i < norm.length) {
            val cp = norm.codePointAt(i)
            val n = Character.charCount(cp)
            i += n
            if (cp == Highlight.MARK_START.code || cp == Highlight.MARK_END.code) {
                flush() // control markers act as separators, never glue words together
                continue
            }
            if (isMark(cp)) continue // combining diacritic
            if (isCjk(cp)) {
                flush()
                out += String(Character.toChars(cp))
                continue
            }
            if (Character.isLetterOrDigit(cp)) {
                sb.appendCodePoint(Character.toLowerCase(cp))
            } else {
                flush()
            }
        }
        flush()
        return out.toList()
    }

    /** Tokens for the search box: same rules, capped at [max] tokens per query. */
    fun queryTokens(raw: String, max: Int = 8): List<String> = tokenize(raw).take(max)

    /** Upper bound for a prefix range scan on the lexicon (`term >= t AND term < prefixUpper(t)`). */
    fun prefixUpper(prefix: String): String = prefix + "\uFFFF"

    private fun isMark(cp: Int): Boolean = when (Character.getType(cp)) {
        Character.NON_SPACING_MARK.toInt(),
        Character.COMBINING_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt(),
        -> true
        else -> false
    }

    private fun isCjk(cp: Int): Boolean =
        cp in 0x3040..0x30FF ||   // hiragana + katakana
            cp in 0x3400..0x4DBF || // CJK ext A
            cp in 0x4E00..0x9FFF || // CJK unified
            cp in 0xAC00..0xD7AF || // hangul syllables
            cp in 0xF900..0xFAFF    // CJK compat
}
