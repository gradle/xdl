package xdl.lsp

/**
 * Line comments in both languages: their toggle on the selected lines, and their continuation when the user presses
 * Enter in a comment. The rules are in `docs/specs/editor-line-comments.md`.
 *
 * [toggle], [apply] and [mapOffset] have a copy, `org.xdl.ide.LineComments`, which keeps the same rule. A maintainer
 * changes the two together, with their tests.
 */
object LineComments {

    /** The replacement of the text from [start] to before [end] with [text]. */
    data class Edit(val start: Int, val end: Int, val text: String)

    private const val MARKER = "//"

    private const val DOC_MARKER = "///"

    /**
     * The edits that toggle the line comments of the lines that `[selStart, selEnd]` touches, by the rules of
     * `docs/specs/editor-line-comments.md` §1. They are ascending and do not overlap.
     *
     * TODO: Toggle no line inside a multi-line string (`r"…"`, or `"…"` with an escaped line break). Today this
     * function toggles it like any other line.
     */
    fun toggle(text: String, selStart: Int, selEnd: Int): List<Edit> {
        val first = lineStart(text, selStart)
        var last = lineStart(text, selEnd)
        val selectionEndsAtLineStart = selEnd > selStart && selEnd == last && last > first
        if (selectionEndsAtLineStart) last = lineStart(text, last - 1)
        val lines = lineStarts(text, first, last)
        val nonBlank = lines.filterNot { isBlankLine(text, it) }
        if (nonBlank.isNotEmpty() && nonBlank.all { isCommented(text, indentEnd(text, it)) }) {
            return nonBlank.map { s ->
                val at = indentEnd(text, s)
                Edit(at, uncommentEnd(text, at), "")
            }
        }
        val targets = nonBlank.ifEmpty { lines }
        val column = targets.minOf { indentEnd(text, it) - it }
        return targets.map { s ->
            val at = if (nonBlank.isEmpty()) indentEnd(text, s) else s + column
            Edit(at, at, "$MARKER ")
        }
    }

    /**
     * What the new line starts with, after its indent, when the user presses Enter at [caret], by the rules of
     * `docs/specs/editor-line-comments.md` §2, or null when [caret] is not past the slashes of a comment on its line.
     *
     * TODO: Continue no comment inside a multi-line string (`r"…"`, or `"…"` with an escaped line break). Today this
     * function continues a `//` in its content.
     *
     * @throws IndexOutOfBoundsException on the JVM, when [caret] is past the end of [text]. It does not throw when the
     *   last line holds a `//` comment with a character after its slashes and blanks.
     */
    fun continuation(text: String, caret: Int): String? {
        val start = lineStart(text, caret)
        val comment = commentStart(text, start, caret)
        if (comment < 0) return null
        var slashesEnd = comment
        while (slashesEnd < caret && text[slashesEnd] == '/') slashesEnd++
        val caretSplitsSlashes = slashesEnd < text.length && text[slashesEnd] == '/'
        if (caretSplitsSlashes) return null
        var blanksEnd = slashesEnd
        while (blanksEnd < caret && isBlank(text[blanksEnd])) blanksEnd++
        return text.substring(comment, blanksEnd)
    }

    /**
     * The offset of the first `//` outside a string literal on the line that starts at [start], before [limit], or -1.
     *
     * TODO: Read `r"` after a number literal as the opener of a raw string, as the lexers do. Today `a 5r"x\" // c`
     * reads as a regular string that the `\"` keeps open, and this function returns -1.
     *
     * @throws IndexOutOfBoundsException on the JVM:
     * - when [start] is negative and less than [limit];
     * - when [limit] is past the end of [text], and this function reads to that end. It does so on a last line with no
     *   `//` comment.
     */
    fun commentStart(text: String, start: Int, limit: Int): Int {
        var i = start
        while (i < limit && text[i] != '\n') {
            val c = text[i]
            when {
                c == '"' -> {
                    val raw = i > start && text[i - 1] == 'r' && (i - 1 == start || !isIdent(text[i - 2]))
                    i++
                    while (i < limit && text[i] != '"' && text[i] != '\n') i += if (!raw && text[i] == '\\') 2 else 1
                    i++
                }
                c == '/' && i + 1 < limit && text[i + 1] == '/' -> return i
                else -> i++
            }
        }
        return -1
    }

    /** [text] after [edits], which are ascending and do not overlap, as [toggle] returns them. */
    fun apply(text: String, edits: List<Edit>): String = buildString {
        var at = 0
        for (e in edits) { append(text, at, e.start); append(e.text); at = e.end }
        append(text, at, text.length)
    }

    /**
     * The offset that [offset] becomes after the ascending [edits]. Text inserted at [offset] goes after it when
     * [stickBefore] is true, and before it otherwise. A caller passes true for the start of a selection, so that the
     * selection covers the new marker. An offset inside removed text moves to the start of the removal.
     */
    fun mapOffset(offset: Int, edits: List<Edit>, stickBefore: Boolean): Int {
        var shift = 0
        for (e in edits) {
            when {
                isBefore(e, offset, stickBefore) -> shift += e.text.length - (e.end - e.start)
                e.start < offset -> return e.start + shift
                else -> break
            }
        }
        return offset + shift
    }

    /** Whether the line whose content, after its indent, starts at [at] is commented out. */
    private fun isCommented(text: String, at: Int): Boolean {
        if (!text.startsWith(MARKER, at)) return false
        var run = at
        while (run < text.length && text[run] == '/') run++
        return run - at != DOC_MARKER.length
    }

    /** The end of what an uncomment removes from the line content at [at]: its `//`, and one space after it if any. */
    private fun uncommentEnd(text: String, at: Int): Int {
        val markerEnd = at + MARKER.length
        return if (markerEnd < text.length && text[markerEnd] == ' ') markerEnd + 1 else markerEnd
    }

    /**
     * Whether [mapOffset] shifts [offset] by the change of length of [edit]. It does when [edit] ends before [offset],
     * or at it, unless [edit] inserts at [offset] while [stickBefore] is true.
     */
    private fun isBefore(edit: Edit, offset: Int, stickBefore: Boolean): Boolean =
        edit.end < offset || (edit.end == offset && !(stickBefore && edit.start == offset))

    /** The starts of the lines from the line that starts at [first] to the line that starts at [last]. */
    private fun lineStarts(text: String, first: Int, last: Int): List<Int> =
        generateSequence(first) { s -> lineEnd(text, s).takeIf { it < text.length && s < last }?.plus(1) }
            .takeWhile { it <= last }
            .toList()

    /** Whether the line that starts at [start] holds only blanks. */
    private fun isBlankLine(text: String, start: Int): Boolean = indentEnd(text, start) == lineEnd(text, start)

    private fun isIdent(c: Char) = c == '_' || c == '-' || c.isLetterOrDigit()

    private fun lineStart(text: String, offset: Int): Int = text.lastIndexOf('\n', offset - 1) + 1

    private fun lineEnd(text: String, start: Int): Int = text.indexOf('\n', start).let { if (it < 0) text.length else it }

    private fun indentEnd(text: String, start: Int): Int {
        var i = start
        while (i < text.length && isBlank(text[i])) i++
        return i
    }

    /** Whether [c] is a blank: a space or a tab. */
    private fun isBlank(c: Char): Boolean = c == ' ' || c == '\t'
}
