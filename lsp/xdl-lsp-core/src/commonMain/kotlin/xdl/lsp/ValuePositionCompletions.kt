package xdl.lsp

import xdl.lsp.protocol.*
import xdl.eval.PrimitiveKind
import xdl.eval.QName
import xdl.eval.ResolvedComparison
import xdl.eval.ResolvedComparisonOp
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedPrimitive
import xdl.eval.ResolvedProperty
import xdl.eval.ResolvedRangeMembership
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRefinement
import xdl.eval.ResolvedSetMembership
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion
import xdl.eval.SchemaRegistry
import xdl.eval.renderResolvedLiteral
import xdl.eval.renderTypeName
import xdl.schema.ast.DocComment

/**
 * The items at a value position, from the resolved type of the value ([forResolvedType]). Each item carries its
 * documentation, for the reason at [Completions].
 *
 * - A `Bool`, a refinement by set membership, or a refinement by `==` gives one plain item per value, such as `true`,
 *   `:on`, `"bronze"` or `1`.
 * - Another primitive, or another refinement, gives one snippet labeled by the type, with a placeholder. The range
 *   membership of a number puts its lower bound in the placeholder.
 * - A record gives one snippet of a block that lists its required properties ([recordScaffold]). The block has a
 *   typed head when [needsTypedHead] is true, and is anonymous otherwise.
 * - A union gives the items of each branch.
 * - A list or a map gives a snippet of its literal, `[$1]` or `[:]` ([ValueSnippets.EMPTY_MAP]), labeled by the type,
 *   and the op records of [OpRecordCompletions.forContainerValuePosition].
 *
 * A container offers its op records only when it is the type of the value, and not a branch of a union. The evaluator
 * reads an op record wherever a list or a map is the expected type. At a union, an op record is an error, since the
 * evaluator matches an anonymous block there only to a record branch (`selectUnionRecordBranch` in `EvaluatorImpl.kt`).
 *
 * [forResolvedType] sorts the items by label. A literal comes before the op names, since `[` sorts before a lowercase
 * letter.
 */
object ValuePositionCompletions {

    fun forResolvedType(
        type: ResolvedType,
        registry: SchemaRegistry,
        index: SchemaIndex = SchemaIndex.EMPTY,
    ): List<CompletionItem> {
        val items = mutableListOf<CompletionItem>()
        collect(type, items, registry = registry, index = index)
        return items.sortedBy { it.label }
    }

    /**
     * Adds the items of [type] to [out]. When [type] is a branch of a union, [enclosingUnion] is that union and
     * [branchDocs] are the `///` of the branch.
     */
    private fun collect(
        type: ResolvedType,
        out: MutableList<CompletionItem>,
        registry: SchemaRegistry,
        index: SchemaIndex,
        branchDocs: List<DocComment> = emptyList(),
        enclosingUnion: ResolvedUnion? = null,
    ) {
        when (type) {
            is ResolvedPrimitive -> primitiveItems(type, out, branchDocs)
            is ResolvedRefinement -> refinementItems(type, out, branchDocs, index)
            is ResolvedUnion -> for ((i, branch) in type.branches.withIndex()) {
                collect(
                    branch, out, registry, index,
                    branchDocs = type.branchDocs.getOrNull(i).orEmpty(),
                    enclosingUnion = type,
                )
            }
            is ResolvedRecord -> out += recordItem(type, branchDocs, index, registry, enclosingUnion)
            is ResolvedList -> containerItems(type, ValueSnippets.listPlaceholder(1), out, branchDocs, enclosingUnion)
            is ResolvedMap -> containerItems(type, ValueSnippets.EMPTY_MAP, out, branchDocs, enclosingUnion)
            else -> Unit
        }
    }

    /**
     * The items of a list or a map [type]: its literal [literal], and its op records unless it is a branch of
     * [enclosingUnion] (see [ValuePositionCompletions]).
     */
    private fun containerItems(
        type: ResolvedType,
        literal: String,
        out: MutableList<CompletionItem>,
        branchDocs: List<DocComment>,
        enclosingUnion: ResolvedUnion?,
    ) {
        out += snippetItem(renderTypeName(type), literal).withDocs(branchDocs)
        if (enclosingUnion == null) {
            out += OpRecordCompletions.forContainerValuePosition(type)
        }
    }

