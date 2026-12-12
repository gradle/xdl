package xdl.editor

import xdl.eval.ResolvedExtension

import xdl.lsp.PresetItems

import xdl.data.ast.ListValue
import xdl.data.ast.MapValue
import xdl.data.ast.PropertyAssignment
import xdl.data.ast.Value
import xdl.data.ast.headText
import xdl.editor.EditPlanner.ContainerCheck
import xdl.editor.EditPlanner.Promise
import xdl.editor.EditPlanner.Step
import xdl.editor.EditPlanner.find
import xdl.editor.EditPlanner.refuse
import xdl.editor.EditorModelBuilder.SlotKind
import xdl.editor.model.EditOpJson
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.TextEdit
import xdl.eval.PrimitiveValue
import xdl.eval.renderPrimitiveLiteral
import xdl.eval.renderTypeName

/**
 * The planner of the rule and preset operations of `docs/specs/visual-editor-edits.md` §8. A rule is an item of the
 * list or map literal of a quotation slot. This class writes, removes and moves it by the item rules of §7.3. Every
 * plan takes the check of §8.2, which compares the rules of the slot by what they show.
 */
internal class RuleEdits(private val p: EditPlanner.Planning, private val containers: ContainerEdits) {

    private val node get() = p.node
    private val id get() = p.id
    private val anchors get() = p.anchors
    private val root get() = p.before.indexed.model.root!!

    /** A quotation slot as the planner edits it: its node, its kind, its anchor and its written literal. */
    private inner class Slot(val id: String, val node: Node, val kind: SlotKind, val anchor: Anchor.Slot) {
        val written: Value? get() = anchor.written?.value
        val rules: List<Node> get() = node.children.filter { it.kind == NodeKind.RULE }
        val list: ListValue? get() = written as? ListValue
        val map: MapValue? get() = written as? MapValue
    }

    private fun slot(op: String, sid: String, kind: SlotKind): Slot {
        val n = find(root, sid) ?: refuse("no node '$sid' in this document's model")
        val anchor = anchors[sid] as? Anchor.Slot
        val actual = anchor?.property?.type?.let(EditorModelBuilder::ruleSlotKind)
        if (anchor == null || actual == null) refuse("$op applies to ${slotName(kind)}; '$sid' is ${EditPlanner.article(n.kind)}")
        if (actual != kind) refuse("$op applies to ${slotName(kind)}; '$sid' is ${slotName(actual)}")
        val s = Slot(sid, n, kind, anchor)
        when (s.written) {
            null -> {}
            is ListValue -> if (kind != SlotKind.DEFAULTS) refuse("'$sid' is written in a form the editor does not edit")
            is MapValue -> if (kind != SlotKind.PRESETS) refuse("'$sid' is written in a form the editor does not edit")
            else -> refuse("'$sid' is written in a form the editor does not edit")
        }
        return s
    }

    private fun slotName(kind: SlotKind) = if (kind == SlotKind.DEFAULTS) "a [default] slot" else "a [String: default] slot"

    private fun rule(op: String, preset: Boolean): Pair<Anchor.Rule, Slot> {
        val anchor = anchors[id] as? Anchor.Rule
        if (anchor == null || (anchor.key != null) != preset) {
            val what = if (preset) "a preset" else "a rule of a [default] slot"
            refuse("$op applies to $what; '$id' is ${if (anchor != null) (if (anchor.key != null) "a preset" else "a rule of a [default] slot") else EditPlanner.article(node.kind)}")
        }
        return anchor to slot(op, anchor.slot, if (preset) SlotKind.PRESETS else SlotKind.DEFAULTS)
    }

    /**
     * The components of [head] joined as the planner writes them, with their resolution. Refuses the operation with
     * the reason when [head] does not resolve (`docs/specs/visual-editor-edits.md` §8.1).
     */
    private fun head(head: String, preset: Boolean, ownKey: String?): Pair<String, RuleHeadResolution.Resolved> {
        val components = head.split('&').map { it.trim() }
        if (components.any { !HEAD_COMPONENT.matches(it) }) refuse("'${head.trim()}' is not a rule head")
        val heads = RuleHeadResolution.sameDocumentHeads((p.anchors[EditPlanner.ruleSlotOf(p.before.indexed.model.root!!, id) ?: id] as? Anchor.Slot)?.written?.value as? MapValue)
        return when (val o = RuleHeadResolution.resolve(p.registry, components, preset, ownKey, p.presets, heads)) {
            is RuleHeadResolution.Outcome.Ok -> components.joinToString(" & ") to o.resolved
            is RuleHeadResolution.Outcome.Problem -> refuse(o.message)
        }
    }

