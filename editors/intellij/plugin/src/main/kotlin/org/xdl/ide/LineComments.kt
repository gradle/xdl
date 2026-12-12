package org.xdl.ide

/**
 * The toggle of the line comments in both languages, a copy of the toggle of `xdl.lsp.LineComments` in
 * `:xdl-lsp-core`. The rules are in `docs/specs/editor-line-comments.md` §1, and §3 names the copy.
 * The copy has only the toggle, since the language server continues a comment on Enter.
 *
 * Deliberate: a copy, and not a dependency on `:xdl-lsp-core`. Its reason is not recorded. A maintainer changes the
 * two copies together, with their tests.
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