    // region Scalars
    private fun primitiveItems(type: ResolvedPrimitive, out: MutableList<CompletionItem>, branchDocs: List<DocComment>) {
        when (type.kind) {
            PrimitiveKind.Bool -> {
                out += plainItem("true").withDocs(branchDocs)
                out += plainItem("false").withDocs(branchDocs)
            }
            else -> out += snippetItem(
                type.kind.name,
                ValueSnippets.primitivePlaceholder(type.kind, tabStop = 1, stringForm = ValueSnippets.StringForm.Cursor),
            ).withDocs(branchDocs)
        }
    }

    private fun refinementItems(type: ResolvedRefinement, out: MutableList<CompletionItem>, branchDocs: List<DocComment>, index: SchemaIndex) {
        // The snippet of a predicate that gives neither one value nor a range, a placeholder of the base type.
        fun baseSnippet() = refinementSnippetItem(
            type,
            ValueSnippets.primitivePlaceholder(type.base.kind, tabStop = 1, stringForm = ValueSnippets.StringForm.Cursor),
            branchDocs,
            index,
        )
        when (val pred = type.predicate) {
            is ResolvedSetMembership -> pred.values.forEach {
                out += plainItem(renderResolvedLiteral(it)).withDocs(branchDocs)
            }
            is ResolvedComparison ->
                if (pred.op == ResolvedComparisonOp.EQ) {
                    out += plainItem(renderResolvedLiteral(pred.value)).withDocs(branchDocs)
                } else {
                    out += baseSnippet()
                }
            is ResolvedRangeMembership -> out += refinementSnippetItem(
                type,
                ValueSnippets.rangeAwarePlaceholder(type.base.kind, pred, tabStop = 1),
                branchDocs,
                index,
            )
            else -> out += baseSnippet()
        }
    }

    private fun refinementSnippetItem(type: ResolvedRefinement, body: String, branchDocs: List<DocComment>, index: SchemaIndex): CompletionItem =
        snippetItem(type.aliasName.last, body).withDocs(branchOrDeclDocs(branchDocs, type.aliasName, index))
    // endregion

    // region Records
    /**
     * The value item of [record], which inserts its scaffold, with its typed head when [needsTypedHead] is true. Its
     * label is the simple name of the record, with a head or not, so that a typed prefix of the name matches the item.
     * A client filters by the label an item that has no `filterText`.
     */
    private fun recordItem(
        record: ResolvedRecord,
        branchDocs: List<DocComment>,
        index: SchemaIndex,
        registry: SchemaRegistry,
        enclosingUnion: ResolvedUnion?,
    ): CompletionItem {
        val scaffold = recordScaffold(record)
        val name = record.qname.last
        val body = if (needsTypedHead(record, registry, enclosingUnion)) "$name $scaffold" else scaffold
        return snippetItem(name, body).withDocs(branchOrDeclDocs(branchDocs, record.qname, index))
    }

    /**
     * The item of the record branch [branch] of [union] with its typed head. A dotted partial
     * ([CompletionContext.QualifiedPartial]) such as `u a.|` gets it for each branch of the package typed. The scaffold
     * always has the head, whatever [needsTypedHead] returns, since the author is writing a typed head there. The label
     * is the simple name of the record, the segment that the item writes after the dot.
     */
    fun typedHeadItem(
        union: ResolvedUnion,
        branch: ResolvedRecord,
        index: SchemaIndex = SchemaIndex.EMPTY,
    ): CompletionItem {
        val name = branch.qname.last
        val branchDocs = union.branchDocs.getOrNull(union.branches.indexOfFirst { it === branch }).orEmpty()
        return snippetItem(name, "$name ${recordScaffold(branch)}")
            .withDocs(branchOrDeclDocs(branchDocs, branch.qname, index))
    }

