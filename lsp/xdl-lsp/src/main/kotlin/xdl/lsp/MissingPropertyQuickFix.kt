package xdl.lsp

import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import xdl.eval.DiagnosticCodes
import xdl.eval.EffectiveDefinition
import xdl.eval.ExtensibleScope
import xdl.eval.declaredProperties
import xdl.text.SourceMap

/**
 * The quick fix "Add missing '<name>'" of a missing required property ([DiagnosticCodes.C_MISSING_PROPERTY]). It
 * inserts the property with its placeholder value as plain text ([ValueSnippets.toPlainText]), the text that the
 * completion item gives when every placeholder keeps its default. [RecordPropertyInsertion] places the line in the
 * body.
 */
internal object MissingPropertyQuickFix {

    fun actionsFor(
        uri: String,
        diagnostic: Diagnostic,
        text: String,
        sourceMap: SourceMap,
        definition: EffectiveDefinition,
    ): List<CodeAction> {
        val propName = extractPropertyName(diagnostic) ?: return emptyList()
        val owner = RecordPropertyInsertion.ownerFor(definition, diagnostic, sourceMap) ?: return emptyList()
        val scope = owner.type as? ExtensibleScope ?: return emptyList()
        val prop = scope.declaredProperties.firstOrNull { it.name == propName } ?: return emptyList()

        val plainValue = ValueSnippets.toPlainText(ValueSnippets.forResolvedType(prop.type))
        val edit = RecordPropertyInsertion.insertProperty(uri, owner, propName, plainValue, text, sourceMap) ?: return emptyList()
        return listOf(RecordPropertyInsertion.quickFix("Add missing '$propName'", diagnostic, edit))
    }

    /**
     * The quick fixes of the missing properties of the record at [cursorOffset], from [candidates]. These are the
     * cached diagnostics of the document that the client did not send with the request. The error of an anonymous
     * record has the range of its `{…}`, which a client does not send for a cursor on the name of `r {}`.
     *
     * A record takes a cursor from its head, the name of its property or the block name of its extension, to its
     * closing brace ([RecordPropertyInsertion.headStartFor]). A top-level body and an element of a list or a map take
     * their own range. Only the innermost record at the cursor gives fixes, one for each of its missing properties.
     */
    fun cursorActionsFor(
        uri: String,
        candidates: List<Diagnostic>,
        text: String,
        sourceMap: SourceMap,
        definition: EffectiveDefinition,
        cursorOffset: Int,
    ): List<CodeAction> {
        val hits = candidates.mapNotNull { diag ->
            if (extractPropertyName(diag) == null) return@mapNotNull null
            val diagStart = sourceMap.offsetOfLspPosition(diag.range.start)
            val diagEnd = sourceMap.offsetOfLspPosition(diag.range.end)
            val target = RecordPropertyInsertion.findRecordByRange(definition.record, diagStart, diagEnd)
                ?: return@mapNotNull null
            val spanStart = RecordPropertyInsertion.headStartFor(definition.record, target.loc, target.endLoc)
            if (cursorOffset !in spanStart..target.endLoc) null else Hit(diag, spanStart, target.endLoc)
        }
        val innermost = hits.minByOrNull { it.span } ?: return emptyList()
        return hits.filter { it.start == innermost.start && it.end == innermost.end }
            .flatMap { actionsFor(uri, it.diagnostic, text, sourceMap, definition) }
    }

    private class Hit(val diagnostic: Diagnostic, val start: Int, val end: Int) {
        val span: Int get() = end - start
    }

    /**
     * The name of the property that [diagnostic] reports missing, or null when it is not a
     * [DiagnosticCodes.C_MISSING_PROPERTY] error with a payload.
     */
    private fun extractPropertyName(diagnostic: Diagnostic): String? {
        if (!Diagnostics.isEvalDiagnostic(diagnostic, DiagnosticSeverity.Error, DiagnosticCodes.C_MISSING_PROPERTY)) return null
        return Diagnostics.readMissingProperty(diagnostic.data)?.property
    }
}
