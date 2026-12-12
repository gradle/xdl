package xdl.editor

import xdl.data.ast.AnonymousBlock
import xdl.data.ast.ListValue
import xdl.data.ast.MapValue
import xdl.data.ast.PropertyAssignment
import xdl.data.ast.Value
import xdl.editor.EditPlanner.ContainerCheck
import xdl.editor.EditPlanner.INDENT_UNIT
import xdl.editor.EditPlanner.INLINE
import xdl.editor.EditPlanner.Promise
import xdl.editor.EditPlanner.Shape
import xdl.editor.EditPlanner.Step
import xdl.editor.EditPlanner.find
import xdl.editor.EditPlanner.primitiveText
import xdl.editor.EditPlanner.refuse
import xdl.editor.model.EditOpJson
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.Plane
import xdl.editor.model.SourceKind
import xdl.editor.model.TextEdit
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveValue
import xdl.eval.Evaluator
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion
import xdl.eval.renderPrimitiveLiteral

/**
 * The planner of the container operations of `docs/specs/visual-editor-edits.md` §7, on the lists and maps of a
 * configuration. The model shows effective elements and entries, and this class writes the literal or op record text
 * that gives the requested result, by §7.3. It gives each plan the container check of §7.4. [RuleEdits] and
 * [PayloadEdits] use its item layout.
 */
internal class ContainerEdits(private val p: EditPlanner.Planning) {

    private val text get() = p.text
    private val node get() = p.node
    private val id get() = p.id
    private val anchors get() = p.anchors
    private val registry get() = p.registry
    private val root get() = p.before.indexed.model.root!!

    // region Containers

    /** A list or map node as the planner edits it: its model [node], its type and its written value. */
    private inner class Container(
        val id: String,
        /** The model's node, or for a container written as an empty op record, the node of [unwritten]. */
        val node: Node,
        val list: ResolvedList?,
        val map: ResolvedMap?,
        val written: Value?,
        val slot: Anchor.Slot?,
    ) {
        val live: List<Node> = node.children.filter { it.state != NodeState.REMOVED }
        val removed: List<Node> = node.children.filter { it.state == NodeState.REMOVED }

        /**
         * Whether the container has inherited content (`docs/specs/visual-editor-edits.md` §7.3): a live child that is
         * not this document's, or a removed child.
         */
        val inherited: Boolean get() = live.any { !own(it) } || removed.isNotEmpty()
        val ops: List<PropertyAssignment> get() = (written as? AnonymousBlock)?.properties.orEmpty()
        val empty: String get() = if (map != null) "[:]" else "[]"
    }

    private fun own(n: Node) = n.state == NodeState.SET_HERE

    private fun container(cid: String): Container {
        val n = find(root, cid) ?: refuse("no node '$cid' in this document's model")
        // The planner refuses the op before it plans it when a lower layer's `restrict` seals the container
        // (`docs/specs/visual-editor-edits.md` §8.3).
        n.restriction?.let { r ->
            refuse("'$cid' is restricted by the ${r.layer ?: "lower"} default in ${r.at?.document ?: "another document"}: what this document adds to it is clipped; change the restriction there")
        }
        val c = when (val a = anchors[cid]) {
            is Anchor.Slot -> {
                val type = filledType(a.property?.type ?: refuse("'$cid' is not a list or a map"), a.effective?.value, n)
                val written = a.written
                val shown = if (written != null && (written.value as? AnonymousBlock)?.properties?.isEmpty() == true) unwritten(cid, written) else n
                Container(cid, shown, type as? ResolvedList, type as? ResolvedMap, written?.value, a)
            }
            is Anchor.Member -> {
                val written = a.written ?: refuse("'$cid' is ${EditPlanner.article(n.kind)} this document does not write")
                val type = filledType(a.type, a.value, n)
                Container(cid, n, type as? ResolvedList, type as? ResolvedMap, written, null)
            }
            else -> refuse("'$cid' is not a list or a map")
        }
        if (c.list == null && c.map == null) return c
        when (c.written) {
            null, is ListValue, is MapValue, is AnonymousBlock -> {}
            else -> refuse("'$cid' is written in a form the editor does not edit")
        }
        return c
    }

    /** The containers written as an empty op record, by id, with their node as the model shows it without one. */
    private val unwrittenNodes = mutableMapOf<String, Node>()

    /**
     * The node of the container [cid] in the model of the text without its [assignment], an empty op record
     * (`docs/specs/visual-editor-edits.md` §7.3). The container check compares against it. Keeps it in
     * [unwrittenNodes].
     */
    private fun unwritten(cid: String, assignment: PropertyAssignment): Node {
        val plain = p.intermediateAnalysis(p.delete(assignment))
        val n = plain?.indexed?.model?.root?.let { find(it, cid) } ?: refuse("cannot read '$cid' without its empty op record")
        unwrittenNodes[cid] = n
        return n
    }

    /**
     * The type that [value] fills of its declared [type], read as [EditorModelBuilder.filledType] reads it. Refuses
     * the plan for a union whose value is not in its list or map branch (`docs/specs/visual-editor-edits.md` §7.5).
     */
    private fun filledType(type: ResolvedType, value: EffectiveValue?, n: Node): ResolvedType =
        EditorModelBuilder.filledType(type, value)
            ?: refuse("'${n.id}' is a union whose value is ${n.branch?.let { "its $it branch" } ?: "not set"}, not a list or a map; switch its branch first")

    private fun Container.listType(): ResolvedList = list ?: refuse("'$id' is not a list")
    private fun Container.mapType(): ResolvedMap = map ?: refuse("'$id' is not a map")

    private fun member(nid: String): Anchor.Member = anchors[nid] as? Anchor.Member ?: refuse("no node '$nid' in this document's model")

    // endregion

    // region Operations

