package xdl.editor.presentation

import xdl.editor.model.EditOp
import xdl.editor.model.EditOpKind
import xdl.editor.model.Location
import xdl.editor.model.Node

/**
 * The keys of the drafts of the visual editor's text fields, which follow their nodes through the operations that the
 * editor sends. The rule is `docs/specs/visual-editor-ux.md` §4. A client passes each operation that it sends to
 * [translate], and keys its drafts as follows:
 *
 * - the draft of a value field by its node's id;
 * - the draft of a key field, a map entry's key or a preset's name, by `<id>#key`;
 * - the drafts of a new item of a container, whose row is `<container>#new`, by `<container>#new#key` and
 *   `<container>#new#value`.
 *
 * An operation can change a node's id while a draft stands. A list element's id is its position (`deps[2]`), which an
 * element added, removed or moved before it shifts. An entry's id holds its key, which `renameKey` changes. A new
 * item's row becomes the node that the item is written as. A change from elsewhere, such as an edit of the text or an
 * undo, can change ids too. A client does not follow those, since no field is being typed into then.
 */
object FieldKeys {

    /**
     * The key of the draft keyed [id] after [op] is applied, or null when the draft is dropped. [select] is the
     * `select` of the plan of [op] ([xdl.editor.model.EditPlan.Planned.select]), such as the new item or the moved
     * element. This function drops a draft whose node is a removed list element or under one. It also drops the key
     * draft of a new item other than a preset.
     *
     * TODO: Follow the operations on rules and on ops, whose ids are positions too (`defaults[1]`,
     * `defaults[1].tags{0}`). Today this function leaves the drafts under each rule or op that `addRule`, `removeRule`,
     * `moveRule`, `addOp`, `removeOp` or `moveOp` shifts or removes with their old ids. For example, after `moveRule`
     * from `defaults[1]` to 0, a draft keyed `defaults[1].x` keeps that key.
     *
     * TODO: Drop the drafts of a removed map entry and of its subtree, and those of a removed preset. Today this
     * function keeps them after `removeElement` on an entry under a key that is not an integer, and after
     * `removePreset`.
     *
     * TODO: Read `removeElement` on a map entry under an integer key (`m[1]`) as the removal of an entry. Today this
     * function reads it as the removal of a list element. It drops the entry's drafts, and moves a sibling's draft to
     * another entry's id, such as `m[2]` to `m[1]`.
     */
    fun translate(op: EditOp, select: String?, id: String): String? {
        if (op.kind == EditOpKind.ADD_ELEMENT || op.kind == EditOpKind.ADD_ENTRY || op.kind == EditOpKind.ADD_PRESET) {
            val row = newItemRow(op.node)
            if (id == valueField(row)) return select
            // The key field of the written preset keeps the draft, since the preset's key is the name typed.
            if (id == keyField(row)) return if (op.kind == EditOpKind.ADD_PRESET) select?.let(::keyField) else null
        }
        return when (op.kind) {
            EditOpKind.ADD_ELEMENT -> {
                val added = select?.let(::parseElement)
                if (added == null) id else shift(added.list, id) { i -> if (i >= added.index) i + 1 else i }
            }
            EditOpKind.REMOVE_ELEMENT -> {
                val removed = parseElement(op.node)
                when {
                    removed == null -> id
                    under(id, op.node) -> null
                    else -> shift(removed.list, id) { i -> if (i > removed.index) i - 1 else i }
                }
            }
            EditOpKind.MOVE_ELEMENT -> {
                val to = op.index
                val from = parseElement(op.node)
                if (to == null || from == null) id else shift(from.list, id) { i ->
                    val a = from.index
                    when {
                        i == a -> to
                        a < to && i in (a + 1)..to -> i - 1
                        a > to && i in to until a -> i + 1
                        else -> i
                    }
                }
            }
            EditOpKind.RENAME_KEY -> {
                val key = op.key
                val container = op.node.substringBeforeLast('[', "")
                if (key == null || container.isEmpty() || !under(id, op.node)) id
                else "$container[$key]" + id.removePrefix(op.node)
            }
            else -> id
        }
    }

    /** Whether [id] names [node] itself or something under it, not another node whose id [node] prefixes. */
    fun under(id: String, node: String): Boolean =
        id.startsWith(node) && (id.length == node.length || id[node.length] in ".[#")

    private fun newItemRow(container: String): String = "$container#new"

    private fun keyField(id: String): String = "$id#key"

    private fun valueField(row: String): String = "$row#value"

    /** An id read as an element of [list] (`list[i]`): its [index], and the [rest] of the id after `]`. */
    private data class ElementId(val list: String, val index: Int, val rest: String)

    /** [element], an id of the form `list[i]`, read as an element of its list; null when it has no such form. */
    private fun parseElement(element: String): ElementId? {
        if (!element.endsWith(']')) return null
        return elementOf(element.substringBeforeLast('[', ""), element)
    }

    /** [id] read as an element of [list], or as something under one; null when it is neither. */
    private fun elementOf(list: String, id: String): ElementId? {
        if (list.isEmpty() || !id.startsWith("$list[")) return null
        val close = id.indexOf(']', list.length + 1)
        if (close < 0) return null
        val index = id.substring(list.length + 1, close).toIntOrNull() ?: return null
        return ElementId(list, index, id.substring(close + 1))
    }

    /** [id] with its index under [container] mapped by [index], or [id] when it is not an element there. */
    private fun shift(container: String, id: String, index: (Int) -> Int): String {
        val (_, i, rest) = elementOf(container, id) ?: return id
        return "$container[${index(i)}]$rest"
    }
}

/**
 * Where Go to Declaration starts from a row (`docs/specs/visual-editor-ux.md` §3a). For a name
 * written in this document, it is the position at which the text editor's Go to Declaration acts on that name. The
 * two then give the same declaration.
 */
object NodeNavigation {

    /** The start of Go to Declaration for a row: a name to ask the server about, or a known location. */
    sealed interface Declaration {
        /**
         * A name written in this document, at [offset]. A client with a server asks it what the name declares
         * (`textDocument/definition`), as the text editor does with the caret at [offset].
         */
        data class AtName(val offset: Int) : Declaration

        /** A name not written in this document. A client opens the [location] that the model carries for it. */
        data class At(val location: Location) : Declaration
    }

    /**
     * Where Go to Declaration starts for [node], or null when the model places no declaration for it. For a rule or a
     * preset, a client asks at the head, the part that resolves. For anything else written in this document, it asks
     * at the start of the written range, where the name is when there is one. For a node not written in this
     * document, Go to Declaration opens its schema declaration ([Node.declaredAt]), else the source of its value
     * ([Node.source]). That source is the only other declaration that the model carries.
     */
    fun declaration(node: Node): Declaration? {
        node.rule?.let { return Declaration.AtName(it.headRange.start) }
        node.written?.let { return Declaration.AtName(it.start) }
        node.declaredAt?.let { return Declaration.At(it) }
        node.source?.at?.let { return Declaration.At(it) }
        return null
    }

    /**
     * The declaration that the model carries for [node], [Node.declaredAt] else the source of its value, which a client
     * with no server opens. [declaration] gives the same for a name not written in this document. For a written
     * name, it is the nearest answer that a client without `textDocument/definition` has. Null for a node that the
     * model places nowhere.
     */
    fun knownDeclaration(node: Node): Location? = node.declaredAt ?: node.source?.at
}
