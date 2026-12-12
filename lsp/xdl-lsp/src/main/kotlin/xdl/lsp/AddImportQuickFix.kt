package xdl.lsp

import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import xdl.eval.DiagnosticCodes

/**
 * The quick fix "Add import <pkg>" of an unresolved type name of a schema ([DiagnosticCodes.R_UNRESOLVED_REFERENCE]),
 * when one declaration of another package has that name ([xdl.eval.DiagnosticData.UnresolvedReference]). It writes the
 * `import` of that package, when the file does not import it already.
 *
 * It offers nothing for a name that several packages declare, which an import would leave ambiguous. Nor does it for
 * a qualified name, which no import resolves. [SchemaIndex.findAnyBySimpleName] gives null for both, except in the
 * case of its TODO.
 */
internal object AddImportQuickFix {

    fun actionsFor(
        uri: String,
        diagnostic: Diagnostic,
        index: SchemaIndex,
        text: String,
    ): List<CodeAction> {
        if (!Diagnostics.isEvalDiagnostic(diagnostic, DiagnosticSeverity.Error, DiagnosticCodes.R_UNRESOLVED_REFERENCE)) {
            return emptyList()
        }
        val simpleName = Diagnostics.readUnresolvedReference(diagnostic.data) ?: return emptyList()
        val indexed = index.findAnyBySimpleName(simpleName) ?: return emptyList()
        val pkg = SchemaDecls.packageOf(indexed.qname) ?: return emptyList() // null in the empty package
        val ctx = SchemaEditContext.from(text)
        if (!ctx.isForeign(pkg) || ctx.isImported(pkg)) return emptyList()
        return listOf(RecordPropertyInsertion.quickFix("Add import $pkg", diagnostic, uri, ctx.importEdit(pkg)))
    }
}
