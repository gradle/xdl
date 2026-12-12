package xdl.lsp

import xdl.lsp.protocol.*
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedType

/**
 * The items of the op records of a list or a map, the blocks that compose a container value
 * (`docs/specs/composable-defaults-spec.md` §4). The items give the ops inside a written block, as in `tags { | }`, or
 * each op in its own block at the value, as in `tags |`.
 *
 * The payload of an op has the shape that §4 gives it, and not always the container's. For example, a map's `remove`
 * takes a list of keys. A map payload holds no tab stop ([ValueSnippets.EMPTY_MAP]). The three seed-setting ops mean
 * the same for a list and a map (§4). Their `detail` differs at most by the name of the container. The `detail` of an
 * op gives its meaning in the fold (§5.1 and §6.1). Each item is a `Snippet`, as an item of [SchemaSnippets] is, since
 * it writes fixed syntax and no declaration of a schema.
 *
 * This object declares the names of the ops again, since `EvaluatorImpl` in `:xdl-eval` keeps its sets of ops private.
 * The evaluator reports an op of these lists that its sets lack as an unknown op, when an author writes it.
 *
 * TODO: Offer the map's `sort`, whose payload is a list of keys (§4). Today an author writes it with no item.
 */
object OpRecordCompletions {

    /**
     * The op items inside a written op record of [type], sorted by label. There are none when [type] is neither a list
     * nor a map, where a block is not an op record.
     */
    fun forContainerType(type: ResolvedType): List<CompletionItem> =
        opsFor(type).map { opItem(it, wrapBraces = false) }.sortedBy { it.label }

    /**
     * The op items at the value of [type], each an op record with its braces, `{ op payload }`. There are none when
     * [type] is neither a list nor a map. This function does not sort them, since its caller sorts them with the item
     * of the literal.
     */
    fun forContainerValuePosition(type: ResolvedType): List<CompletionItem> =
        opsFor(type).map { opItem(it, wrapBraces = true) }

    private fun opsFor(type: ResolvedType): List<OpSpec> = when (type) {
        is ResolvedList -> LIST_OPS
        is ResolvedMap -> MAP_OPS
        else -> emptyList()
    }

    /** An op of an op record: its name, the snippet of its payload, and the `detail` of its item. */
    private class OpSpec(val name: String, val payload: String, val doc: String)

    private val LIST_PAYLOAD = ValueSnippets.listPlaceholder(0) // "[$0]"
    private val MAP_SEED_PAYLOAD = ValueSnippets.EMPTY_MAP // "[:]"

    private fun seedDoc(container: String): String =
        "Sets the base $container (one seed op per descriptor: seed/reset/restrict)."
    private val RESET_DOC = "Sets the seed and floors every lower-priority contribution."
    private val RESTRICT_DOC = "Sets the seed and locks out every higher-priority contribution."

    private val LIST_OPS = listOf(
        OpSpec("seed", LIST_PAYLOAD, seedDoc("list")),
        OpSpec("prepend", LIST_PAYLOAD, "Adds elements before the seed (highest priority frontmost)."),
        OpSpec("append", LIST_PAYLOAD, "Adds elements after the seed (highest priority backmost)."),
        OpSpec("remove", LIST_PAYLOAD, "Drops matching elements from strictly lower-priority contributions."),
        OpSpec("reset", LIST_PAYLOAD, RESET_DOC),
        OpSpec("restrict", LIST_PAYLOAD, RESTRICT_DOC),
    )

    private val MAP_OPS = listOf(
        OpSpec("seed", MAP_SEED_PAYLOAD, seedDoc("map")),
        OpSpec("put", MAP_SEED_PAYLOAD, "Adds or overrides entries, merged by key."),
        OpSpec("remove", LIST_PAYLOAD, "Drops the listed keys from strictly lower-priority contributions."),
        OpSpec("reset", MAP_SEED_PAYLOAD, RESET_DOC),
        OpSpec("restrict", MAP_SEED_PAYLOAD, RESTRICT_DOC),
    )

    private fun opItem(spec: OpSpec, wrapBraces: Boolean): CompletionItem = CompletionItem(spec.name).apply {
        kind = CompletionItemKind.Snippet
        insertTextFormat = InsertTextFormat.Snippet
        insertText = if (wrapBraces) "{ ${spec.name} ${spec.payload} }" else "${spec.name} ${spec.payload}"
        detail = spec.doc
    }
}
