package xdl.lsp

import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.TextEdit
import xdl.eval.DiagnosticCodes
import xdl.text.SourceMap

/**
 * The quick fix "Remove redundant default" of the warning [DiagnosticCodes.W_DEFAULT_REDUNDANT]. A rule repeats an
 * equal contribution of its contributor at the same specificity (`docs/specs/composable-defaults-spec.md` §12.6). The
 * value resolves without it, and the fix deletes it in the document of the defaults. That document, such as a settings
 * script, a project script or a plugin descriptor, has the code actions of any `.xdl` document.
 *
 * The range of the warning is the repeated assignment, and not its rule (§12.6). The fix widens it over the separator
 * next to it ([widenRedundantDeletion]).
 */
internal object RedundantDefaultQuickFix {

    fun actionsFor(
        uri: String,
        diagnostic: Diagnostic,
        text: String,
        sourceMap: SourceMap,
    ): List<CodeAction> {
        if (!Diagnostics.isEvalDiagnostic(diagnostic, DiagnosticSeverity.Warning, DiagnosticCodes.W_DEFAULT_REDUNDANT)) {
            return emptyList()
        }
        val loc = sourceMap.offsetOfLspPosition(diagnostic.range.start)
        val endLoc = sourceMap.offsetOfLspPosition(diagnostic.range.end)
        if (loc < 0 || endLoc < loc || endLoc > text.length) return emptyList()
        val (start, end) = widenRedundantDeletion(text, loc, endLoc)
        val range = Positions.rangeFor(start, end, sourceMap)
        return listOf(
            RecordPropertyInsertion.quickFix("Remove redundant default", diagnostic, uri, TextEdit(range, "")),
        )
    }
}

/**
 * The range to delete for the repeated assignment at [loc] to [endLoc] of [text], which leaves clean text. Three shapes
 * widen it, in order:
 *
 * - the only text on its line: the line, its indentation and its newline included, so that no blank line is left;
 * - followed by a comma, as `a 1` in `{ a 1, b 2 }`: the comma and the blanks after it too;
 * - between two spaces, as in `Head { prop value }`: one space after it too, so that `Head { }` is left.
 *
 * Any other shape, such as `Head{prop value}`, leaves clean text with no widening.
 */
internal fun widenRedundantDeletion(text: String, loc: Int, endLoc: Int): Pair<Int, Int> {
    val lineStart = (text.lastIndexOf('\n', loc - 1) + 1).coerceAtLeast(0)
    val nextNewline = text.indexOf('\n', endLoc)
    val lineEnd = if (nextNewline == -1) text.length else nextNewline
    val beforeOnLine = text.substring(lineStart, loc)
    val afterOnLine = text.substring(endLoc, lineEnd)
    if (beforeOnLine.isBlank() && afterOnLine.isBlank()) {
        val end = if (nextNewline == -1) lineEnd else nextNewline + 1
        return lineStart to end
    }
    var end = endLoc
    if (end < text.length && text[end] == ',') {
        end++
        while (end < text.length && (text[end] == ' ' || text[end] == '\t')) end++
    } else if (loc > 0 && text[loc - 1] == ' ' && end < text.length && text[end] == ' ') {
        end++
    }
    return loc to end
}