    /** The step of `addElement` (`docs/specs/visual-editor-edits.md` §7.2 and §7.3). */
    fun addElement(literal: String?, branch: String?, at: String?, index: Int?): Step {
        if (at != null && index != null) refuse("addElement takes 'at' or 'index', not both")
        if (node.state == NodeState.REMOVED && node.kind == NodeKind.ELEMENT) {
            val owner = (anchors[id] as? Anchor.Removed)?.container
            refuse("'$id' is a removed element; add to '${owner ?: "its list"}' with the index of a live element")
        }
        val c = container(id)
        val elementType = c.listType().element
        val (item, value, label) = newValue(elementType, literal, branch)
        val (newIndex, edits) = if (index != null) insertAfter(c, index, item) else {
            val atStart = at == EditOpJson.AT_START
            (if (atStart) 0 else c.live.size) to elementInsert(c, item, atStart)
        }
        // TODO: Report under `needs` the required properties that a new record element leaves unset
        // (`docs/specs/edit-planner-for-agents.md` §4.3). Today this step names none in `added`, and `EditBatch`
        // refuses a batch whose result leaves such a property unset.
        return step(edits, c.id, select = "${c.id}[$newIndex]") { before, after ->
            val b = before.live()
            val a = after.live()
            if (a.size != b.size + 1) {
                return@step if (literal == null) "the scaffold for '${c.id}' is not a valid ${node.type.label.removeSurrounding("[", "]")}; send a literal"
                else "the planned edit does not add an element to '${c.id}'"
            }
            val added = a[newIndex]
            when {
                !own(added) || added.source?.kind != SourceKind.CONFIG -> "the planned edit to '${c.id}' does not add this document's element at $newIndex"
                value != null && added.value != value -> "the planned edit leaves '${added.id}' = ${added.value}, not $value"
                label != null && added.branch != label -> "the planned edit leaves '${added.id}' ${added.branch}, not $label"
                else -> sameList(c.id, b, a.filterIndexed { i, _ -> i != newIndex }) ?: sameRemoved(c.id, before, after)
            }
        }
    }

    /**
     * The live index at which `addElement` with an `index` puts [item], and the edits that put it there. They follow
     * the rule of `docs/specs/visual-editor-edits.md` §7.3 for an element added after another.
     */
    private fun insertAfter(c: Container, index: Int, item: String): Pair<Int, List<TextEdit>> {
        val live = c.live
        if (index !in live.indices) {
            val range = if (live.isEmpty()) "it has no live elements" else "its live elements are 0..${live.lastIndex}"
            refuse("'${c.id}' has no element $index to add after; $range")
        }
        val target = live[index]
        val next = live.getOrNull(index + 1)
        fun writtenOf(n: Node) = member(n.id).written ?: refuse("'${n.id}' is not written in this document")
        if (own(target)) {
            val h = holderOf(c, writtenOf(target))
            return index + 1 to listOf(insertItem(h.items, h.index + 1, item))
        }
        if (next != null && own(next)) {
            val h = holderOf(c, writtenOf(next))
            return index + 1 to listOf(insertItem(h.items, h.index, item))
        }
        return if (target.plane == Plane.PREPEND) {
            val ownPrepends = live.filter { own(it) && it.plane == Plane.PREPEND }
            val last = ownPrepends.lastOrNull()
            if (last == null) 0 to elementInsert(c, item, atStart = true)
            else holderOf(c, writtenOf(last)).let { h -> ownPrepends.size to listOf(insertItem(h.items, h.index + 1, item)) }
        } else {
            val ownAppends = live.filter { own(it) && it.plane == Plane.APPEND }
            val first = ownAppends.firstOrNull()
            val at = live.size - ownAppends.size
            if (first == null) at to elementInsert(c, item, atStart = false)
            else holderOf(c, writtenOf(first)).let { h -> at to listOf(insertItem(h.items, h.index, item)) }
        }
    }

    /**
     * The step of `addEntry` (`docs/specs/visual-editor-edits.md` §7.2 and §7.3). It refuses an [index], and writes
     * the entry at the end of the payload that it goes into. Where the editor places a map entry is an open question
     * of §7.6.
     */
    fun addEntry(key: String, literal: String?, branch: String?, index: Int?): Step {
        val c = container(id)
        if (index != null) refuse("'${c.id}' is a map; its entries have no order, so addEntry takes no index")
        val mapType = c.mapType()
        val keyText = key.trim()
        val keyValue = p.validate(keyText, mapType.key)
        val keyLiteral = keyValue.primitiveText() ?: refuse("'$keyText' is not a key of '${c.id}'")
        if (c.live.any { it.name == "[$keyLiteral]" }) refuse("'${c.id}' already has the key $keyLiteral; set it instead")
        if (c.removed.any { it.name == keyLiteral }) refuse("the key $keyLiteral of '${c.id}' is removed; restore it instead")
        val (item, value, label) = newValue(mapType.value, literal, branch)
        val name = "[$keyLiteral]"
        val edit = entryInsert(c, "${keySpelling(keyText, keyValue)}: $item")
        return step(listOf(edit), c.id, select = "${c.id}$name") { before, after ->
            val b = before.live().associateBy { it.name }
            val a = after.live().associateBy { it.name }
            val added = a[name] ?: return@step "the planned edit does not add the key $keyLiteral to '${c.id}'"
            when {
                !own(added) -> "the planned edit to '${c.id}' does not write the key $keyLiteral here"
                value != null && added.value != value -> "the planned edit leaves '${added.id}' = ${added.value}, not $value"
                label != null && added.branch != label -> "the planned edit leaves '${added.id}' ${added.branch}, not $label"
                else -> sameEntries(c.id, b, a - name) ?: sameRemoved(c.id, before, after)
            }
        }
    }

