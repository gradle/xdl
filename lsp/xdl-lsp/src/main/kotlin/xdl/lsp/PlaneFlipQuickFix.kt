package xdl.lsp

import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.TextEdit
import xdl.data.ast.AnonymousBlock
import xdl.data.ast.ConfigFile
import xdl.data.ast.PropertyAssignment
import xdl.eval.DiagnosticCodes
import xdl.eval.DiagnosticEscapes
import xdl.eval.EffectiveDefinition
import xdl.text.SourceMap

/**
 * The quick fix `Flip 'append' to 'prepend'`, or the reverse, of a conflict of defaults at a use whose escapes name the
 * opposite plane ([DiagnosticEscapes.OPPOSITE_PLANE], `docs/specs/composable-defaults-spec.md` §5.4). Two `append`s or
 * two `prepend`s that conflict commute when one of them moves to the other plane. The fix moves the op of the
 * configuration, and offers nothing when no op record for the property is written in the configuration. A rule's op
 * belongs to the author of the defaults, in the document of the rule, and no fix edits it.
 *
 * It finds the op in the parsed configuration ([RecordPropertyInsertion.findWrittenProperty]), since the tree leaves
 * the poisoned property out. The op record must hold one `append` and no `prepend`, or the reverse, and any other shape
 * gives no fix. The fix replaces the name of the op, and leaves its payload as it is.
 */
internal object PlaneFlipQuickFix {

    fun actionsFor(
        uri: String,
        diagnostic: Diagnostic,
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
        if (DiagnosticEscapes.OPPOSITE_PLANE !in info.escapes) return emptyList()

        val owner = RecordPropertyInsertion.ownerFor(definition, diagnostic, sourceMap) ?: return emptyList()
        val written = RecordPropertyInsertion.findWrittenProperty(file, owner.loc, owner.endLoc, info.property) ?: return emptyList()
        val opRecord = written.value as? AnonymousBlock ?: return emptyList()
        val (from, to) = pickFlip(opRecord) ?: return emptyList()

        val range = Positions.rangeFor(from.name.loc, from.name.endLoc, sourceMap)
        return listOf(
            RecordPropertyInsertion.quickFix("Flip '${from.name.name}' to '$to'", diagnostic, uri, TextEdit(range, to)),
        )
    }

    /** The `append` or the `prepend` of [opRecord] to flip, with the name of the other plane. */
    private fun pickFlip(opRecord: AnonymousBlock): Pair<PropertyAssignment, String>? {
        val appends = opRecord.properties.filter { it.name.name == "append" }
        val prepends = opRecord.properties.filter { it.name.name == "prepend" }
        return when {
            appends.size == 1 && prepends.isEmpty() -> appends[0] to "prepend"
            prepends.size == 1 && appends.isEmpty() -> prepends[0] to "append"
            else -> null
        }
    }
}
