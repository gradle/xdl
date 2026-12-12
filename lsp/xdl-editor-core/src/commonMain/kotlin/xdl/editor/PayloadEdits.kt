package xdl.editor

import xdl.data.ast.AnonymousBlock
import xdl.data.ast.ListValue
import xdl.data.ast.MapValue
import xdl.data.ast.Value
import xdl.editor.EditPlanner.ContainerCheck
import xdl.editor.EditPlanner.Promise
import xdl.editor.EditPlanner.Step
import xdl.editor.EditPlanner.find
import xdl.editor.EditPlanner.primitiveText
import xdl.editor.EditPlanner.refuse
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpJson
import xdl.editor.model.EditOpKind
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.TextEdit
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion

/**
 * The planner of the container ops in a rule body and of their payloads (`docs/specs/visual-editor-edits.md` §8.3a
 * and §8.3b). It edits the op nodes `<property>{k}`, their items `<property>{k}[i]` and `<property>{k}[<key>]`, and
 * the containers that hold the ops. A payload is a written list or map literal, with no fold and no inheritance behind
 * it. Each operation edits it by the item rules of §7.3.
 *
 * The check of §8.2 keeps every plan inside the rule's slot. Each plan also takes the container check of §7.4, with
 * three exceptions. `set` and `switchBranch` on an item, and the add that writes an unwritten container, take the
 * promise check of §4.
 */
internal class PayloadEdits(private val p: EditPlanner.Planning, private val containers: ContainerEdits) {

    private val text get() = p.text
    private val node get() = p.node
    private val id get() = p.id

    /**
     * The op node [opId] of the container [property], whose type is [type]. It is the op at [opIndex] among the
     * container's ops, with its name [op] and its written payload [value].
     */
    private class Payload(val property: String, val opId: String, val opIndex: Int, val type: ResolvedType, val op: String, val value: Value) {
        /** The type of a list payload's items: the elements, or the keys that a map's `remove` lists. */
        val listItemType: ResolvedType get() = payloadItemType(type, mapPayload = false)
        val mapValueType: ResolvedType get() = payloadItemType(type, mapPayload = true)
    }

    /**
     * The step of an operation on an `OPS` container itself: `addOp`, or an add that goes into the container's only op.
     * Refuses an op that applies only to an op node. It is null for any other operation, such as `reset`, which
     * `dispatch` in [EditPlanner.Planning] plans.
     */
    fun container(op: EditOp): Step? = when (op.kind) {
        EditOpKind.ADD_OP -> addOp(op.opName ?: refuse("addOp needs an opName"), op.index)
        EditOpKind.ADD_ELEMENT, EditOpKind.ADD_ENTRY -> addToContainer(op)
        EditOpKind.REMOVE_OP, EditOpKind.MOVE_OP -> refuse("${op.kind.wire} applies to a container op of a rule; '$id' is ${EditPlanner.article(node.kind)}")
        else -> null
    }

    /** The step of an operation on an op node or on one of its payload items. */
    fun plan(op: EditOp): Step = when (op.kind) {
        EditOpKind.REMOVE_OP -> removeOp()
        EditOpKind.MOVE_OP -> moveOp(op.index ?: refuse("moveOp needs an index"))
        EditOpKind.ADD_OP -> refuse("addOp applies to the container; '$id' is one of its ops")
        EditOpKind.SET -> set(op.literal ?: refuse("set needs a literal"))
        EditOpKind.ADD_ELEMENT -> addElement(payload(), op.literal, op.branch, op.at, op.index)
        EditOpKind.ADD_ENTRY -> addEntry(payload(), op.key ?: refuse("addEntry needs a key"), op.literal, op.branch)
        EditOpKind.REMOVE_ELEMENT -> removeElement()
        EditOpKind.MOVE_ELEMENT -> moveElement(op.index ?: refuse("moveElement needs an index"))
        EditOpKind.RENAME_KEY -> renameKey(op.key ?: refuse("renameKey needs a key"))
        EditOpKind.SWITCH_BRANCH -> switchBranch(op.branch ?: refuse("switchBranch needs a branch"), op.literal)
        else -> {
            val property = id.substringBefore('{')
            refuse("'$id' is a container op of a rule; ${op.kind.wire} '$property' as a whole")
        }
    }