    /**
     * The step of `set` or `override` on an inherited entry (`docs/specs/visual-editor-edits.md` §7.2). It writes the
     * entry with [valueText], and requires the value [promised] when it is given.
     */
    fun writeEntry(member: Anchor.Member, valueText: String, promised: String?): Step {
        val edit = entryEdit(member.prefix, member.key!!) { valueText }
        val name = node.name
        return step(listOf(edit), member.prefix, select = id) { before, after ->
            val now = after.live().firstOrNull { it.name == name } ?: return@step "the planned edit removes '$id' from the model"
            when {
                !own(now) -> "the planned edit leaves '$id' ${now.state}, not SET_HERE"
                promised != null && now.value != promised -> "the planned edit leaves '$id' = ${now.value}, not $promised"
                else -> sameEntries(member.prefix, before.live().associateBy { it.name } - name, after.live().associateBy { it.name } - name)
                    ?: sameRemoved(member.prefix, before, after)
            }
        }
    }

    /**
     * The step of `reset` on an own entry that shadows an inherited entry (`docs/specs/visual-editor-edits.md` §7.2).
     */
    fun resetEntry(): Step {
        val member = member(id)
        if (!member.own || member.written == null) refuse("'$id' is not written in this document")
        if (!member.shadows) refuse("'$id' has no inherited value to go back to; remove it instead")
        val c = container(member.prefix)
        val name = node.name
        return step(removeOwn(c, member), c.id, select = id) { before, after ->
            val now = after.live().firstOrNull { it.name == name } ?: return@step "the planned edit removes '$id' from the model"
            if (now.state != NodeState.INHERITED) "the planned edit leaves '$id' ${now.state}, not INHERITED"
            else sameEntries(c.id, before.live().associateBy { it.name } - name, after.live().associateBy { it.name } - name)
                ?: sameRemoved(c.id, before, after)
        }
    }

    fun removeElement(): Step {
        if (node.kind != NodeKind.ELEMENT && node.kind != NodeKind.ENTRY) {
            refuse("removeElement applies to a list element or a map entry; '$id' is ${EditPlanner.article(node.kind)}")
        }
        if (node.state == NodeState.REMOVED) refuse("'$id' is already removed; restore it instead")
        val member = member(id)
        val c = container(member.prefix)
        if (node.state == NodeState.CONFLICT) refuse("'$id' has conflicting values; set it first")
        val edits = if (member.own) {
            if (member.written == null) refuse("'$id' is not written in this document")
            if (c.map != null && member.shadows) removeOwnAndKey(c, member) else removeOwn(c, member)
        } else {
            val literal = if (c.map != null) member.key!! else removalLiteral(c, member)
            writeRemove(c, literal)
        }
        return step(edits, c.id, select = c.id) { before, after ->
            if (c.map != null) {
                val name = node.name
                val a = after.live().associateBy { it.name }
                if (name in a) "the planned edit leaves '$id' in '${c.id}'"
                else sameEntries(c.id, before.live().associateBy { it.name } - name, a)
            } else {
                val b = before.live()
                val i = b.indexOfFirst { it.id == id }
                sameList(c.id, b.filterIndexed { k, _ -> k != i }, after.live()) ?: run {
                    val expected = before.removedSigs() + if (member.own) emptyList() else listOf(removedSig(node))
                    if (after.removedSigs().sortedBy(Any::toString) != expected.sortedBy(Any::toString)) "the planned edit to '${c.id}' would change what is removed"
                    else null
                }
            }
        }
    }

    fun restoreElement(): Step {
        if (node.state != NodeState.REMOVED) refuse("restoreElement applies to a removed list element or map entry; '$id' is ${node.state}")
        val removed = anchors[id] as? Anchor.Removed ?: refuse("no node '$id' in this document's model")
        if (!removed.byConfig) refuse("'$id' was removed by a default, not by this document")
        val c = container(removed.container)
        val wanted = if (c.map != null) (removed.value as? EffectivePrimitive)?.let { renderPrimitiveLiteral(it.value) }
        else valueLiteral(removed.value, c.listType().element, registry)
        val payloadType = c.map?.key ?: c.listType().element
        val holder = c.ops.filter { it.name.name == "remove" }.firstNotNullOfOrNull { op ->
            val list = op.value as? ListValue ?: return@firstNotNullOfOrNull null
            val k = list.elements.indexOfFirst { e -> wanted != null && literalOf(e, payloadType) == wanted }
            if (k >= 0) Holder(itemsOf(list), k, op) else null
        } ?: refuse("cannot find the remove of '$id' in this document")
        val edits = removeFromHolder(c, holder)
        val restoredName = node.name
        return step(edits, c.id, select = c.id) { before, after ->
            val expectedRemoved = before.removedSigs().toMutableList().apply { remove(removedSig(node)) }
            val b = before.live()
            val a = after.live()
            when {
                after.removedSigs().sortedBy(Any::toString) != expectedRemoved.sortedBy(Any::toString) ->
                    "the planned edit to '${c.id}' would also restore or remove something else"
                a.size != b.size + 1 -> "the planned edit does not restore '$id'"
                else -> {
                    val extra = if (c.map != null) a.filter { n -> b.none { it.name == n.name } } else a.subtractSubsequence(b)
                    val back = extra?.singleOrNull()
                    when {
                        back == null -> "the planned edit to '${c.id}' would change its other elements"
                        back.state != NodeState.INHERITED -> "the planned edit leaves the restored element ${back.state}, not INHERITED"
                        c.map != null && back.name != "[$restoredName]" -> "the planned edit restores ${back.name}, not $restoredName"
                        c.map == null && back.value != node.value -> "the planned edit restores ${back.value}, not ${node.value}"
                        c.map != null -> sameEntries(c.id, b.associateBy { it.name }, a.associateBy { it.name } - back.name)
                        else -> null
                    }
                }
            }
        }
    }