    // region Operations

    fun addRule(headText: String, at: String?, index: Int?): Step {
        if (at != null && index != null) refuse("addRule takes 'at' or 'index', not both")
        val s = slot("addRule", id, SlotKind.DEFAULTS)
        val (head, resolved) = head(headText, preset = false, ownKey = null)
        val item = "$head {}"
        val list = s.list
        val position: Int
        val edit = if (list == null) {
            position = 0
            p.insertThrough(s.anchor, s.id) { "${s.anchor.name} [$item]" }
        } else {
            val n = list.elements.size
            position = when {
                index != null -> {
                    if (index !in 0 until n) refuse("'${s.id}' has no rule $index to add after; " + if (n == 0) "it has no rules" else "its rules are 0..${n - 1}")
                    index + 1
                }
                at == EditOpJson.AT_START -> 0
                else -> n
            }
            containers.insertItem(containers.itemsOf(list), position, item)
        }
        return step(listOf(edit), s.id, select = "${s.id}[$position]", label = "Add rule $head") { before, after ->
            val b = before.rules()
            val a = after.rules()
            val added = a.getOrNull(position)
            when {
                a.size != b.size + 1 || added == null -> "the planned edit does not add a rule to '${s.id}'"
                added.rule?.head != head || added.rule?.target != resolved.target -> "the planned edit to '${s.id}' does not add the rule '$head'"
                else -> sameRules(s.id, b, a.filterIndexed { i, _ -> i != position })
            }
        }
    }

    fun removeRule(): Step {
        val (anchor, s) = rule("removeRule", preset = false)
        val list = s.list ?: refuse("'${s.id}' is not written in this document")
        val i = list.elements.indexOfFirst { it.loc == anchor.block.loc }
        val edit = if (list.elements.size > 1) p.deleteSpan(anchor.block.loc, anchor.block.endLoc) else TextEdit(list.loc, list.endLoc, "[]")
        return step(listOf(edit), s.id, select = s.id, label = "Remove rule ${anchor.block.head.headText()}") { before, after ->
            sameRules(s.id, before.rules().filterIndexed { k, _ -> k != i }, after.rules())
        }
    }

    fun removePreset(): Step {
        val (anchor, s) = rule("removePreset", preset = true)
        val map = s.map ?: refuse("'${s.id}' is not written in this document")
        val entry = anchor.entry!!
        val edit = if (map.entries.size > 1) p.deleteSpan(entry.key.loc, entry.value.endLoc) else TextEdit(map.loc, map.endLoc, "[:]")
        return step(listOf(edit), s.id, select = s.id, label = "Remove preset ${anchor.key}") { before, after ->
            sameRules(s.id, before.rules().filter { it.id != id }, after.rules(), named = true)
        }
    }

    fun moveRule(index: Int): Step {
        val (anchor, s) = rule("moveRule", preset = false)
        val list = s.list ?: refuse("'${s.id}' is not written in this document")
        val n = list.elements.size
        val from = list.elements.indexOfFirst { it.loc == anchor.block.loc }
        if (index !in 0 until n) refuse("'${s.id}' has no position $index; its rules are 0..${n - 1}")
        if (index == from) refuse("'$id' is already at $index")
        val items = containers.itemsOf(list)
        // When both rules stand alone on their lines, the comment lines above a rule (its `///` run among them) move
        // with it.
        val edits = containers.moveItem(items.spans[from], items.spans[index], down = index > from)
        return step(edits, s.id, select = "${s.id}[$index]", label = "Move rule ${anchor.block.head.headText()}") { before, after ->
            val expected = before.rules().toMutableList().apply { add(index, removeAt(from)) }
            sameRules(s.id, expected, after.rules())
        }
    }