    /**
     * The step of an add on a rule-body container itself, and not on one of its op nodes
     * (`docs/specs/visual-editor-edits.md` §8.3a). The item goes into the container's only op.
     */
    fun addToContainer(op: EditOp): Step {
        val anchor = p.anchors[id] as? Anchor.Slot ?: refuse("no node '$id' in this document's model")
        val type = anchor.property?.type ?: refuse("'$id' is not a container")
        val written = anchor.written?.value ?: return writeContainer(anchor, type, op)
        val ops = writtenOps(written) ?: refuse("'$id' is written in a form the editor does not edit")
        if (ops.size != 1) refuse("'$id' has several ops (${ops.joinToString(", ") { it.name }}); add to one of them")
        val pl = payload("$id{0}")
        return when (op.kind) {
            EditOpKind.ADD_ELEMENT -> addElement(pl, op.literal, op.branch, op.at, op.index)
            EditOpKind.ADD_ENTRY -> addEntry(pl, op.key ?: refuse("addEntry needs a key"), op.literal, op.branch)
            else -> refuse("${op.kind.wire} does not apply to '$id'")
        }
    }

    /** The step that writes an unwritten rule-body container as a literal holding the item that [op] adds. */
    private fun writeContainer(anchor: Anchor.Slot, type: ResolvedType, op: EditOp): Step {
        val (literal, select) = when (op.kind) {
            EditOpKind.ADD_ELEMENT -> {
                val list = type as? ResolvedList ?: refuse("'$id' is not a list; add an entry instead")
                val (item, _, _) = containers.newValue(list.element, op.literal, op.branch)
                "[$item]" to "$id{0}[0]"
            }
            EditOpKind.ADD_ENTRY -> {
                val map = type as? ResolvedMap ?: refuse("'$id' is not a map; add an element instead")
                val keyText = op.key?.trim()?.takeIf { it.isNotEmpty() } ?: refuse("addEntry needs a key for '$id'")
                val keyValue = p.validate(keyText, map.key)
                val keyLiteral = keyValue.primitiveText() ?: refuse("'$keyText' is not a key of '$id'")
                val (value, _, _) = containers.newValue(map.value, op.literal, op.branch)
                "[${keySpelling(keyText, keyValue)}: $value]" to "$id{0}[$keyLiteral]"
            }
            else -> refuse("${op.kind.wire} does not apply to '$id'")
        }
        val edit = p.insertThrough(anchor, id) { "${anchor.name} $literal" }
        return Step(listOf(edit), Promise(setOf(NodeState.SET_HERE)), p.chain.toSet(), select = select)
    }

    // region Ops as items

    /** The container that an op belongs to: its property [id], its [anchor], its [type] and its [written] value. */
    private class OpContainer(val id: String, val anchor: Anchor.Slot, val type: ResolvedType, val written: Value?)

    private fun opContainer(property: String): OpContainer {
        val anchor = p.anchors[property] as? Anchor.Slot ?: refuse("no node '$property' in this document's model")
        val type = anchor.property?.type ?: refuse("'$property' is not a container")
        if (type !is ResolvedList && type !is ResolvedMap) refuse("'$property' is not a list or a map")
        return OpContainer(property, anchor, type, anchor.written?.value)
    }

    /**
     * The empty payload that a new op [name] of a container of [type] starts with, `[]` for a map's `remove`, which
     * lists keys.
     */
    private fun emptyPayload(type: ResolvedType, name: String): String =
        if (type is ResolvedMap && name != "remove") "[:]" else "[]"

    /**
     * The step of `addOp` on a rule-body container (`docs/specs/visual-editor-edits.md` §8.3b). [name] must be one of
     * the ops that the container can still take ([Node.ops]).
     */
    fun addOp(name: String, index: Int?): Step {
        if (node.kind != NodeKind.PROPERTY) refuse("addOp applies to a container in a rule body; '$id' is ${EditPlanner.article(node.kind)}")
        val c = opContainer(id)
        if (name !in node.ops) {
            val all = if (c.type is ResolvedMap) MAP_OPS else LIST_OPS
            refuse(if (name !in all) "'$name' is not an op of '${c.id}'; its ops are ${all.joinToString(", ")}" else "'${c.id}' cannot take '$name' now; it can take ${node.ops.ifEmpty { listOf("no op") }.joinToString(", ")}")
        }
        val item = "$name ${emptyPayload(c.type, name)}"
        val edit: TextEdit
        val position: Int
        when (val w = c.written) {
            null -> {
                position = 0
                edit = p.insertThrough(c.anchor, c.id) { "${c.anchor.name} { $item }" }
            }
            is ListValue, is MapValue -> {
                // `ContainerEdits.convert` turns the literal into the `seed` of an op record that holds the new op
                // too.
                position = 1
                edit = containers.convert(w, item, atStart = false)
            }
            is AnonymousBlock -> {
                val n = w.properties.size
                position = when {
                    index != null -> { if (index !in 0 until n) refuse("'${c.id}' has no op $index to add after; its ops are 0..${n - 1}"); index + 1 }
                    else -> n
                }
                edit = containers.insertItem(containers.itemsOf(w), position, item)
            }
            else -> refuse("'${c.id}' is written in a form the editor does not edit")
        }
        val expectedNames = opNames(c.written).toMutableList().apply { add(position, name) }
        return Step(listOf(edit), Promise(emptySet()), p.chain.toSet(), label = "Add $name to ${node.displayName ?: node.name}", select = "${c.id}{$position}",
            containerCheck = ContainerCheck(c.id) { _, after -> sameOps(c.id, expectedNames, after) })
    }