    fun moveElement(index: Int): Step {
        if (node.kind != NodeKind.ELEMENT) refuse("moveElement applies to a list element; '$id' is ${EditPlanner.article(node.kind)}")
        val member = member(id)
        if (!own(node)) refuse("'$id' is inherited; only this document's elements move")
        val c = container(member.prefix)
        val live = c.live
        val from = live.indexOfFirst { it.id == id }
        val plane = node.plane ?: refuse("'$id' has no plane")
        val run = live.indices.filter { own(live[it]) && live[it].plane == plane }
        if (index !in run) {
            refuse("'$id' can move only among this document's ${plane.name.lowercase()} elements, indices ${run.first()}..${run.last()}")
        }
        if (index == from) refuse("'$id' is already at $index")
        val target = member(live[index].id).written ?: refuse("'${live[index].id}' is not written in this document")
        val source = member.written ?: refuse("'$id' is not written in this document")
        val sh = holderOf(c, source)
        val th = holderOf(c, target)
        // `removeFromHolder` deletes the last item of an op's payload, and the `prepend` or `append` op that it
        // empties.
        val deletion = if (sh.items.spans.size > 1) null else removeFromHolder(c, sh).single()
        val edits = moveItem(sh.span, th.span, down = index > from, deleteSource = deletion)
        return step(edits, c.id, select = "${c.id}[$index]") { before, after ->
            val expected = before.live().toMutableList().apply { add(index, removeAt(from)) }
            sameList(c.id, expected, after.live()) ?: sameRemoved(c.id, before, after)
        }
    }

    /**
     * The step of `renameKey` (`docs/specs/visual-editor-edits.md` §7.2), which rewrites the key of an entry written in
     * this document and keeps its value text.
     */
    fun renameKey(key: String): Step {
        if (node.state == NodeState.REMOVED) refuse("'$id' is removed; restore it before renaming it")
        if (node.kind != NodeKind.ENTRY) refuse("renameKey applies to a map entry; '$id' is ${EditPlanner.article(node.kind)}")
        val member = member(id)
        val written = member.written
        if (!member.own || written == null) refuse("'$id' is inherited; only this document's entries can be renamed")
        if (member.shadows) refuse("'$id' overrides an inherited entry; renaming it would bring the inherited one back")
        val c = container(member.prefix)
        val keyText = key.trim()
        if (keyText.isEmpty()) refuse("renameKey needs a new key for '$id'")
        val keyValue = p.validate(keyText, c.mapType().key)
        val keyLiteral = keyValue.primitiveText() ?: refuse("'$keyText' is not a key of '${c.id}'")
        val oldName = node.name
        val newName = "[$keyLiteral]"
        if (newName == oldName) refuse("'$id' is already under the key $keyLiteral")
        if (c.live.any { it.name == newName }) refuse("'${c.id}' already has the key $keyLiteral")
        if (c.removed.any { it.name == keyLiteral }) refuse("'${c.id}' already has a removed entry under the key $keyLiteral; restore it instead")
        val entryKey = writtenKeyOf(c, written)
        return step(listOf(TextEdit(entryKey.loc, entryKey.endLoc, keySpelling(keyText, keyValue))), c.id, select = "${c.id}$newName") { before, after ->
            val b = before.live().associateBy { it.name }
            val a = after.live().associateBy { it.name }
            val renamed = a[newName]
            when {
                oldName in a -> "the planned edit leaves '$id' in '${c.id}'"
                renamed == null -> "the planned edit does not put '$id' under the key $keyLiteral"
                !own(renamed) -> "the planned edit leaves '${renamed.id}' ${renamed.state}, not SET_HERE"
                sig(renamed, false) != sig(b.getValue(oldName), false) -> "the planned edit changes the value of '$id'"
                else -> sameEntries(c.id, b - oldName, a - newName) ?: sameRemoved(c.id, before, after)
            }
        }
    }

    fun own(): Step {
        val c = container(id)
        if (c.list == null && c.map == null) refuse("'$id' is not a list or a map")
        // A container shows only this document's content when its source is `CONFIG` or absent
        // (`docs/specs/visual-editor-edits.md` §7.1 and `docs/specs/visual-editor-model.md` §6).
        if (c.node.source == null || c.node.source?.kind == SourceKind.CONFIG) refuse("'$id' shows only this document's content")
        c.live.firstOrNull { it.state == NodeState.CONFLICT }?.let { refuse("'${it.id}' has conflicting values; set it first") }
        val items = c.live.map { child ->
            val m = member(child.id)
            val written = m.written
            val verbatim = m.own && written != null && !m.shadows
            if (c.map != null) {
                val entryText = if (verbatim) entryTextOf(c, written) else null
                entryText ?: "${m.key}: ${valueLiteral(m.value ?: refuse("'${child.id}' has no value"), c.map.value, registry) ?: noLiteral(child.id)}"
            } else if (verbatim) {
                reindent(text.substring(written.loc, written.endLoc), p.indentOf(p.lineStart(written.loc)), "")
            } else {
                valueLiteral(m.value ?: refuse("'${child.id}' has no value"), c.listType().element, registry) ?: noLiteral(child.id)
            }
        }
        val written = c.written
        val edit = if (written != null) {
            val singleLine = '\n' !in text.substring(written.loc, written.endLoc)
            val column = written.loc - p.lineStart(written.loc)
            TextEdit(written.loc, written.endLoc, ownText(items, singleLine, column, p.indentOf(p.lineStart(written.loc))))
        } else {
            val slot = c.slot ?: refuse("'$id' is not written in this document")
            p.insertThrough(slot, c.id) { shape ->
                "${slot.name} ${ownText(items, true, shape.indent.length + slot.name.length + 1, shape.indent)}"
            }
        }
        return step(listOf(edit), c.id, select = c.id) { before, after ->
            val b = before.live()
            val a = after.live()
            when {
                after.children.any { it.state == NodeState.REMOVED } -> "the planned edit to '${c.id}' leaves removed elements"
                a.map { valueSig(it, c.map != null) } != b.map { valueSig(it, c.map != null) } -> "the planned edit to '${c.id}' would change its content"
                a.any { !own(it) || it.source?.kind != SourceKind.CONFIG || (c.list != null && it.plane != Plane.SEED) } ->
                    "the planned edit to '${c.id}' leaves content this document does not own"
                else -> null
            }
        }
    }

