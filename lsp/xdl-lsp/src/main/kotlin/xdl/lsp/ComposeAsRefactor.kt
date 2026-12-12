package xdl.lsp

import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.WorkspaceEdit
import xdl.data.ast.AnonymousBlock
import xdl.data.ast.ConfigFile
import xdl.data.ast.ListValue
import xdl.data.ast.MapValue
import xdl.data.ast.PropertyAssignment
import xdl.eval.EffectiveDefinition
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.eval.declaredProperties
import xdl.text.SourceMap

/**
 * The refactors "Compose as '<op>'" of a list or a map property whose written value is a literal that is not empty,
 * such as `tags ["a", "b"]`. The ops are `append` and `prepend` for a list, and `put` for a map. Each wraps the literal
 * in an op record, as `tags { append ["a", "b"] }`. A rule body takes them as a body of the configuration does, since
 * its properties are [PropertyAssignment]s of the same AST.
 *
 * Two lookups answer two questions:
 *
 * - the declared type, from the property of the tree at the cursor ([PropertyAtCursor]) and the declarations of its
 *   owner. The value in the tree is not always an [xdl.eval.EffectiveList] or an [xdl.eval.EffectiveMap]. A literal
 *   with other contributions is a composed value there, and a rule's literal an
 *   [xdl.eval.EffectiveContainerContribution];
 * - the written value and its text, from the [PropertyAssignment] at the cursor in the AST ([findWrittenPropertyAt]).
 *   An op record and an empty literal get no refactor.
 *
 * The two lookups must name the same property (`lookupsAgree`), as they do in a valid document, whose tree takes its
 * ranges from the AST. The edit puts the text of the value in the op record as written, a raw string, its spacing and
 * its lines included.
 */
internal object ComposeAsRefactor {

    fun actionsFor(
        uri: String,
        text: String,
        file: ConfigFile,
        sourceMap: SourceMap,
        definition: EffectiveDefinition,
        cursorOffset: Int,
    ): List<CodeAction> {
        val (prop, owner) = PropertyAtCursor.find(definition.record, cursorOffset) ?: return emptyList()
        val declaredType = owner.declaredProperties.firstOrNull { it.name == prop.name }?.type ?: return emptyList()
        val ops = when (declaredType) {
            is ResolvedList -> listOf("append", "prepend")
            is ResolvedMap -> listOf("put")
            else -> return emptyList()
        }

        val written = findWrittenPropertyAt(file, cursorOffset) ?: return emptyList()
        val lookupsAgree = written.name.name == prop.name
        if (!lookupsAgree) return emptyList()

        val value = written.value
        val nonEmpty = when (value) {
            is ListValue -> value.elements.isNotEmpty()
            is MapValue -> value.entries.isNotEmpty()
            else -> false // an op record, or another value
        }
        if (!nonEmpty) return emptyList()

        val original = text.substring(value.loc, value.endLoc)
        return ops.map { op -> composeAction(uri, op, value.loc, value.endLoc, original, sourceMap) }
    }

    private fun composeAction(
        uri: String,
        op: String,
        startOffset: Int,
        endOffset: Int,
        original: String,
        sourceMap: SourceMap,
    ): CodeAction {
        val edit: WorkspaceEdit =
            RecordPropertyInsertion.replaceSpan(uri, startOffset, endOffset, "{ $op $original }", sourceMap)
        return CodeAction("Compose as '$op'").apply {
            kind = CodeActionKind.RefactorRewrite
            this.edit = edit
        }
    }

    /**
     * The smallest [PropertyAssignment] of [file] whose range, from its name to the end of its value, holds [cursor]
     * ([AstWalk.findProperty]). It finds one in a `[default]` rule body too, a `NamedBlock` in a list.
     */
    private fun findWrittenPropertyAt(file: ConfigFile, cursor: Int): PropertyAssignment? =
        AstWalk.findProperty(file.bodies) { cursor in it.loc..<it.endLoc }
}
