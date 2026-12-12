package xdl.lsp

import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import xdl.eval.DiagnosticCodes

/**
 * The quick fixes `Disambiguate as '<Branch>'` of an anonymous block that several record branches of a union match
 * ([DiagnosticCodes.C_AMBIGUOUS_UNION_BRANCH]), one for each branch of its payload
 * ([xdl.eval.DiagnosticData.AmbiguousBranches]). A branch is the simple name of a record, which a typed head selects.
 * The fix inserts `<Branch> ` before the `{`, at the start of the range of the diagnostic, and reads no tree or source
 * map.
 */
internal object UnionBranchQuickFix {

    fun actionsFor(uri: String, diagnostic: Diagnostic): List<CodeAction> {
        if (!Diagnostics.isEvalDiagnostic(diagnostic, DiagnosticSeverity.Error, DiagnosticCodes.C_AMBIGUOUS_UNION_BRANCH)) {
            return emptyList()
        }
        val branches = Diagnostics.readAmbiguousBranches(diagnostic.data)?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val at = Range(diagnostic.range.start, diagnostic.range.start)
        return branches.map { branch ->
            RecordPropertyInsertion.quickFix("Disambiguate as '$branch'", diagnostic, uri, TextEdit(at, "$branch "))
        }
    }
}