    // endregion

    // region Text

    /**
     * The text of a new element or entry value, with its primitive value and its branch label. The text is [literal]
     * when it is given. Else it is the [EditPlanner.emptyValue] or the [EditPlanner.Planning.startingValue] of [type],
     * or for a union, the [EditPlanner.Planning.branchValue] of [branch]. Refuses the plan for a union with no
     * [literal] and no [branch].
     */
    internal fun newValue(type: ResolvedType, literal: String?, branch: String?): Triple<String, String?, String?> {
        if (literal != null) {
            val trimmed = literal.trim()
            val value = p.validate(trimmed, type)
            if (branch != null && type is ResolvedUnion && EditorModelBuilder.branchLabel(value.type) != branch) {
                refuse("'$trimmed' is ${EditorModelBuilder.branchLabel(value.type)}, not $branch")
            }
            return Triple(trimmed, value.primitiveText(), if (type is ResolvedUnion) EditorModelBuilder.branchLabel(value.type) else null)
        }
        val union = type as? ResolvedUnion
        if (union == null) {
            if (branch != null) refuse("the elements of '$id' are not a union")
            return Triple(EditPlanner.emptyValue(type) ?: p.startingValue(type) ?: refuse("a new item of '$id' needs a value; send a literal"), null, null)
        }
        // The branch of a union element is the user's choice (`docs/specs/visual-editor-edits.md` §7.4).
        val target = if (branch == null) refuse("a new item of '$id' needs a branch; its branches are ${union.branches.joinToString(", ") { EditorModelBuilder.branchLabel(it) }}")
        else union.branches.firstOrNull { EditorModelBuilder.branchLabel(it) == branch }
            ?: refuse("'$id' has no branch '$branch'; its branches are ${union.branches.joinToString(", ") { EditorModelBuilder.branchLabel(it) }}")
        return Triple(p.branchValue(union, target, null, null, INLINE), null, EditorModelBuilder.branchLabel(target))
    }

    /**
     * The edits that add the element [item] first ([atStart]) or last, by the rule of
     * `docs/specs/visual-editor-edits.md` §7.3 for adding an element.
     */
    private fun elementInsert(c: Container, item: String, atStart: Boolean): List<TextEdit> {
        val plane = if (atStart) Plane.PREPEND else Plane.APPEND
        val opName = if (atStart) "prepend" else "append"
        val inheritedPlane = c.live.any { !own(it) && it.plane == plane }
        return listOf(
            when (val w = c.written) {
                null -> {
                    val slot = c.slot ?: refuse("'${c.id}' is not written in this document")
                    p.insertThrough(slot, c.id) { "${slot.name} " + if (c.inherited) "{ $opName [$item] }" else "[$item]" }
                }
                is ListValue -> {
                    val items = itemsOf(w)
                    if (!inheritedPlane) insertItem(items, if (atStart) 0 else items.spans.size, item)
                    else convert(w, "$opName [$item]", atStart)
                }
                is AnonymousBlock -> {
                    val ops = c.ops.filter { it.name.name == opName && it.value is ListValue }
                    val planeOp = if (atStart) ops.firstOrNull() else ops.lastOrNull()
                    val seedOp = c.ops.firstOrNull { it.name.name in SEED_OPS && it.value is ListValue }
                    val into = planeOp ?: seedOp?.takeIf { !inheritedPlane }
                    if (into != null) {
                        val items = itemsOf(into.value as ListValue)
                        insertItem(items, if (atStart) 0 else items.spans.size, item)
                    } else {
                        val block = itemsOf(w)
                        insertItem(block, if (atStart) 0 else block.spans.size, "$opName [$item]")
                    }
                }
                else -> refuse("'${c.id}' is written in a form the editor does not edit")
            },
        )
    }

    /**
     * The edit that adds the entry [item] (`key: value`), by the entry rule of `docs/specs/visual-editor-edits.md`
     * §7.3.
     */
    private fun entryInsert(c: Container, item: String): TextEdit = when (val w = c.written) {
        null -> {
            val slot = c.slot ?: refuse("'${c.id}' is not written in this document")
            p.insertThrough(slot, c.id) { "${slot.name} " + if (c.inherited) "{ put [$item] }" else "[$item]" }
        }
        is MapValue -> itemsOf(w).let { insertItem(it, it.spans.size, item) }
        is AnonymousBlock -> {
            val into = c.ops.lastOrNull { it.name.name == "put" && it.value is MapValue }
                ?: c.ops.firstOrNull { it.name.name in SEED_OPS && it.value is MapValue }
            if (into != null) itemsOf(into.value as MapValue).let { insertItem(it, it.spans.size, item) }
            else itemsOf(w).let { insertItem(it, it.spans.size, "put [$item]") }
        }
        else -> refuse("'${c.id}' is written in a form the editor does not edit")
    }

    /**
     * The edit that writes the entry [key] of the map [cid], with the value that [value] renders. It is the write of
     * an inherited entry by `set` and `override` (`docs/specs/visual-editor-edits.md` §7.2), and the chain through an
     * entry of §6.2.
     */
    fun entryEdit(cid: String, key: String, value: (Shape) -> String): TextEdit =
        entryInsert(container(cid), "$key: ${value(INLINE)}")

