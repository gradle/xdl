package xdl.lsp

import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit

/**
 * The answer to `textDocument/onTypeFormatting` in an `.xdl`/`.xdls` file. It indents the new line
 * after Enter, and the line of a closer after `}` or `]`. See `docs/specs/intellij-lsp4ij-plugin.md`
 * §4.5. After Enter in a `//` or `///` comment, it continues the comment on the new line instead
 * (`docs/specs/editor-line-comments.md` §2). It reads only the text, so the server answers it from the
 * text that the client sent, with no wait.
 *
 * The indent of a line is the indent of the previous non-blank line, one [UNIT] deeper when that line
 * leaves a `{` or `[` open. It is one [UNIT] less when the line starts with a `}` or `]` that closes a
 * block opened further up. A bracket in a string or after a `//` comment opens nothing.
 */
internal object OnTypeIndent {

    /** One indent level: the two spaces of the canonical formatter. */
    const val UNIT = "  "

    /** What Enter types. */
    private const val ENTER = "\n"

    /** The characters after which the client sends the request. Enter is the first. */
    val TRIGGERS = listOf(ENTER, "}", "]")

    /**
     * The edits for [typed] at [position] in [text]. [position] is the caret after the character went
     * in. Enter between an opener and its closer gives the caret a line of its own and moves the closer
     * to the next line.
     *
     * The edits are in reverse document order. LSP4IJ moves the caret by each edit that starts at or
     * before it, measured on the text before any edit. In this order, the edits after the caret leave it
     * where it is. The indent before it then puts it at the end of the new indent.
     */
    fun edits(text: String, position: Position, typed: String): List<TextEdit> {
        val lineStart = lineStartOfLine(text, position.line) ?: return emptyList()
        val caret = minOf(lineStart + position.character, lineEnd(text, lineStart))
        val indentEnd = lineStart + leadingWhitespace(text, lineStart).length
        val first = text.getOrNull(indentEnd)?.takeIf { it != '\n' }
        if (typed != ENTER && first?.toString() != typed) return emptyList()
        if (typed == ENTER) commentContinuation(text, lineStart, caret, indentEnd)?.let { return listOf(it) }
        val indent = indentAt(text, lineStart)
        val edits = mutableListOf<TextEdit>()
        val previous = previousNonBlankLine(text, lineStart)
        val split = typed == ENTER && first != null && first in CLOSERS && caret <= indentEnd &&
            previous != null && unmatchedOpeners(previous) > 0
        if (split) {
            // The closer goes to the next line at `indent`, and the caret line gets one level more.
            edits += TextEdit(rangeOf(text, indentEnd + 1, indentEnd + 1), "\n$indent$first")
            edits += TextEdit(rangeOf(text, indentEnd, indentEnd + 1), "")
            edits += TextEdit(rangeOf(text, lineStart, indentEnd), indent + UNIT)
        } else if (text.substring(lineStart, indentEnd) != indent) {
            edits += TextEdit(rangeOf(text, lineStart, indentEnd), indent)
        }
        return edits
    }

    /**
     * The edit that continues a comment of the previous line on the new line at [lineStart], or null.
     * The comment is continued when the caret was past its slashes before Enter ([LineComments.continuation]).
     * The new line then starts with the indent of the previous line and the comment's marker. The edit also
     * removes the blanks that the client indented the line with, and the leading blanks of the text that
     * Enter moved down. The caret is between the two, so LSP4IJ puts it after the marker.
     */
    private fun commentContinuation(text: String, lineStart: Int, caret: Int, indentEnd: Int): TextEdit? {
        if (lineStart == 0 || caret > indentEnd) return null
        // The line before Enter is the previous line, then the text that Enter moved down, from the caret.
        val before = text.substring(0, lineStart - 1) + text.substring(caret)
        val marker = LineComments.continuation(before, lineStart - 1) ?: return null
        val previousStart = lineStartOf(text, lineStart - 1)
        return TextEdit(rangeOf(text, lineStart, indentEnd), leadingWhitespace(text, previousStart) + marker)
    }

