package xdl.lsp

import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.TextEdit
import xdl.eval.DiagnosticCodes
import xdl.text.SourceMap

/**
 * The quick fix of the warning [DiagnosticCodes.W_COMPOSE_NONEMPTY_EMPTY_SEED] on a `[]` or a `[:]` written in
 * the configuration over a cell to which other contributions still add elements
 * (`docs/specs/composable-defaults-spec.md` §4). It replaces the literal with `{ reset [] }` or `{ reset [:] }`, the
 * escape that the warning names, which empties the value. The range of the warning is the literal. The fix checks
 * that the text there is still `[]` or `[:]`, so that it never replaces other text of a document that changed since.
 */
internal object EmptySeedQuickFix {

    fun actionsFor(
        uri: String,
        diagnostic: Diagnostic,
        text: String,
        sourceMap: SourceMap,
    ): List<CodeAction> {
        if (!Diagnostics.isEvalDiagnostic(diagnostic, DiagnosticSeverity.Warning, DiagnosticCodes.W_COMPOSE_NONEMPTY_EMPTY_SEED)) {
            return emptyList()
        }

        val start = sourceMap.offsetOfLspPosition(diagnostic.range.start)
        val end = sourceMap.offsetOfLspPosition(diagnostic.range.end)
        if (start < 0 || end < start || end > text.length) return emptyList()
        val replacement = when (text.substring(start, end)) {
            "[]" -> "{ reset [] }"
            "[:]" -> "{ reset [:] }"
            else -> return emptyList()
        }
        return listOf(
            RecordPropertyInsertion.quickFix("Convert to '$replacement'", diagnostic, uri, TextEdit(diagnostic.range, replacement)),
        )
    }
}