    /** The edits that write a `remove` of [literal], a value or a map key, in the container [c]. */
    private fun writeRemove(c: Container, literal: String): List<TextEdit> = listOf(
        when (val w = c.written) {
            null -> {
                val slot = c.slot ?: refuse("'${c.id}' is not written in this document")
                p.insertThrough(slot, c.id) { "${slot.name} { remove [$literal] }" }
            }
            is ListValue, is MapValue -> convert(w, "remove [$literal]", atStart = false)
            is AnonymousBlock -> {
                val remove = c.ops.lastOrNull { it.name.name == "remove" && it.value is ListValue }
                if (remove != null) itemsOf(remove.value as ListValue).let { insertItem(it, it.spans.size, literal) }
                else itemsOf(w).let { insertItem(it, it.spans.size, "remove [$literal]") }
            }
            else -> refuse("'${c.id}' is written in a form the editor does not edit")
        },
    )

    /** The literal that a `remove` of the inherited list element [member] writes. */
    private fun removalLiteral(c: Container, member: Anchor.Member): String {
        if (!node.removable) {
            val literal = member.value?.let { valueLiteral(it, c.listType().element, registry) } ?: noLiteral(id)
            val twin = c.live.firstOrNull { other ->
                other.id != id && !own(other) && member(other.id).value?.let { valueLiteral(it, c.listType().element, registry) } == literal
            }
            if (twin != null) refuse("'$id' has the same value as '${twin.id}'; a remove drops both")
            return literal
        }
        return member.value?.let { valueLiteral(it, c.listType().element, registry) } ?: noLiteral(id)
    }

    /** The edits that delete this document's element or entry [member]. */
    private fun removeOwn(c: Container, member: Anchor.Member): List<TextEdit> =
        removeFromHolder(c, holderOf(c, member.written!!))

    /** The edits that delete the own entry [member] and remove its key, so that the inherited value under it goes. */
    private fun removeOwnAndKey(c: Container, member: Anchor.Member): List<TextEdit> {
        val holder = holderOf(c, member.written!!)
        val remove = "remove [${member.key}]"
        val w = c.written
        if (w is MapValue) {
            val deletion = if (holder.items.spans.size > 1) p.deleteSpan(holder.span.first, holder.span.second)
            else TextEdit(w.loc, w.endLoc, "[:]")
            val literal = applyWithin(w.loc, w.endLoc, deletion)
            return listOf(convert(w, remove, atStart = false, seedText = literal))
        }
        val block = w as? AnonymousBlock ?: refuse("'${c.id}' is written in a form the editor does not edit")
        val existing = c.ops.lastOrNull { it.name.name == "remove" && it.value is ListValue }
        val deletion = removeFromHolder(c, holder)
        val emptiesOp = holder.items.spans.size == 1 && holder.op != null && holder.op.name.name !in SEED_OPS
        if (emptiesOp && c.ops.size == 1) return listOf(TextEdit(holder.op.loc, holder.op.endLoc, remove))
        val addition = if (existing != null) itemsOf(existing.value as ListValue).let { insertItem(it, it.spans.size, member.key!!) }
        else {
            // When the deletion empties the last op, the planner puts the `remove` op first, since the deleted op ends
            // where an op added at the end would start.
            val items = itemsOf(block)
            val atStart = emptiesOp && holder.op === c.ops.last()
            insertItem(items, if (atStart) 0 else items.spans.size, remove)
        }
        return deletion + addition
    }

    /**
     * The edits that delete item [Holder.index] of [h]'s items, by the removal rule of
     * `docs/specs/visual-editor-edits.md` §7.3. An op record that the deletion leaves empty becomes `[]` or `[:]` when
     * it is the value of a list element or a map entry. Such a value has no property to delete.
     */
    private fun removeFromHolder(c: Container, h: Holder): List<TextEdit> {
        if (h.items.spans.size > 1) return listOf(p.deleteSpan(h.span.first, h.span.second))
        val op = h.op
        if (op == null || op.name.name in SEED_OPS) return listOf(TextEdit(h.items.open, h.items.close + 1, c.empty))
        if (c.ops.size > 1) return listOf(p.delete(op))
        val assignment = c.slot?.written
        if (assignment != null) return listOf(p.delete(assignment))
        val w = c.written!!
        return listOf(TextEdit(w.loc, w.endLoc, c.empty))
    }

    /**
     * The edit that turns [literal] into an op record holding it as its `seed`, with [op] before it ([atStart]) or
     * after it (`docs/specs/visual-editor-edits.md` §7.3). The record is on one line when the literal is and the line
     * fits the line width. Otherwise it has one op per line, with the literal's lines shifted under `seed`.
     * [seedText], when given, replaces the literal's text, for example for a literal with an item already deleted.
     */
    internal fun convert(literal: Value, op: String, atStart: Boolean, seedText: String? = null): TextEdit {
        val written = seedText ?: text.substring(literal.loc, literal.endLoc)
        val seed = "seed $written"
        val ops = if (atStart) listOf(op, seed) else listOf(seed, op)
        if ('\n' !in written) {
            val oneLine = TextEdit(literal.loc, literal.endLoc, ops.joinToString(", ", "{ ", " }"))
            if (p.fits(oneLine)) return oneLine
        }
        val indent = p.indentOf(p.lineStart(literal.loc))
        val inner = "$indent$INDENT_UNIT"
        return TextEdit(literal.loc, literal.endLoc, ops.joinToString("", "{\n", "$indent}") { "$inner${it.replace("\n", "\n$INDENT_UNIT")}\n" })
    }

    // endregion

    // region Written items

    /**
     * The written items of a list, a map or an op record. [open] and [close] are the offsets of its `[` and `]`, or of
     * `{` and `}` for an op record.
     */
    internal class Items(val open: Int, val close: Int, val spans: List<Pair<Int, Int>>)

