package xdl.text

import xdl.annotations.StableContract

/**
 * The CommonMark span rules under which [walk] reads the text of a `///` doc comment. They say where its prose is,
 * and which regions are opaque to a consumer that rewrites or inspects it. The rules are those of
 * CommonMark 0.31.2, each on the function that implements it. The destination of an inline link is the exception,
 * which [walk] reads differently; see `docs/specs/xdls-doc-references.md` §9.
 *
 * A consumer reads a text under them through [walk], and [DocReferenceScanner] recognizes a reference only in
 * prose under the same rules. For a consumer that escapes prose, "not escaped there" and "not a reference here"
 * are then one fact; see `docs/specs/xdls-doc-references.md` §4.
 */
@StableContract
object DocMarkdownSpans {

    /** A fence opener: its character, a backtick or a tilde, and the length of its run. */
    data class Fence(val char: Char, val length: Int)

    /** The handler for one opaque region of [walk], a half-open range. */
    @StableContract
    fun interface OnOpaque {
        fun accept(start: Int, end: Int)
    }

    /**
     * The handler for each prose character in [walk], with the number of characters used as its result.
     *
     * Deliberate: it is a `fun interface` and not a function type. With a generic `Function4`, the Kotlin compiler
     * would box each primitive argument on the JVM. [walk] calls the handler for each prose character of each doc
     * comment.
     */
    @StableContract
    fun interface OnProse {
        fun accept(index: Int, end: Int, lineStart: Boolean, precedingBackslashes: Int): Int
    }

    /**
     * Whether the author escapes a character that has [precedingBackslashes] contiguous backslashes before it
     * (CommonMark 0.31.2 §2.4). An odd count escapes it; an even count is escaped backslashes before an
     * unescaped character.
     */
    fun isEscaped(precedingBackslashes: Int): Boolean = precedingBackslashes % 2 != 0

    /**
     * Reports every character of [text] once, in order, as part of an opaque region or as one prose character.
     *
     * - [onOpaque] receives a half-open range to copy through unchanged. It is a blank or fenced line with its
     *   terminator, a paragraph line's terminator or leading whitespace, a code span, a link or an image.
     * - [onProse] receives one prose character with its index, the end of its paragraph, its line-start flag
     *   and the count of backslashes before it (see [isEscaped]). The flag is true for the first
     *   non-whitespace character of a line, what "line-leading" means for a block tag. It returns the number
     *   of characters it used, more than 1 for a longer form it recognized there, such as a reference. A result
     *   below 1 counts as 1.
     *
     * A handler pair that appends each opaque range and each prose character reproduces [text] byte for byte.
     */
    fun walk(text: String, onOpaque: OnOpaque, onProse: OnProse) {
        val n = text.length
        var i = 0
        var fence: Fence? = null
        // The start of the open paragraph's first line, and the end of its last line so far (the offset of
        // that line's terminator). Both are -1 when no paragraph is open.
        var paraStart = -1
        var paraEnd = -1

        fun flushParagraph() {
            if (paraStart < 0) return
            walkProse(text, paraStart, paraEnd, onOpaque, onProse)
            // The terminator of the paragraph's last line is a separator, not paragraph text.
            if (paraEnd < n) onOpaque.accept(paraEnd, paraEnd + 1)
            paraStart = -1
        }

        while (i < n) {
            var eol = i
            while (eol < n && text[eol] != '\n') eol++
            val next = if (eol < n) eol + 1 else eol

            val open = fence
            if (open != null) {
                onOpaque.accept(i, next)
                if (closesFence(text, i, eol, open)) fence = null
                i = next
                continue
            }
            val opener = fenceOpener(text, i, eol)
            if (opener != null || isBlank(text, i, eol)) {
                flushParagraph()
                onOpaque.accept(i, next)
                if (opener != null) fence = opener
                i = next
                continue
            }
            if (paraStart < 0) paraStart = i
            paraEnd = eol
            i = next
        }
        flushParagraph()
    }

