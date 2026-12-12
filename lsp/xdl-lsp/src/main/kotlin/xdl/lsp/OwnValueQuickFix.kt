package xdl.lsp

import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import xdl.data.ast.ConfigFile
import xdl.eval.DiagnosticCodes
import xdl.eval.EffectiveComposedList
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectiveDefinition
import xdl.eval.EffectiveValue
import xdl.eval.ExtensibleScope
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedType
import xdl.eval.configSourceLiteral
import xdl.eval.declaredProperties
import xdl.text.SourceMap

/**
 * The quick fix `Own 'P': reset here` of a conflict of defaults at a use of a container property
 * ([DiagnosticCodes.C_DEFAULT_CONFLICT] or [DiagnosticCodes.C_DEFAULT_CONFLICT_LEAF]). It writes `P { reset [ … ] }`
 * for a list, or `P { reset [k: …] }` for a map. A `reset` of the configuration is an escape from such a conflict
 * (`docs/specs/composable-defaults-spec.md` §5.4). The fix offers its action whatever escapes the diagnostic names,
 * unlike [PlaneFlipQuickFix].
 *
 * The `reset` holds the elements that survive the fold, when the tree still holds the composed value
 * ([survivorsLiteral]). The tree holds it at a poisoned leaf of a map, and not at a whole poisoned cell, whose property
 * it leaves out. The `reset` is then empty, `[]` or `[:]` by the declared type of the property.
 *
 * The tree does not show whether the property is written in the configuration, since it leaves out a property whose
 * whole cell is poisoned. The fix reads the written property in the parsed configuration
 * ([RecordPropertyInsertion.findWrittenProperty]). It replaces the value written in the configuration, or inserts the
 * property ([RecordPropertyInsertion.insertProperty]).
 */
internal object OwnValueQuickFix {

    fun actionsFor(
        uri: String,
        diagnostic: Diagnostic,
        text: String,
        file: ConfigFile,
        sourceMap: SourceMap,
        definition: EffectiveDefinition,
    ): List<CodeAction> {
        if (!Diagnostics.isEvalDiagnostic(
                diagnostic, DiagnosticSeverity.Error,
                DiagnosticCodes.C_DEFAULT_CONFLICT, DiagnosticCodes.C_DEFAULT_CONFLICT_LEAF,
            )
        ) {
            return emptyList()
        }
        val info = Diagnostics.readConflictDiagnosticData(diagnostic.data) ?: return emptyList()

        val owner = RecordPropertyInsertion.ownerFor(definition, diagnostic, sourceMap) ?: return emptyList()
        val scope = owner.type as? ExtensibleScope ?: return emptyList()
        val declaredType = scope.declaredProperties.firstOrNull { it.name == info.property }?.type ?: return emptyList()
        // A conflict at a scalar has the same code, and `DefaultsConflictQuickFix` serves it. A `reset` applies only
        // to a list or a map.
        if (declaredType !is ResolvedList && declaredType !is ResolvedMap) return emptyList()

        val cachedValue = owner.properties.firstOrNull { it.name == info.property }?.value
        val literal = "{ reset " + survivorsLiteral(declaredType, cachedValue) + " }"

        val written = RecordPropertyInsertion.findWrittenProperty(file, owner.loc, owner.endLoc, info.property)
        val edit = if (written != null) {
            RecordPropertyInsertion.replaceSpan(uri, written.value.loc, written.value.endLoc, literal, sourceMap)
        } else {
            RecordPropertyInsertion.insertProperty(uri, owner, info.property, literal, text, sourceMap)
        } ?: return emptyList()

        return listOf(RecordPropertyInsertion.quickFix("Own '${info.property}': reset here", diagnostic, edit))
    }

    /**
     * The payload of the `reset`, the literal of the surviving elements of the composed [value]
     * ([configSourceLiteral]). It is the empty literal of [type] when there is no composed value or no literal of it.
     */
    private fun survivorsLiteral(type: ResolvedType, value: EffectiveValue?): String = when (value) {
        is EffectiveComposedList -> configSourceLiteral(value) ?: emptyLiteral(type)
        is EffectiveComposedMap -> configSourceLiteral(value) ?: emptyLiteral(type)
        else -> emptyLiteral(type)
    }

    private fun emptyLiteral(type: ResolvedType): String = if (type is ResolvedMap) "[:]" else "[]"
}