    internal fun itemsOf(list: ListValue) = Items(list.loc, list.endLoc - 1, list.elements.map { it.loc to it.endLoc })
    internal fun itemsOf(map: MapValue) = Items(map.loc, map.endLoc - 1, map.entries.map { it.key.loc to it.value.endLoc })
    internal fun itemsOf(block: AnonymousBlock) = Items(block.loc, block.endLoc - 1, block.properties.map { it.loc to it.endLoc })

    /** Item [index] of [items], in the op [op] of the op record, or in a literal when [op] is null. */
    private class Holder(val items: Items, val index: Int, val op: PropertyAssignment?) {
        val span: Pair<Int, Int> get() = items.spans[index]
    }

    /** Where the written element or entry value [value] sits: in the literal, or in which op's payload. */
    private fun holderOf(c: Container, value: Value): Holder {
        fun inList(list: ListValue, op: PropertyAssignment?) =
            list.elements.indexOfFirst { it.loc == value.loc }.takeIf { it >= 0 }?.let { Holder(itemsOf(list), it, op) }
        fun inMap(map: MapValue, op: PropertyAssignment?) =
            map.entries.indexOfFirst { it.value.loc == value.loc }.takeIf { it >= 0 }?.let { Holder(itemsOf(map), it, op) }
        return when (val w = c.written) {
            is ListValue -> inList(w, null)
            is MapValue -> inMap(w, null)
            is AnonymousBlock -> w.properties.firstNotNullOfOrNull { op ->
                when (val v = op.value) {
                    is ListValue -> if (op.name.name != "remove") inList(v, op) else null
                    is MapValue -> inMap(v, op)
                    else -> null
                }
            }
            else -> null
        } ?: refuse("cannot find '$id' in the text of '${c.id}'")
    }

    /** The written key of the own entry whose value is [value], in the literal or in any op's payload. */
    private fun writtenKeyOf(c: Container, value: Value): Value {
        val maps = when (val w = c.written) {
            is MapValue -> listOf(w)
            is AnonymousBlock -> w.properties.mapNotNull { it.value as? MapValue }
            else -> emptyList()
        }
        return maps.firstNotNullOfOrNull { m -> m.entries.firstOrNull { it.value.loc == value.loc }?.key }
            ?: refuse("cannot find '$id' in the text of '${c.id}'")
    }

    /** The written `key: value` text of the own entry whose value is [value]. */
    private fun entryTextOf(c: Container, value: Value): String {
        val h = holderOf(c, value)
        return text.substring(h.span.first, h.span.second)
    }

    /**
     * The edit that inserts [item] before item [at] of [items], or after the last item when [at] is the size. It
     * follows the item layout of `docs/specs/visual-editor-edits.md` §7.3. Past the line width, [wrapped] rewrites a
     * one-line container. [items] with no item become `[item]`, or `{ item }` for an op record.
     */
    internal fun insertItem(items: Items, at: Int, item: String): TextEdit {
        val n = items.spans.size
        if (n == 0) return TextEdit(items.open, items.close + 1, if (text[items.open] == '{') "{ $item }" else "[$item]")
        val multiLine = text.substring(items.open, items.close).indexOf('\n') >= 0
        val ref = items.spans[if (at < n) at else n - 1]
        if (multiLine && standalone(ref)) {
            val indent = p.indentOf(p.lineStart(ref.first))
            return if (at < n) {
                val start = p.commentRunStart(p.lineStart(ref.first)) { it.startsWith("//") }
                TextEdit(start, start, "$indent$item\n")
            } else {
                val end = p.lineEnd(ref.second)
                TextEdit(end, end, "\n$indent$item")
            }
        }
        val inline = if (at < n) TextEdit(ref.first, ref.first, "$item, ") else TextEdit(ref.second, ref.second, ", $item")
        if (multiLine || p.fits(inline)) return inline
        return wrapped(items, at, item)
    }

    /**
     * The edit that rewrites the one-line [items] with one item per line, [item] among them at [at]. The closing
     * bracket goes on a line of its own, at the indent of the opening line. It is the multi-line shape that the planner
     * writes elsewhere, except [ownText], which writes a `,` after each item but the last.
     */
    private fun wrapped(items: Items, at: Int, item: String): TextEdit {
        val indent = p.indentOf(p.lineStart(items.open))
        val inner = "$indent$INDENT_UNIT"
        val texts = items.spans.map { text.substring(it.first, it.second) }.toMutableList().apply { add(at, item) }
        val open = text[items.open]
        val close = text[items.close]
        val body = texts.joinToString("\n") { "$inner${it.replace("\n", "\n$INDENT_UNIT")}" }
        return TextEdit(items.open, items.close + 1, "$open\n$body\n$indent$close")
    }

    /**
     * The edits moving the written item at [source] to where the item at [target] stands, so that it takes the
     * target's index. [source] and [target] are two of one list's [Items.spans], and [down] is whether the target
     * follows the source.
     *
     * When both items stand alone on their lines, the source's lines move with the `//` comment lines above them,
     * reindented. They go above the target's lines, or below them when [down]. Otherwise the source's text moves to
     * the target's line with a separator. [deleteSource], when given, replaces the deletion of the source, for example
     * to delete the emptied op with the last item of its payload.
     */
    internal fun moveItem(source: Pair<Int, Int>, target: Pair<Int, Int>, down: Boolean, deleteSource: TextEdit? = null): List<TextEdit> {
        if (standalone(source) && standalone(target)) {
            val start = p.commentRunStart(p.lineStart(source.first)) { it.startsWith("//") }
            val end = p.lineEnd(source.second).let { if (it < text.length) it + 1 else it }
            val moved = reindent(text.substring(start, end), p.indentOf(p.lineStart(source.first)), p.indentOf(p.lineStart(target.first)))
            val at = if (down) p.lineEnd(target.second).let { if (it < text.length) it + 1 else it }
            else p.commentRunStart(p.lineStart(target.first)) { it.startsWith("//") }
            return listOf(deleteSource ?: TextEdit(start, end, ""), TextEdit(at, at, moved))
        }
        val moved = text.substring(source.first, source.second)
        val insertion = if (down) TextEdit(target.second, target.second, ", $moved") else TextEdit(target.first, target.first, "$moved, ")
        return listOf(deleteSource ?: p.deleteSpan(source.first, source.second), insertion)
    }