    /**
     * The step of `removeOp` on an op node, which deletes the op's text. When the op is the only op of its container,
     * the step deletes the container's assignment.
     */
    fun removeOp(): Step {
        val pl = payload()
        val c = opContainer(pl.property)
        val written = c.written ?: refuse("'${pl.property}' is not written in this document")
        val k = pl.opIndex
        val names = opNames(written)
        val edit = if (written !is AnonymousBlock || written.properties.size == 1) p.delete(c.anchor.written!!)
        else containers.itemsOf(written).spans[k].let { (start, end) -> p.deleteSpan(start, end) }
        val expected = names.filterIndexed { i, _ -> i != k }
        return Step(listOf(edit), Promise(emptySet()), p.chain.toSet(), select = c.id,
            containerCheck = ContainerCheck(c.id) { _, after -> sameOps(c.id, expected, after) })
    }

    /** The step of `moveOp` on an op node, to op index [index] of its container's op record. */
    fun moveOp(index: Int): Step {
        val pl = payload()
        val c = opContainer(pl.property)
        val written = c.written as? AnonymousBlock ?: refuse("'${pl.property}' holds one op; there is nothing to move it among")
        val k = pl.opIndex
        val n = written.properties.size
        if (index !in 0 until n) refuse("'${pl.property}' has no op $index; its ops are 0..${n - 1}")
        if (index == k) refuse("'$id' is already at $index")
        val items = containers.itemsOf(written)
        val edits = containers.moveItem(items.spans[k], items.spans[index], down = index > k)
        val expected = opNames(written).toMutableList().apply { add(index, removeAt(k)) }
        return Step(edits, Promise(emptySet()), p.chain.toSet(), select = "${c.id}{$index}",
            containerCheck = ContainerCheck(c.id) { _, after -> sameOps(c.id, expected, after) })
    }

    private fun opNames(written: Value?): List<String> = writtenOps(written)?.map { it.name }.orEmpty()

    private fun sameOps(cid: String, expected: List<String>, after: Node): String? {
        val actual = after.children.filter { it.kind == NodeKind.OP }.map { it.name }
        return if (actual == expected) null else "the planned edit leaves '$cid' with the ops ${actual.joinToString(", ").ifEmpty { "none" }}, not ${expected.joinToString(", ").ifEmpty { "none" }}"
    }

    // endregion

    // region Payload items

    private fun payload(target: String = id): Payload {
        val m = PAYLOAD.matchEntire(target) ?: refuse("'$target' is not a container op of a rule or an item of one")
        val property = m.groupValues[1]
        val k = m.groupValues[2].toInt()
        val anchor = p.anchors[property] as? Anchor.Slot ?: refuse("no node '$property' in this document's model")
        val type = anchor.property?.type ?: refuse("'$property' is not a container")
        val written = anchor.written?.value ?: refuse("'$property' is not written in this document")
        val ops = writtenOps(written) ?: refuse("'$property' is written in a form the editor does not edit")
        val op = ops.getOrNull(k) ?: refuse("'$property' has no op $k")
        if (op.payload !is ListValue && op.payload !is MapValue) refuse("the op '${op.name}' of '$property' has no list or map payload")
        return Payload(property, "$property{$k}", k, type, op.name, op.payload)
    }

    private fun list(pl: Payload): ListValue = pl.value as? ListValue ?: refuse("the op '${pl.op}' of '${pl.property}' is a map; add an entry instead")
    private fun map(pl: Payload): MapValue = pl.value as? MapValue ?: refuse("the op '${pl.op}' of '${pl.property}' is a list; add an element instead")