    /**
     * Walks the prose of one paragraph, from [from] to before [to], for [walk]. CommonMark 0.31.2 §4.8 scopes inline
     * parsing to the paragraph, which is why a code span may cross a line but not a blank line.
     */
    private fun walkProse(text: String, from: Int, to: Int, onOpaque: OnOpaque, onProse: OnProse) {
        var i = from
        // True until the line's first non-whitespace character.
        var lineStart = true
        // The contiguous backslashes before the position. This loop resets the count at a line break and after an
        // opaque region, which no backslash escape reaches across.
        var precedingBackslashes = 0
        while (i < to) {
            val c = text[i]
            // Only a `[` or a `!` can open a link or an image.
            val linkEnd = if (c == '[' || c == '!') inlineLinkEnd(text, i, to, precedingBackslashes) else -1
            when {
                c == '`' -> {
                    val end = spanEnd(text, i, to)
                    onOpaque.accept(i, end)
                    i = end
                    lineStart = false
                    precedingBackslashes = 0
                }
                c == '\n' -> {
                    onOpaque.accept(i, i + 1)
                    i++
                    lineStart = true
                    precedingBackslashes = 0
                }
                linkEnd > 0 -> {
                    onOpaque.accept(i, linkEnd)
                    i = linkEnd
                    lineStart = false
                    precedingBackslashes = 0
                }
                lineStart && c.isWhitespace() -> {
                    onOpaque.accept(i, i + 1)
                    i++
                }
                else -> {
                    val consumed = onProse.accept(i, to, lineStart, precedingBackslashes)
                    precedingBackslashes = if (c == '\\') precedingBackslashes + 1 else 0
                    lineStart = false
                    i += if (consumed > 1) consumed else 1
                }
            }
        }
    }

    /**
     * The index just past the inline link starting at [i] within `[…, end)`, `[Label](dest)` or an image's
     * `![alt](src)`, or -1 when none starts there. A link is a label whose matching `]` comes right before `(` and
     * a destination that closes (CommonMark 0.31.2 §6.3). A `[` the author escaped ([isEscaped]) opens nothing.
     *
     * TODO: Read an escaped `!` as prose, and the `[` after it as the start of a link (CommonMark 0.31.2 §2.4).
     * Today this function tests the escape only when the form starts at a `[`. `\![a](u)` is then an opaque image.
     */
    internal fun inlineLinkEnd(text: String, i: Int, end: Int, precedingBackslashes: Int): Int {
        var open = i
        if (text[open] == '!') open++
        if (open >= end || text[open] != '[') return -1
        if (open == i && isEscaped(precedingBackslashes)) return -1
        val labelEnd = labelClose(text, open, end)
        if (labelEnd < 0 || labelEnd + 1 >= end || text[labelEnd + 1] != '(') return -1
        return destinationEnd(text, labelEnd + 1, end)
    }

    /**
     * The index of the `]` matching the `[` at [open] within `[…, end)`, or -1. Brackets nest and a backslash
     * escapes the character after it (CommonMark 0.31.2 §6.3, the bracket rule of link text). A code span
     * inside the label is opaque under the backtick-run rule of the paragraph, so `` [a `]` b] `` closes at the
     * second `]`.
     */
    internal fun labelClose(text: String, open: Int, end: Int): Int {
        var depth = 1
        var j = open + 1
        while (j < end) {
            when (text[j]) {
                '\\' -> j += 2
                '`' -> j = spanEnd(text, j, end)
                '[' -> { depth++; j++ }
                ']' -> { depth--; if (depth == 0) return j; j++ }
                else -> j++
            }
        }
        return -1
    }