    /**
     * Whether the item [span] stands alone on its lines, with nothing before it, and nothing after it but a `,` and a
     * comment.
     */
    internal fun standalone(span: Pair<Int, Int>): Boolean {
        if (text.substring(p.lineStart(span.first), span.first).isNotBlank()) return false
        val after = text.substring(span.second, p.lineEnd(span.second)).trim().removePrefix(",").trim()
        return after.isEmpty() || after.startsWith("//")
    }

    /** The text from [start] to before [end], with [edit] (inside it) applied. */
    private fun applyWithin(start: Int, end: Int, edit: TextEdit): String =
        text.substring(start, edit.start) + edit.newText + text.substring(edit.end, end)

    internal fun reindent(item: String, from: String, to: String): String =
        if (from == to) item else item.replace("\n$from", "\n$to")

    /**
     * The value that `own` writes, `{ reset [ … ] }`. It is on one line when [singleLine], no item spans several
     * lines, and the line fits the line width at [column]. Otherwise it has one item per line.
     */
    private fun ownText(items: List<String>, singleLine: Boolean, column: Int, indent: String): String {
        val one = "{ reset ${items.joinToString(", ", "[", "]")} }"
        if (singleLine && items.none { '\n' in it } && column + one.length <= p.lineWidth) return one
        val inner = "$indent$INDENT_UNIT"
        val element = "$inner$INDENT_UNIT"
        val body = items.joinToString(",\n") { element + it.replace("\n", "\n$element") }
        return "{\n${inner}reset [\n$body\n$inner]\n$indent}"
    }

    /** The literal of a written payload item [value], evaluated against [type]; null when it does not evaluate. */
    private fun literalOf(value: Value, type: ResolvedType): String? {
        val evaluator = Evaluator.bodyEvaluator(registry)
        val v = evaluator.evaluateStandalone(value, type) ?: return null
        return valueLiteral(v, type, registry)
    }

    private fun noLiteral(nid: String): Nothing = refuse("the value of '$nid' cannot be written as a literal")

    // endregion

    // region Check

    /**
     * A step of a container op, checked by the container check of `docs/specs/visual-editor-edits.md` §7.4 with
     * [container] as its scope and [verify] as its comparison. For a container written as an empty op record, [verify]
     * compares against the node of [unwritten]. Adds [container] to the planning's chain.
     */
    private fun step(edits: List<TextEdit>, container: String, select: String, verify: (Node, Node) -> String?): Step {
        p.chain += container
        val base = unwrittenNodes[container]
        val check = if (base == null) verify else { _: Node, after: Node -> verify(base, after) }
        return Step(edits, Promise(emptySet()), p.chain.toSet(), select = select, containerCheck = ContainerCheck(container, check))
    }

    private fun Node.live() = children.filter { it.state != NodeState.REMOVED }
    private fun Node.removedSigs() = children.filter { it.state == NodeState.REMOVED }.map(::removedSig)

    /** What a removed child shows: its key (an entry's name), its value and the source that added it. */
    private fun removedSig(n: Node): List<Any?> = listOf(
        n.kind,
        if (n.kind == NodeKind.ENTRY) n.name.removeSurrounding("[", "]") else null,
        n.value,
        n.source?.let { listOf(it.kind, it.layer, it.preset) },
    )

    /**
     * What the check compares of a child (`docs/specs/visual-editor-edits.md` §7.4). It leaves out the ranges, and the
     * ids, since list indices shift.
     */
    private fun sig(n: Node, named: Boolean): List<Any?> = listOf(
        n.kind, if (named) n.name else null, n.state, n.value, n.branch,
        n.source?.let { listOf(it.kind, it.layer, it.preset) }, n.plane, n.children.map { sig(it, true) },
    )

    /** Only the values of a child, for `own`, which changes every state and source. */
    private fun valueSig(n: Node, named: Boolean): List<Any?> =
        listOf(n.kind, if (named) n.name else null, n.value, n.branch, n.children.filter { it.state != NodeState.REMOVED }.map { valueSig(it, true) })

    private fun sameList(cid: String, expected: List<Node>, actual: List<Node>): String? {
        if (expected.size != actual.size) return "the planned edit to '$cid' would change its other elements"
        val k = expected.indices.firstOrNull { sig(expected[it], false) != sig(actual[it], false) } ?: return null
        return "the planned edit to '$cid' would also change '${actual[k].id}'"
    }

    private fun sameEntries(cid: String, expected: Map<String, Node>, actual: Map<String, Node>): String? {
        val k = (expected.keys + actual.keys).firstOrNull { k ->
            val e = expected[k]
            val a = actual[k]
            e == null || a == null || sig(e, true) != sig(a, true)
        } ?: return null
        return "the planned edit to '$cid' would also change '$cid$k'"
    }

    private fun sameRemoved(cid: String, before: Node, after: Node): String? =
        if (before.removedSigs().sortedBy(Any::toString) == after.removedSigs().sortedBy(Any::toString)) null
        else "the planned edit to '$cid' would change what is removed"

    /** The nodes of this list that are not in [sub], when [sub] is a subsequence of it (by [sig]); else null. */
    private fun List<Node>.subtractSubsequence(sub: List<Node>): List<Node>? {
        val extra = mutableListOf<Node>()
        var j = 0
        for (n in this) {
            if (j < sub.size && sig(n, false) == sig(sub[j], false)) j++ else extra += n
        }
        return if (j == sub.size) extra else null
    }

    // endregion
}