    /** This node as an item of [pl]'s payload: the index of its element, or of its entry. */
    private fun itemIndex(pl: Payload): Int {
        if (node.kind != NodeKind.ELEMENT && node.kind != NodeKind.ENTRY) refuse("'$id' is a container op of a rule; add to it, or set or reset '${pl.property}' as a whole")
        val start = node.writtenValue?.start ?: refuse("'$id' is not written in this document")
        return when (val v = pl.value) {
            is ListValue -> v.elements.indexOfFirst { it.loc == start }
            is MapValue -> v.entries.indexOfFirst { it.value.loc == start }
            else -> -1
        }.takeIf { it >= 0 } ?: refuse("cannot find '$id' in the text of '${pl.property}'")
    }

    private fun items(pl: Payload): ContainerEdits.Items = when (val v = pl.value) {
        is ListValue -> containers.itemsOf(v)
        is MapValue -> containers.itemsOf(v)
        else -> refuse("the op '${pl.op}' of '${pl.property}' has no list or map payload")
    }

    private fun opNode(pl: Payload) = find(p.before.indexed.model.root!!, pl.opId) ?: refuse("no node '${pl.opId}' in this document's model")

    private fun set(literal: String): Step {
        val pl = payload()
        val i = itemIndex(pl)
        val trimmed = literal.trim()
        val (itemType, value) = when (val v = pl.value) {
            is ListValue -> pl.listItemType to v.elements[i]
            is MapValue -> pl.mapValueType to v.entries[i].value
            else -> refuse("the op '${pl.op}' of '${pl.property}' has no list or map payload")
        }
        val evaluated = p.validate(trimmed, itemType)
        return Step(listOf(TextEdit(value.loc, value.endLoc, trimmed)), Promise(setOf(NodeState.SET_HERE), evaluated.primitiveText()), select = id)
    }

    /**
     * The step of `switchBranch` on a payload item (`docs/specs/visual-editor-edits.md` §8.3a). The item's text
     * becomes [literal], also for a record branch, else the value that a new item of the branch gets
     * ([ContainerEdits.newValue]).
     */
    private fun switchBranch(label: String, literal: String?): Step {
        val pl = payload()
        val i = itemIndex(pl)
        val (itemType, written) = when (val v = pl.value) {
            is ListValue -> pl.listItemType to v.elements[i]
            is MapValue -> pl.mapValueType to v.entries[i].value
            else -> refuse("the op '${pl.op}' of '${pl.property}' has no list or map payload")
        }
        if (itemType !is ResolvedUnion) refuse("'$id' is not a union")
        if (node.branch == label) refuse("'$id' is already $label")
        val (value, text, branch) = containers.newValue(itemType, literal, label)
        return Step(
            listOf(TextEdit(written.loc, written.endLoc, value)), Promise(setOf(NodeState.SET_HERE, NodeState.INVALID), text, branch = branch),
            label = EditPlanner.switchLabel(node, label), select = id,
        )
    }

    private fun addElement(pl: Payload, literal: String?, branch: String?, at: String?, index: Int?): Step {
        if (at != null && index != null) refuse("addElement takes 'at' or 'index', not both")
        val list = list(pl)
        val n = list.elements.size
        val position = when {
            index != null -> {
                if (index !in 0 until n) refuse("'${pl.opId}' has no element $index to add after; " + if (n == 0) "it has no elements" else "its elements are 0..${n - 1}")
                index + 1
            }
            at == EditOpJson.AT_START -> 0
            else -> n
        }
        val (item, _, _) = containers.newValue(pl.listItemType, literal, branch)
        val edit = containers.insertItem(containers.itemsOf(list), position, item)
        return step(listOf(edit), pl, select = "${pl.opId}[$position]", label = "Add element to ${pl.op}") { before, after ->
            val a = after.children
            if (a.size != before.children.size + 1) "the planned edit does not add an element to '${pl.opId}'"
            else same(pl, before.children, a.filterIndexed { i, _ -> i != position })
        }
    }

    private fun addEntry(pl: Payload, key: String, literal: String?, branch: String?): Step {
        val map = map(pl)
        val mapType = pl.type as? ResolvedMap ?: refuse("'${pl.property}' is not a map")
        val keyText = key.trim()
        if (keyText.isEmpty()) refuse("addEntry needs a key for '${pl.opId}'")
        val keyValue = p.validate(keyText, mapType.key)
        val keyLiteral = keyValue.primitiveText() ?: refuse("'$keyText' is not a key of '${pl.property}'")
        if (opNode(pl).children.any { it.name == "[$keyLiteral]" }) refuse("'${pl.opId}' already has the key $keyLiteral; set it instead")
        val (value, _, _) = containers.newValue(pl.mapValueType, literal, branch)
        val item = "${keySpelling(keyText, keyValue)}: $value"
        val edit = containers.insertItem(containers.itemsOf(map), map.entries.size, item)
        val name = "[$keyLiteral]"
        return step(listOf(edit), pl, select = "${pl.opId}$name", label = "Add entry to ${pl.op}") { before, after ->
            if (after.children.none { it.name == name }) "the planned edit does not add the key $keyLiteral to '${pl.opId}'"
            else same(pl, before.children, after.children.filter { it.name != name })
        }
    }