    fun addPreset(keyText: String, headText: String): Step {
        val s = slot("addPreset", id, SlotKind.PRESETS)
        val (key, name) = presetKey(keyText)
        val newName = "[${renderPrimitiveLiteral(PrimitiveValue.Str(name))}]"
        if (s.rules.any { it.name == newName }) refuse("'${s.id}' already has the preset ${newName.removeSurrounding("[", "]")}")
        val (head, resolved) = head(headText, preset = true, ownKey = name)
        val item = "$key: $head {}"
        val map = s.map
        val edit = if (map == null) p.insertThrough(s.anchor, s.id) { "${s.anchor.name} [$item]" }
        else containers.itemsOf(map).let { containers.insertItem(it, it.spans.size, item) }
        return step(listOf(edit), s.id, select = "${s.id}$newName", label = "Add preset $name") { before, after ->
            val added = after.rules().firstOrNull { it.name == newName }
            when {
                added == null -> "the planned edit does not add the preset '$name' to '${s.id}'"
                added.rule?.head != head || added.rule?.target != resolved.target -> "the planned edit to '${s.id}' does not give '$name' the head '$head'"
                else -> sameRules(s.id, before.rules(), after.rules().filter { it.name != newName }, named = true)
            }
        }
    }

    /** The `renameKey` of a preset, which rewrites the key of the preset and leaves the rule as written. */
    fun renamePreset(keyText: String): Step {
        val (anchor, s) = rule("renameKey", preset = true)
        val (key, name) = presetKey(keyText)
        val newName = "[${renderPrimitiveLiteral(PrimitiveValue.Str(name))}]"
        if (newName == node.name) refuse("'$id' is already named $name")
        if (s.rules.any { it.name == newName }) refuse("'${s.id}' already has the preset ${newName.removeSurrounding("[", "]")}")
        if (anchor.block.head.size == 1 && anchor.block.head.single().text == name) refuse("'$name' cannot be its own head")
        val entryKey = anchor.entry!!.key
        return step(listOf(TextEdit(entryKey.loc, entryKey.endLoc, key)), s.id, select = "${s.id}$newName", label = "Rename preset ${anchor.key} to $name") { before, after ->
            val renamed = after.rules().firstOrNull { it.name == newName }
            when {
                after.rules().any { it.name == node.name } -> "the planned edit leaves '$id' in '${s.id}'"
                renamed == null -> "the planned edit does not name a preset '$name'"
                sig(renamed, false) != sig(node, false) -> "the planned edit changes the preset '${anchor.key}'"
                else -> sameRules(s.id, before.rules().filter { it.id != id }, after.rules().filter { it.name != newName }, named = true)
            }
        }
    }

    fun setHead(headText: String): Step {
        val anchor = anchors[id] as? Anchor.Rule ?: refuse("setHead applies to a rule or a preset; '$id' is ${EditPlanner.article(node.kind)}")
        val s = slot("setHead", anchor.slot, if (anchor.key != null) SlotKind.PRESETS else SlotKind.DEFAULTS)
        val (head, resolved) = head(headText, preset = anchor.key != null, ownKey = anchor.key)
        if (head == anchor.block.head.headText()) refuse("'$id' already has the head '$head'")
        val oldProperties = anchor.resolved?.properties.orEmpty()
        val newProperties = resolved.properties
        val oldExtensions = anchor.resolved?.scope?.let { p.registry.extensionsFor(it) }.orEmpty()
        val newExtensions = resolved.scope?.let { p.registry.extensionsFor(it) }.orEmpty()
        val kept = mutableListOf<String>()
        val dropped = mutableListOf<PropertyAssignment>()
        for (a in anchor.block.properties) {
            val name = a.name.name
            val old = oldProperties.firstOrNull { it.name == name }
            val new = newProperties.firstOrNull { it.name == name }
            // An activation by its name, or by the name of a preset that activates it.
            val oldExtension = oldExtensions.firstOrNull { it.blockName == name }
                ?: (PresetItems.liveTarget(p.presets, name) as? ResolvedExtension)?.takeIf { it in oldExtensions }
            when {
                new != null && (old == null && anchor.resolved == null || old != null && renderTypeName(old.type) == renderTypeName(new.type)) -> kept += name
                oldExtension != null && newExtensions.any { it === oldExtension } -> kept += name
                else -> dropped += a
            }
        }
        val headEdit = TextEdit(anchor.block.head.first().loc, anchor.block.head.last().endLoc, head)
        // A body left with nothing becomes `{}`, whatever its shape was.
        val open = p.openBrace(anchor.block)
        val edits = if (kept.isEmpty() && dropped.isNotEmpty() && open != null) listOf(headEdit, TextEdit(open, anchor.block.endLoc, "{}"))
        else listOf(headEdit) + p.merge(dropped.map(p::delete))
        val named = anchor.key != null
        val i = s.rules.indexOfFirst { it.id == id }
        return step(edits, s.id, select = id, label = "Set the head of ${anchor.key ?: node.name} to $head", dropped = dropped.map { it.name.name }, added = emptyList()) { before, after ->
            val now = after.rules().firstOrNull { it.id == id }
            when {
                now == null -> "the planned edit removes '$id'"
                now.rule?.head != head || now.rule?.target != resolved.target -> "the planned edit does not give '$id' the head '$head'"
                kept.any { k -> rowOf(node, k) != rowOf(now, k) } ->
                    "the planned edit would change '$id.${kept.first { k -> rowOf(node, k) != rowOf(now, k) }}'"
                else -> sameRules(s.id, before.rules().filterIndexed { k, _ -> k != i }, after.rules().filterIndexed { k, _ -> k != i }, named)
            }
        }
    }

