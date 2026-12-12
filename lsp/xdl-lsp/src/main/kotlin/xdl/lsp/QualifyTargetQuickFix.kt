package xdl.lsp

import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.TextEdit
import xdl.eval.DiagnosticCodes

/**
 * The quick fixes `Qualify as '<qualified name>'` of an ambiguous head ([DiagnosticCodes.C_AMBIGUOUS_TARGET]), one for
 * each candidate of its payload ([xdl.eval.DiagnosticData.Suggestions]). Each replaces the range of the ambiguous
 * component with its candidate, which resolves there. A rule head and a top-level head give the same payload, and the
 * fix treats them alike.
 *
 * Deliberate: it is not part of [DidYouMeanQuickFix], though its edit is the same. Each candidate is a name that the
 * head matches, which the author chooses, and not a correction ([DiagnosticCodes.C_AMBIGUOUS_TARGET]). The fix has a
 * verb of its own for that.
 */
internal object QualifyTargetQuickFix {

    fun actionsFor(uri: String, diagnostic: Diagnostic): List<CodeAction> {
        if (!Diagnostics.isEvalDiagnostic(diagnostic, DiagnosticSeverity.Error, DiagnosticCodes.C_AMBIGUOUS_TARGET)) {
            return emptyList()
        }
        return Diagnostics.readSuggestions(diagnostic.data).orEmpty().map { qname ->
            RecordPropertyInsertion.quickFix("Qualify as '$qname'", diagnostic, uri, TextEdit(diagnostic.range, qname))
        }
    }
}