    private fun removeElement(): Step {
        val pl = payload()
        val i = itemIndex(pl)
        val items = items(pl)
        val edit = if (items.spans.size == 1) TextEdit(items.open, items.close + 1, if (pl.value is MapValue) "[:]" else "[]")
        else items.spans[i].let { (start, end) -> p.deleteSpan(start, end) }
        return step(listOf(edit), pl, select = pl.opId) { before, after ->
            same(pl, before.children.filterIndexed { k, _ -> k != i }, after.children)
        }
    }

    private fun moveElement(index: Int): Step {
        val pl = payload()
        val list = list(pl)
        if (node.kind != NodeKind.ELEMENT) refuse("moveElement applies to a list element; '$id' is ${EditPlanner.article(node.kind)}")
        val from = itemIndex(pl)
        val n = list.elements.size
        if (index !in 0 until n) refuse("'${pl.opId}' has no element $index; its elements are 0..${n - 1}")
        if (index == from) refuse("'$id' is already at $index")
        val items = containers.itemsOf(list)
        // The item moves by the rule of `docs/specs/visual-editor-edits.md` §7.3, as an element of a composed list
        // does.
        val edits = containers.moveItem(items.spans[from], items.spans[index], down = index > from)
        return step(edits, pl, select = "${pl.opId}[$index]") { before, after ->
            same(pl, before.children.toMutableList().apply { add(index, removeAt(from)) }, after.children)
        }
    }

    private fun renameKey(key: String): Step {
        val pl = payload()
        val map = map(pl)
        val mapType = pl.type as? ResolvedMap ?: refuse("'${pl.property}' is not a map")
        if (node.kind != NodeKind.ENTRY) refuse("renameKey applies to a map entry; '$id' is ${EditPlanner.article(node.kind)}")
        val i = itemIndex(pl)
        val keyText = key.trim()
        if (keyText.isEmpty()) refuse("renameKey needs a new key for '$id'")
        val keyValue = p.validate(keyText, mapType.key)
        val keyLiteral = keyValue.primitiveText() ?: refuse("'$keyText' is not a key of '${pl.property}'")
        val newName = "[$keyLiteral]"
        if (newName == node.name) refuse("'$id' is already under the key $keyLiteral")
        if (opNode(pl).children.any { it.name == newName }) refuse("'${pl.opId}' already has the key $keyLiteral")
        val entryKey = map.entries[i].key
        val oldName = node.name
        return step(listOf(TextEdit(entryKey.loc, entryKey.endLoc, keySpelling(keyText, keyValue))), pl, select = "${pl.opId}$newName") { before, after ->
            val renamed = after.children.firstOrNull { it.name == newName }
            when {
                after.children.any { it.name == oldName } -> "the planned edit leaves '$id' in '${pl.opId}'"
                renamed == null -> "the planned edit does not put '$id' under the key $keyLiteral"
                else -> same(pl, before.children.filter { it.name != oldName }, after.children.filter { it.name != newName })
            }
        }
    }

    // endregion

    // region Check

    /**
     * A step on the payload of [pl], checked by the container check of `docs/specs/visual-editor-edits.md` §7.4. The
     * op node is the scope of the check, and [verify] its comparison.
     */
    private fun step(edits: List<TextEdit>, pl: Payload, select: String, label: String? = null, verify: (Node, Node) -> String?): Step =
        Step(edits, Promise(emptySet()), label = label, select = select, containerCheck = ContainerCheck(pl.opId, verify))

    /**
     * Why [actual] is not [expected] item for item (value, branch, the names and values of its children and, for a
     * map, key), else null.
     */
    private fun same(pl: Payload, expected: List<Node>, actual: List<Node>): String? {
        fun sig(n: Node) = listOf(if (pl.value is MapValue) n.name else null, n.value, n.branch, n.children.map { it.name to it.value })
        return if (expected.map(::sig) == actual.map(::sig)) null else "the planned edit changes the other items of '${pl.opId}'"
    }

    // endregion

    companion object {
        /**
         * `<property>{k}`, optionally followed by one item `[…]`: the id of an op node
         * (`docs/specs/visual-editor-model.md` §8.3) or of an item of its payload.
         */
        private val PAYLOAD = Regex("""^(.+)\{(\d+)\}(\[.*\])?$""")
    }
}