    /** The indent of the line of [text] that contains [offset]: the leading whitespace for that line. */
    fun indentAt(text: CharSequence, offset: Int): String {
        val lineStart = lineStartOf(text, offset)
        val previous = previousNonBlankLine(text, lineStart) ?: return ""
        val previousIndent = leadingWhitespace(previous, 0)
        val closesBlock = firstNonBlank(text, lineStart)?.let { it in CLOSERS } == true
        return when {
            unmatchedOpeners(previous) > 0 -> if (closesBlock) previousIndent else previousIndent + UNIT
            closesBlock -> oneLevelOut(previousIndent)
            else -> previousIndent
        }
    }

    /**
     * The number of `{` and `[` that [line] opens and does not close. A closer with no opener before it
     * on the line, as in `} else {`, counts for nothing, since the line is indented at that outer level.
     */
    fun unmatchedOpeners(line: CharSequence): Int {
        var depth = 0
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '"' -> i = endOfString(line, i, raw = opensRawString(line, i))
                c == '/' && i + 1 < line.length && line[i + 1] == '/' -> return depth
                c in OPENERS -> depth++
                c in CLOSERS && depth > 0 -> depth--
            }
            i++
        }
        return depth
    }

    /** The index of the closing quote of the string opened at [quote], or the end of [line] if it never closes. */
    private fun endOfString(line: CharSequence, quote: Int, raw: Boolean): Int {
        var i = quote + 1
        while (i < line.length) {
            when (line[i]) {
                '\\' -> if (!raw) i++
                '"' -> return i
            }
            i++
        }
        return line.length
    }

    /** Whether the quote at [quote] opens a raw string, with an `r` right before it that does not end an identifier. */
    private fun opensRawString(line: CharSequence, quote: Int): Boolean =
        quote > 0 && line[quote - 1] == 'r' && (quote < 2 || !isIdentifierChar(line[quote - 2]))

    private fun isIdentifierChar(c: Char) = c.isLetterOrDigit() || c == '_' || c == '-'

    /** The offset where line [line] (0-based) starts, or null when [text] has fewer lines. */
    private fun lineStartOfLine(text: CharSequence, line: Int): Int? {
        var start = 0
        repeat(line) {
            val newline = text.indexOf('\n', start)
            if (newline < 0) return null
            start = newline + 1
        }
        return start
    }

    private fun lineStartOf(text: CharSequence, offset: Int): Int {
        var i = minOf(offset, text.length)
        while (i > 0 && text[i - 1] != '\n') i--
        return i
    }

    private fun lineEnd(text: CharSequence, lineStart: Int): Int =
        text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }

    private fun previousNonBlankLine(text: CharSequence, lineStart: Int): CharSequence? {
        var end = lineStart
        while (end > 0) {
            val start = lineStartOf(text, end - 1)
            val line = text.subSequence(start, end - 1)
            if (line.isNotBlank()) return line
            end = start
        }
        return null
    }

    private fun leadingWhitespace(text: CharSequence, from: Int): String {
        var i = from
        while (i < text.length && (text[i] == ' ' || text[i] == '\t')) i++
        return text.subSequence(from, i).toString()
    }

    private fun firstNonBlank(text: CharSequence, lineStart: Int): Char? {
        var i = lineStart
        while (i < text.length && text[i] != '\n') {
            if (text[i] != ' ' && text[i] != '\t') return text[i]
            i++
        }
        return null
    }

    private fun oneLevelOut(indent: String): String = when {
        indent.endsWith(UNIT) -> indent.dropLast(UNIT.length)
        indent.endsWith("\t") -> indent.dropLast(1)
        else -> ""
    }

    private fun rangeOf(text: CharSequence, start: Int, end: Int): Range =
        Range(positionOf(text, start), positionOf(text, end))

    private fun positionOf(text: CharSequence, offset: Int): Position {
        val lineStart = lineStartOf(text, offset)
        var line = 0
        for (i in 0 until lineStart) if (text[i] == '\n') line++
        return Position(line, offset - lineStart)
    }

    private const val OPENERS = "{["
    private const val CLOSERS = "}]"
}
