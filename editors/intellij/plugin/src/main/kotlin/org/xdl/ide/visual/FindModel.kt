package org.xdl.ide.visual

import xdl.editor.model.Control
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState

/**
 * The find bar of the Visual tab, without a UI. It gives the nodes that match a query, in tree order, with where in
 * their texts. It gives the next or previous match from a row, with wraparound. It is pure, so that tests run it
 * without a UI.
 */
internal object FindModel {

    /** How a row shows its value: as plain text, in a text field, or in another control (a checkbox, a dropdown). */
    enum class Shape { TEXT, FIELD, CONTROL }

    /** The value text a row shows, and how. */
    data class Shown(val text: String, val shape: Shape)

    /**
     * One matching node, and the matched character ranges in each of its texts:
     *
     * - [title] in the name of the row ([ModelRows.title]), the key of a map entry included;
     * - [name] in its code name, only when that differs from the title;
     * - [value] in the text of [shown];
     * - [docs] in the full docs of the node;
     * - [presetTitle] in the title line of a preset ([ModelRows.presetTitle]).
     */
    data class Match(
        val id: String,
        val title: List<IntRange> = emptyList(),
        val name: List<IntRange> = emptyList(),
        val value: List<IntRange> = emptyList(),
        val shown: Shown? = null,
        val docs: List<IntRange> = emptyList(),
        val presetTitle: List<IntRange> = emptyList(),
    )

    /**
     * The non-overlapping ranges of [text] where [query] occurs, ignoring case, left to right. The offsets are in
     * [text], not in its lowercase, so that a character whose lowercase has another length does not shift them.
     */
    fun occurrences(text: String, query: String): List<IntRange> {
        if (query.isEmpty() || text.length < query.length) return emptyList()
        return buildList {
            var i = 0
            while (i <= text.length - query.length) {
                if (text.regionMatches(i, query, 0, query.length, ignoreCase = true)) {
                    add(i until i + query.length)
                    i += query.length
                } else i++
            }
        }
    }

    /** The states whose row shows a word about the value ("not set", "missing") in place of a value. */
    private val PLACEHOLDER = setOf(NodeState.NOT_SET, NodeState.MISSING, NodeState.AVAILABLE, NodeState.CONFLICT)

    /**
     * The value text that the row of [node] shows, for its [value] or the value just sent. It is null where the row
     * shows no value, such as for a record, an extension's checkbox, the root's switcher or a state word.
     *
     * [readOnly] is whether the tree is read-only. The function makes the choice of the row between its controls,
     * except on a row that is read-only while the tree is not. Such a row shows its value as text, where this function
     * can give the shape of a field or of another control.
     */
    fun shownValue(node: Node, value: String?, readOnly: Boolean, rootSwitch: Boolean): Shown? {
        fun text() = value?.takeIf { node.state !in PLACEHOLDER }?.let { Shown(NodeEdits.displayText(node, it) ?: it, Shape.TEXT) }
        return when {
            readOnly -> text()
            node.kind == NodeKind.ROOT && rootSwitch -> null
            NodeEdits.extensionToggle(node) != null -> null
            NodeEdits.editable(node) -> when (val control = node.type.control) {
                is Control.Text -> Shown(NodeEdits.fieldText(control, value), Shape.FIELD)
                is Control.Number -> value?.let { Shown(it, Shape.FIELD) }
                else -> value?.let { Shown(NodeEdits.displayText(node, it) ?: it, Shape.CONTROL) }
            }
            NodeEdits.branchSwitchable(node) -> if (!NodeEdits.scalarBranch(node)) null else {
                val text = NodeEdits.branchTextControl(node)
                Shown(text?.let { NodeEdits.fieldText(it, value) } ?: value.orEmpty(), Shape.FIELD)
            }
            else -> text()
        }
    }

    /** Every node in the order the tree shows its rows, collapsed ones included. */
    fun order(root: Node): List<Node> = buildList {
        fun walk(n: Node) { add(n); ModelRows.ordered(n.children).forEach(::walk) }
        walk(root)
    }

    /**
     * The nodes that match [query] in their title, code name, preset title or shown value, in tree order. When the
     * rows show docs ([docs]), the docs are searched too. [among] limits the nodes to those that a filter shows, and
     * null is all nodes. [pending] holds the values just sent, which the rows show in place of the values of the model.
     */
    fun matches(
        root: Node, query: String, readOnly: Boolean, among: Set<String>? = null, pending: Map<String, String> = emptyMap(),
        rootSwitch: Boolean = false, docs: Boolean = false,
    ): List<Match> {
        if (query.isEmpty()) return emptyList()
        return order(root).mapNotNull { node ->
            if (among != null && node.id !in among) return@mapNotNull null
            val title = if (node.kind == NodeKind.ELEMENT) emptyList() else occurrences(ModelRows.title(node), query)
            val name = ModelRows.codeName(node)?.let { occurrences(it, query) }.orEmpty()
            val shown = shownValue(node, pending[node.id] ?: node.value, readOnly, rootSwitch)
            val value = shown?.let { occurrences(it.text, query) }.orEmpty()
            val inDocs = if (docs) node.docs?.let { occurrences(it, query) }.orEmpty() else emptyList()
            val presetTitle = ModelRows.presetTitle(node)?.let { occurrences(it, query) }.orEmpty()
            if (title.isEmpty() && name.isEmpty() && value.isEmpty() && inDocs.isEmpty() && presetTitle.isEmpty()) null
            else Match(node.id, title, name, value, shown, inDocs, presetTitle)
        }
    }

    /**
     * The match to go to from the row with the id [from], or null when nothing matches. A [from] that is null or not
     * in [order] is before the first row. Forward, it is the first match after [from], or at it when [inclusive].
     * Backward, it is the last match before [from], or at it. Past either end, the step wraps around.
     */
    fun step(order: List<String>, matches: List<String>, from: String?, forward: Boolean, inclusive: Boolean = false): String? {
        if (matches.isEmpty()) return null
        val position = order.withIndex().associate { (i, id) -> id to i }
        val at = from?.let(position::get) ?: -1
        val indexed = matches.map { (position[it] ?: -1) to it }
        return if (forward) {
            indexed.firstOrNull { (i, _) -> if (inclusive) i >= at else i > at }?.second ?: matches.first()
        } else {
            // From before the first row, backward wraps to the last.
            if (at < 0) return matches.last()
            indexed.lastOrNull { (i, _) -> if (inclusive) i <= at else i < at }?.second ?: matches.last()
        }
    }

    /** The ids of the containers of [id], root first. These are the rows to expand so that its row shows. */
    fun ancestors(root: Node, id: String): List<String> {
        val parents = ModelRows.parents(root)
        return generateSequence(parents[id]) { parents[it.id] }.map { it.id }.toList().asReversed()
    }

    /** The count of the bar: `3/12` on a match, `12 results` elsewhere, and `0 results` with no match. */
    fun count(matches: List<String>, current: String?): String {
        val i = matches.indexOf(current)
        return when {
            matches.isEmpty() -> "0 results"
            i >= 0 -> "${i + 1}/${matches.size}"
            matches.size == 1 -> "1 result"
            else -> "${matches.size} results"
        }
    }
}