    /**
     * The index just past the `)` closing the destination whose `(` is at [open], or -1 (CommonMark 0.31.2
     * §6.3). A `<…>` destination runs to its `>` and holds no unescaped newline. A bare destination balances its
     * parentheses and holds no unescaped newline. A backslash escapes the character after it. The newline rule is
     * what stops the scan at an unclosed `(` before the rest of the paragraph. A bare destination may not start
     * with `<`, so a leading `<` opens the first form and not the second. A bare destination admits a space, which
     * §6.3 refuses; see `docs/specs/xdls-doc-references.md` §9.
     *
     * TODO: Refuse an unescaped `<` inside a `<…>` destination, as §6.3 does. Today this function admits one, so
     * `[a](<u<v>)` is a link.
     */
    private fun destinationEnd(text: String, open: Int, end: Int): Int {
        var j = open + 1
        if (j < end && text[j] == '<') {
            j++
            while (j < end && text[j] != '>' && text[j] != '\n') {
                j += if (text[j] == '\\') 2 else 1
            }
            if (j >= end || text[j] != '>') return -1
            j++
        }
        // TODO: Refuse a space in a bare destination, and anything but a title in the tail after `>`.
        // CommonMark 0.31.2 §6.3 refuses both; see `docs/specs/xdls-doc-references.md` §9.
        var depth = 1
        while (j < end && text[j] != '\n') {
            when (text[j]) {
                '\\' -> j += 2
                '(' -> { depth++; j++ }
                ')' -> { depth--; j++; if (depth == 0) return j }
                else -> j++
            }
        }
        return -1
    }

    /**
     * The index just past the code span whose opening backtick run is at [at] (CommonMark 0.31.2 §6.1). When
     * no run of the same length closes it, the index is just past the opening run. An unmatched run is literal
     * text, and the scan resumes after it so that a later run can still open a span. Runs pair by length, so
     * `` ``a ` b`` `` holds a backtick.
     */
    internal fun spanEnd(text: String, at: Int, end: Int): Int {
        val run = runLength(text, at, end, '`')
        val close = closingRun(text, at + run, end, run)
        return if (close >= 0) close + run else at + run
    }

    private fun runLength(text: String, from: Int, end: Int, ch: Char): Int {
        var j = from
        while (j < end && text[j] == ch) j++
        return j - from
    }

    /** The index of the next backtick run of length [length] at or after [from], or -1. */
    private fun closingRun(text: String, from: Int, end: Int, length: Int): Int {
        var j = from
        while (j < end) {
            if (text[j] != '`') { j++; continue }
            val run = runLength(text, j, end, '`')
            if (run == length) return j
            j += run
        }
        return -1
    }

    /**
     * The fence that the line from [from] to before [end] opens, a run of three or more backticks or tildes, or null
     * (CommonMark 0.31.2 §4.5). A backtick fence's info string may hold no backtick, so a prose line such as
     * ```` ``` a ``` ```` is a code span, not a fence. A tilde fence's info string may hold one.
     */
    private fun fenceOpener(text: String, from: Int, end: Int): Fence? {
        var i = from
        while (i < end && text[i].isWhitespace()) i++
        if (i >= end) return null
        val ch = text[i]
        if (ch != '`' && ch != '~') return null
        val length = runLength(text, i, end, ch)
        if (length < 3) return null
        if (ch == '`') {
            for (j in i + length until end) if (text[j] == '`') return null
        }
        return Fence(ch, length)
    }

    /**
     * Whether the line from [from] to before [end] closes [fence]: the same character, at least as many of it, and
     * nothing else but whitespace (CommonMark 0.31.2 §4.5).
     */
    private fun closesFence(text: String, from: Int, end: Int, fence: Fence): Boolean {
        var lo = from
        while (lo < end && text[lo].isWhitespace()) lo++
        var hi = end
        while (hi > lo && text[hi - 1].isWhitespace()) hi--
        if (hi - lo < fence.length) return false
        for (j in lo until hi) if (text[j] != fence.char) return false
        return true
    }

    private fun isBlank(text: String, from: Int, end: Int): Boolean {
        for (j in from until end) if (!text[j].isWhitespace()) return false
        return true
    }
}
