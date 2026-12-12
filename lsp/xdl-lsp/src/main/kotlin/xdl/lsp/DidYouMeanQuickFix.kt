package xdl.lsp

import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.TextEdit
import xdl.eval.DiagnosticCodes

/**
 * The quick fixes `Replace with '<candidate>'` of a diagnostic that suggests names, one for each candidate, which
 * replaces the range of the diagnostic. Two families give candidates:
 *
 * - [DiagnosticCodes.C_DID_YOU_MEAN], whose producers all give a [xdl.eval.DiagnosticData.Suggestions];
 * - [DiagnosticCodes.R_UNRESOLVED_REFERENCE], an unresolved type reference of a schema, whose
 *   [xdl.eval.DiagnosticData.UnresolvedReference] holds candidates beside the name.
 *
 * The range of either diagnostic is the text that a candidate replaces, and only the reading of the payload differs.
 * A name that is near a visible declaration, and declared in a package that the file does not import, gets this fix
 * and [AddImportQuickFix].
 */
internal object DidYouMeanQuickFix {

    fun actionsFor(uri: String, diagnostic: Diagnostic): List<CodeAction> {
        val suggestions = suggestionsFor(diagnostic)?.takeIf { it.isNotEmpty() } ?: return emptyList()
        return suggestions.map { suggestion ->
            RecordPropertyInsertion.quickFix("Replace with '$suggestion'", diagnostic, uri, TextEdit(diagnostic.range, suggestion))
        }
    }

    /** The candidates of [diagnostic], or null when it is of neither family or has no payload. */
    private fun suggestionsFor(diagnostic: Diagnostic): List<String>? = when {
        Diagnostics.isEvalDiagnostic(diagnostic, DiagnosticSeverity.Error, DiagnosticCodes.C_DID_YOU_MEAN) ->
            Diagnostics.readSuggestions(diagnostic.data)
        Diagnostics.isEvalDiagnostic(diagnostic, DiagnosticSeverity.Error, DiagnosticCodes.R_UNRESOLVED_REFERENCE) ->
            Diagnostics.readUnresolvedReferenceSuggestions(diagnostic.data)
        else -> null
    }
}