    /**
     * Whether the scaffold of [record], a branch of [enclosingUnion], has the typed head `Branch { … }`, and is not an
     * anonymous block.
     *
     * The default scaffold is anonymous, as an author writes a union value whose structure is not ambiguous
     * (`README.md`, "Typed Record Definition"). But the author chose this branch by name, and the scaffold writes only
     * its required properties. When another record branch accepts those keys too, the evaluator rejects the anonymous
     * block (`ambiguous record value matches branches [...]`), and the text no longer names the branch chosen. The
     * head keeps it.
     *
     * A branch accepts the keys by [SchemaRegistry.recordBranchAcceptsKeys], the test of structural inference, which
     * counts the block names of the extensions too. A record that is not a branch, as at a record-typed property, has
     * no [enclosingUnion] and gets no head.
     */
    private fun needsTypedHead(
        record: ResolvedRecord,
        registry: SchemaRegistry,
        enclosingUnion: ResolvedUnion?,
    ): Boolean {
        if (enclosingUnion == null) return false
        val keys = requiredProperties(record).mapTo(mutableSetOf()) { it.name }
        return enclosingUnion.branches.any { branch ->
            branch is ResolvedRecord && branch !== record && registry.recordBranchAcceptsKeys(keys, branch)
        }
    }

    /** The properties that [recordScaffold] writes, the keys that [needsTypedHead] tests the other branches with. */
    private fun requiredProperties(record: ResolvedRecord): List<ResolvedProperty> =
        record.properties.filter { !it.optional && it.default == null }

    /**
     * The anonymous block of [record] that lists its [requiredProperties], each with a placeholder of
     * [propertyPlaceholder]. Each placeholder but that of a map, `[:]`, has a tab stop of its own.
     */
    private fun recordScaffold(record: ResolvedRecord): String {
        val required = requiredProperties(record)
        if (required.isEmpty()) return "{}"
        var tabStop = 0
        if (required.size == 1) {
            val p = required.single()
            return "{ ${p.name} ${propertyPlaceholder(p, ++tabStop)} }"
        }
        val sb = StringBuilder("{\n")
        for (p in required) {
            sb.append("  ").append(p.name).append(' ')
                .append(propertyPlaceholder(p, ++tabStop)).append('\n')
        }
        sb.append('}')
        return sb.toString()
    }

    /**
     * The placeholder of [prop] in a scaffold, at the tab stop [tabStop].
     *
     * Deliberate: a record-typed property gets a bare tab stop, and not the scaffold of its record. The scaffold of a
     * record that reaches itself, such as `record A { b: B }` with `record B { a: A }`, would not end.
     */
    private fun propertyPlaceholder(prop: ResolvedProperty, tabStop: Int): String =
        when (val type = prop.type) {
            is ResolvedPrimitive ->
                ValueSnippets.primitivePlaceholder(type.kind, tabStop, ValueSnippets.StringForm.Cursor)
            is ResolvedRefinement -> when (val pred = type.predicate) {
                is ResolvedSetMembership -> ValueSnippets.setChoicePlaceholder(type.base.kind, pred.values, tabStop)
                is ResolvedRangeMembership -> ValueSnippets.rangeAwarePlaceholder(type.base.kind, pred, tabStop)
                else -> ValueSnippets.primitivePlaceholder(type.base.kind, tabStop, ValueSnippets.StringForm.Cursor)
            }
            is ResolvedRecord -> "\$$tabStop"
            is ResolvedList -> ValueSnippets.listPlaceholder(tabStop)
            is ResolvedMap -> ValueSnippets.EMPTY_MAP
            else -> "\$$tabStop"
        }
    // endregion

    // region Item builders
    private fun CompletionItem.withDocs(docs: List<DocComment>): CompletionItem = also {
        if (docs.isNotEmpty()) applyDocs(docs)
    }

    /** The documentation of a value item: the `///` of its union branch, [branchDocs], or else that of [qname]. */
    private fun branchOrDeclDocs(branchDocs: List<DocComment>, qname: QName, index: SchemaIndex): List<DocComment> =
        branchDocs.ifEmpty { SchemaDecls.docsForQName(index, qname) }

    private fun valueItem(label: String, body: String, format: InsertTextFormat): CompletionItem =
        CompletionItem(label).apply {
            kind = CompletionItemKind.Value
            insertText = body
            insertTextFormat = format
        }

    private fun plainItem(literal: String): CompletionItem =
        valueItem(literal, literal, InsertTextFormat.PlainText)

    private fun snippetItem(label: String, body: String): CompletionItem =
        valueItem(label, body, InsertTextFormat.Snippet)
    // endregion
}
