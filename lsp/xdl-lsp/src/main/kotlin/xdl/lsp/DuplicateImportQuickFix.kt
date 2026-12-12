package xdl.lsp

import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import xdl.text.SourceMap

/**
 * The quick fix "Remove duplicate import" of the warning of an `import` written twice in a schema
 * (`RegistryBuilder.collectDuplicateImportWarnings` in `:xdl-eval`). The schema language reads a newline as a blank,
 * and several `import`s can share a line (`import c import a`). The fix deletes the `import` with its line, or with the
 * blanks next to it when it shares the line ([deleteRangeFor]).
 *
 * The warning has no code, and the fix matches the start of its message ([MESSAGE_PREFIX]). It tests the source and
 * the severity first ([Diagnostics.isEvalDiagnostic]), as for a code.
 *
 * TODO: Read a code of the warning in place of its message, when `:xdl-eval` gives the warning one. Today a change to
 * the wording of the message makes the fix offer nothing.
 */
internal object DuplicateImportQuickFix {

    private const val MESSAGE_PREFIX = "duplicate import of package"

    fun actionsFor(uri: String, diagnostic: Diagnostic, text: String): List<CodeAction> {
        if (!Diagnostics.isEvalDiagnostic(diagnostic, DiagnosticSeverity.Warning)) return emptyList()
        if (!Diagnostics.messageText(diagnostic).startsWith(MESSAGE_PREFIX)) return emptyList()
        val sourceMap = SourceMap.build(text)
        val start = sourceMap.offsetOfLspPosition(diagnostic.range.start)
        val end = sourceMap.offsetOfLspPosition(diagnostic.range.end)
        val deleteRange = deleteRangeFor(text, start, end, diagnostic.range.start.line, sourceMap)
        return listOf(
            RecordPropertyInsertion.quickFix("Remove duplicate import", diagnostic, uri, TextEdit(deleteRange, "")),
        )
    }

    /**
     * The range to delete for the `import` at [start] to [end] of [text], on the line [line]. When only blanks surround
     * it on its line, it is the line, its newline included. Otherwise it is the `import` with the run of blanks before
     * it, or after it when it opens the line. The deletion then leaves no double space.
     *
     * Deliberate: it does not delete a shared line, which would delete the other text on it too, or both `import`s of
     * `import a import a`.
     */
    private fun deleteRangeFor(text: String, start: Int, end: Int, line: Int, sourceMap: SourceMap): Range {
        val lineStart = text.lastIndexOf('\n', start - 1) + 1
        val nextNewline = text.indexOf('\n', end)
        val lineEnd = if (nextNewline >= 0) nextNewline else text.length
        val alone = text.substring(lineStart, start).isBlank() && text.substring(end, lineEnd).isBlank()
        if (alone) return Range(Position(line, 0), Position(line + 1, 0))

        var widenedStart = start
        while (widenedStart > lineStart && text[widenedStart - 1].isHorizontalWhitespace()) widenedStart--
        if (widenedStart < start) return Positions.rangeFor(widenedStart, end, sourceMap)

        var widenedEnd = end
        while (widenedEnd < lineEnd && text[widenedEnd].isHorizontalWhitespace()) widenedEnd++
        return Positions.rangeFor(start, widenedEnd, sourceMap)
    }

    private fun Char.isHorizontalWhitespace(): Boolean = this == ' ' || this == '\t'
}