    /** A preset key as the planner writes it, from [keyText] (an identifier or a string), and the preset's name. */
    private fun presetKey(keyText: String): Pair<String, String> {
        val key = keyText.trim()
        if (key.isEmpty()) refuse("a preset needs a name")
        val name = if (key.startsWith("\"")) {
            val value = EditPlanner.parseLiteral(key) as? xdl.data.ast.StringValue ?: refuse("'$key' is not a preset name")
            value.value
        } else key
        if (!PRESET_NAME.matches(name)) refuse("'$name' is not a preset name; a preset is named by an identifier")
        // The planner writes a quoted name bare when it reads as the same name bare
        // (`docs/specs/visual-editor-edits.md` §7.3).
        return (if (isBareKey(name)) name else key) to name
    }

    // endregion

    // region Check

    private fun step(
        edits: List<TextEdit>,
        slot: String,
        select: String,
        label: String,
        dropped: List<String>? = null,
        added: List<String>? = null,
        verify: (Node, Node) -> String?,
    ): Step {
        p.chain += slot
        return Step(
            edits, Promise(emptySet()), p.chain.toSet(), label = label, dropped = dropped, added = added, select = select,
            containerCheck = ContainerCheck(slot, verify),
        )
    }

    private fun Node.rules() = children.filter { it.kind == NodeKind.RULE }

    /**
     * What a rule shows (`docs/specs/visual-editor-edits.md` §8.2): its head, what the head resolves to, and the nodes
     * of its body, without ids or ranges.
     */
    private fun sig(n: Node, named: Boolean): List<Any?> = listOf(
        n.kind, if (named) n.name else null, n.state, n.value, n.branch, n.rule?.head, n.rule?.target, n.rule?.problem != null,
        n.children.map { sig(it, true) },
    )

    private fun rowOf(rule: Node, name: String): List<Any?>? =
        rule.children.firstOrNull { it.name == name }?.let { listOf(it.state, it.value, it.branch, it.children.map { c -> sig(c, true) }) }

    private fun sameRules(sid: String, expected: List<Node>, actual: List<Node>, named: Boolean = false): String? {
        if (expected.size != actual.size) return "the planned edit to '$sid' would change its other rules"
        val k = expected.indices.firstOrNull { sig(expected[it], named) != sig(actual[it], named) } ?: return null
        return "the planned edit to '$sid' would also change '${actual[k].id}'"
    }

    // endregion

    private companion object {
        val HEAD_COMPONENT = Regex("[A-Za-z_][A-Za-z0-9_-]*(\\.[A-Za-z_][A-Za-z0-9_-]*)*")
        val PRESET_NAME = Regex("[A-Za-z_][A-Za-z0-9_-]*")
    }
}
