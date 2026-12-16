package xdl.editor

import xdl.data.ast.Block
import xdl.data.ast.NamedBlock
import xdl.data.ast.PropertyAssignment
import xdl.defaults.PresetLayer
import xdl.editor.EditPlanner.ContainerCheck
import xdl.editor.EditPlanner.Promise
import xdl.editor.EditPlanner.Shape
import xdl.editor.EditPlanner.Step
import xdl.editor.EditPlanner.article
import xdl.editor.EditPlanner.find
import xdl.editor.EditPlanner.refuse
import xdl.editor.EditPlanner.where
import xdl.editor.model.Control
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.PresetChoice
import xdl.editor.model.SourceKind
import xdl.editor.model.TextEdit
import xdl.eval.EffectiveContainerContribution
import xdl.eval.EffectiveRecord
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedList
import xdl.eval.MapComposedCell
import xdl.eval.ListComposedCell
import xdl.eval.ContainerContribution
import xdl.eval.ExtensibleScope
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRoot
import xdl.eval.ResolvedUnion
import xdl.eval.declaredProperties
import xdl.eval.kindLabel
import xdl.eval.renderTypeName
import xdl.lsp.PresetItems

/**
 * The planner of the preset ops of `docs/specs/visual-editor-edits.md` §9. `applyPreset` writes a preset's name at the
 * head of the root, of a property's value or of an activation. `clearPreset` turns an invocation back into the plain
 * value that it shows, with the preset's contributions written as this document's.
 */
internal class PresetEdits(private val p: EditPlanner.Planning) {

    private val node get() = p.node
    private val id get() = p.id

    fun apply(name: String): Step {
        if (node.kind != NodeKind.ROOT && inDefaultsRule()) refuse("'$id' is in a defaults rule; only a preset's body may name another preset")
        return when (node.kind) {
            NodeKind.ROOT -> applyRoot(name)
            NodeKind.PROPERTY -> applyValue(name)
            NodeKind.EXTENSION -> applyActivation(name)
            else -> refuse("applyPreset applies to the root, a property or an extension; '$id' is ${article(node.kind)}")
        }
    }

    /**
     * Whether the node lies in a rule of a `[default]` slot, whose body references no preset
     * (`docs/specs/presets-spec.md` §14).
     */
    private fun inDefaultsRule(): Boolean {
        val root = p.before.indexed.model.root ?: return false
        val slot = EditPlanner.ruleSlotOf(root, id)?.takeIf { it != id }?.let { find(root, it) } ?: return false
        return slot.type.label.removeSuffix("?") == "[default]"
    }

    /**
     * The step of `clearPreset` (`docs/specs/visual-editor-edits.md` §9.1). It refuses some of the containers that the
     * preset composes into (§8.3c). Among them is one written in this document over the preset's contribution; see
     * the `TODO` in [writeInto].
     */
    fun clear(): Step {
        if (node.kind != NodeKind.ROOT && node.kind != NodeKind.PROPERTY && node.kind != NodeKind.EXTENSION) {
            refuse("clearPreset applies to the root, a property or an extension; '$id' is ${article(node.kind)}")
        }
        // The preset of `Node.invokedPreset` is not an invocation of this document
        // (`docs/specs/visual-editor-model.md` §9). The document writes no head for `clearPreset` to turn back.
        node.invokedPreset?.let { refuse("'$id' inherits preset '${it.name}' and writes nothing to detach; clear it where the value is written") }
        val applied = node.presetApplied ?: refuse("${where()} applies no preset")
        val head = plainHead()
        val plain = p.intermediateAnalysis(head.edit)
        val plainNode = plain?.indexed?.model?.root?.let { find(it, id) }
        val edits = mutableListOf<TextEdit>()
        val keys = mutableSetOf<String>()
        edits += writeInto(node, plainNode, applied, keys)
        edits += head.typed?.let { typed -> typed(keys) } ?: head.edit
        val label = if (node.kind == NodeKind.ROOT) "Clear preset $applied" else "Clear preset $applied from ${node.displayName ?: node.name}"
        return Step(
            edits.sortedBy { it.start }, Promise(emptySet()), p.chain.toSet(), label,
            containerCheck = ContainerCheck(id) { before, after -> verifyCleared(applied, before, after) },
        )
    }

    // region applyPreset

    private fun applyRoot(name: String): Step {
        if (node.presetApplied == name) refuse("the document's root already applies preset '$name'")
        val layer = offered(p.before.indexed.model.rootPresets, name, "the document's root")
        val target = layer.scope as ResolvedRoot
        return p.rewriteRoot(name, target, "Apply preset ${display(layer)}", preset = name)
    }

    /**
     * The key of the preset whose body holds the target, if any, which `applyPreset` refuses there
     * (`docs/specs/visual-editor-edits.md` §8.3c).
     */
    private fun ownKey(): String? = EditPlanner.ancestorsOf(p.before.indexed.model.root!!, id).lastOrNull { it.kind == NodeKind.RULE }?.rule?.preset

    private fun applyValue(name: String): Step {
        val slot = p.slot("applyPreset", NodeKind.PROPERTY)
        if (node.presetApplied == name) refuse("'$id' already applies preset '$name'")
        if (name == ownKey()) refuse("'$name' is the preset being defined; a preset cannot invoke itself")
        val layer = offered(node.presets, name, "'$id'")
        val target = layer.scope as ResolvedRecord
        val written = slot.written
        val kept = mutableListOf<String>()
        val dropped = mutableListOf<String>()
        val edit = if (written == null) {
            p.insertThrough(slot, id) { "${slot.name} $name {}" }
        } else {
            val value = written.value
            val current = slot.effective?.value as? EffectiveRecord
            if (value is Block && current?.type === target) {
                // The block is already of the preset's record, and stays as written, as the overrides of the
                // invocation (`docs/specs/visual-editor-edits.md` §9.1).
                kept += value.properties.map { it.name.name }
                if (value is NamedBlock) TextEdit(value.head.first().loc, value.head.last().endLoc, name)
                else TextEdit(value.loc, value.loc, "$name ")
            } else {
                val block = value as? Block
                val oldScope = current?.type as? ExtensibleScope
                val items = block?.properties.orEmpty().filter { a -> keeps(a, oldScope, target) }
                kept += items.map { it.name.name }
                dropped += block?.properties.orEmpty().filter { it !in items }.map { it.name.name }
                val singleLine = p.text.substring(value.loc, value.endLoc).indexOf('\n') < 0
                val shape = Shape(singleLine, p.indentOf(p.lineStart(value.loc)), p.lineWidth)
                val text = "$name " + EditPlanner.block(shape, items.map { a -> { _: Shape -> p.text.substring(a.name.loc, a.value.endLoc) } }, name.length + 1)
                TextEdit(value.loc, value.endLoc, text)
            }
        }
        return Step(
            listOf(edit), Promise(emptySet()), p.chain.toSet(), "Apply preset ${display(layer)} to ${node.displayName ?: node.name}",
            dropped = dropped,
            // The preset's record supplies the values (`docs/specs/visual-editor-edits.md` §9.1).
            added = emptyList(),
            containerCheck = ContainerCheck(id) { before, after ->
                when {
                    after.state != NodeState.SET_HERE || after.presetApplied != name ->
                        "the planned edit leaves '$id' ${after.state}${after.presetApplied?.let { " applying '$it'" } ?: ""}, not SET_HERE applying '$name'"
                    else -> kept.firstOrNull { k ->
                        val b = before.children.firstOrNull { it.name == k }
                        val a = after.children.firstOrNull { it.name == k }
                        a == null || a.value != b?.value || a.state != NodeState.SET_HERE
                    }?.let { "the planned edit would change '$id.$it'" }
                }
            },
        )
    }

    /**
     * Whether `applyPreset` keeps the written property [a] (`docs/specs/visual-editor-edits.md` §9.1). [target]
     * declares a kept property with the type that [oldScope] declares it with, when [oldScope] declares it. It keeps no
     * value of another type that [target] accepts, which `switchBranch` and `switchRoot` keep.
     */
    private fun keeps(a: PropertyAssignment, oldScope: ExtensibleScope?, target: ResolvedRecord): Boolean {
        val new = target.declaredProperties.firstOrNull { it.name == a.name.name } ?: return false
        val old = oldScope?.declaredProperties?.firstOrNull { it.name == a.name.name } ?: return true
        return renderTypeName(old.type) == renderTypeName(new.type)
    }

    private fun applyActivation(name: String): Step {
        val slot = p.slot("applyPreset", NodeKind.EXTENSION)
        if (node.presetApplied == name) refuse("'$id' already applies preset '$name'")
        if (name == ownKey()) refuse("'$name' is the preset being defined; a preset cannot invoke itself")
        // An extension that the bundle of a preset activates, and that this document does not write, is already
        // activated in this body. An extension that a default activates takes the preset as the activation of this
        // document (`docs/specs/visual-editor-edits.md` §9.1, "Activation position").
        val activatingPreset = node.activatedBy?.preset
        if (node.state == NodeState.ACTIVE && slot.written == null && activatingPreset != null) {
            refuse("'$id' is activated by preset '$activatingPreset'; applying preset '$name' would activate it twice")
        }
        val layer = offered(node.presets, name, "'$id'")
        val edit = slot.written?.let { TextEdit(it.name.loc, it.name.endLoc, name) }
            ?: p.insertThrough(slot, id) { "$name {}" }
        return Step(
            listOf(edit), Promise(emptySet()), p.chain.toSet(), "Apply preset ${display(layer)} to ${node.displayName ?: node.name}",
            dropped = emptyList(),
            added = emptyList(),
            containerCheck = ContainerCheck(id) { _, after ->
                if (after.state == NodeState.ACTIVE && after.presetApplied == name) null
                else "the planned edit leaves '$id' ${after.state}${after.presetApplied?.let { " applying '$it'" } ?: ""}, not ACTIVE applying '$name'"
            },
        )
    }

    /**
     * The live preset [name] when [choices] offer it. Otherwise refuses the operation with the reason
     * (`docs/specs/visual-editor-edits.md` §9.3).
     */
    private fun offered(choices: List<PresetChoice>, name: String, at: String): PresetLayer {
        if (choices.any { it.name == name }) return p.presets[name] as PresetLayer
        val layer = p.presets[name] as? PresetLayer
        if (layer != null && layer.shadowedBy == null) {
            refuse("preset '$name' targets ${layer.scope.kindLabel} ${PresetItems.targetName(layer.scope)}, not $at")
        }
        refuse("no preset '$name' applies to $at; " + if (choices.isEmpty()) "it has none" else "its presets are ${choices.joinToString(", ") { it.name }}")
    }

    private fun display(layer: PresetLayer): String = EditorModelBuilder.presetChoice(layer).displayName ?: layer.name

    private fun where(): String = if (node.kind == NodeKind.ROOT) "the document's root" else "'$id'"

    // endregion

    // region clearPreset

    /**
     * The edit that writes the plain head. For a union property, [typed] replaces [edit] when the set of written keys
     * is known. The head then names the record when another record branch also accepts those keys
     * (`docs/specs/visual-editor-edits.md` §6.2).
     */
    private class PlainHead(val edit: TextEdit, val typed: ((Set<String>) -> TextEdit)? = null)

    private fun plainHead(): PlainHead = when (node.kind) {
        NodeKind.ROOT -> {
            val body = p.before.file.bodies.single()
            val root = p.before.definition?.root ?: refuse("the document has no definition to edit")
            val spelling = p.before.indexed.model.roots.firstOrNull { p.registry.rootAtTopLevel(it.spelling) === root }?.spelling
                ?: refuse("the root '${root.blockName}' has no head that reaches it alone")
            PlainHead(TextEdit(body.head.first().loc, body.head.last().endLoc, spelling))
        }
        NodeKind.EXTENSION -> {
            val slot = p.anchors[id] as Anchor.Slot
            val written = slot.written ?: refuse("'$id' applies no preset")
            if (written.value !is Block) refuse("the activation of '$id' is not a block")
            PlainHead(TextEdit(written.name.loc, written.name.endLoc, slot.extension!!.blockName))
        }
        else -> {
            val slot = p.anchors[id] as Anchor.Slot
            val value = slot.written?.value as? NamedBlock ?: refuse("'$id' applies no preset")
            val open = p.openBrace(value) ?: refuse("cannot find the opening brace of '$id'")
            val anonymous = TextEdit(value.head.first().loc, open, "")
            val union = slot.property!!.type as? ResolvedUnion
            val record = (slot.effective?.value as? EffectiveRecord)?.type as? ResolvedRecord
            val typed = if (union == null || record == null) null else { keys: Set<String> ->
                val head = typedHead(union, record, keys, p.registry)
                if (head.isNotEmpty()) TextEdit(anonymous.start, open, head) else anonymous
            }
            PlainHead(anonymous, typed)
        }
    }

    /**
     * The edits that write into the written block of [before] what the preset [applied] gave.
     *
     * [plain] is the same node with only its head made plain. This function writes each child whose subtree differs
     * from its counterpart in [plain], into the child when it is written. It inserts the unwritten ones by the
     * placement of `docs/specs/visual-editor-edits.md` §3, each run of them between two written siblings in one edit.
     * [keys] collects the top-level names written in the block after the edits.
     *
     * It refuses the plan at a written child that differs, unless the child is a record or an extension written as a
     * block. See the `TODO` in the body.
     */
    private fun writeInto(before: Node, plain: Node?, applied: String, keys: MutableSet<String>? = null): List<TextEdit> {
        val edits = mutableListOf<TextEdit>()
        val runs = mutableListOf<MutableList<Pair<Anchor.Slot, (Shape) -> String>>>()
        var run: MutableList<Pair<Anchor.Slot, (Shape) -> String>>? = null
        for (child in before.children) {
            if (child.kind != NodeKind.PROPERTY && child.kind != NodeKind.EXTENSION) continue
            val slot = p.anchors[child.id] as? Anchor.Slot ?: continue
            val counterpart = plain?.children?.firstOrNull { it.id == child.id }
            val written = slot.written
            if (written != null) {
                run = null
                keys?.add(child.name)
                if (child.presetApplied != null || !differs(child, counterpart, plain != null)) continue
                // TODO: Merge the preset's ops into the text of a container written in the document over the
                // preset's contribution. Today `clearPreset` refuses it.
                if (written.value !is Block || child.type.control is Control.ListOf || child.type.control is Control.MapOf) containerRefusal(child, applied)
                edits += writeInto(child, counterpart, applied)
                continue
            }
            val render = render(child, counterpart, plain != null, applied) ?: continue
            keys?.add(child.name)
            if (run == null) run = mutableListOf<Pair<Anchor.Slot, (Shape) -> String>>().also { runs += it }
            run += slot to render
        }
        for (items in runs) {
            val first = items.first().first
            edits += p.insert(first, first.prefix + first.name) { shape ->
                items.joinToString(if (shape.singleLine) ", " else "\n${shape.indent}") { it.second(shape) }
            }
        }
        return edits
    }

    /** The text of an unwritten [child] that the preset gave, or null when it gave nothing there. */
    private fun render(child: Node, plain: Node?, plainPresent: Boolean, applied: String): ((Shape) -> String)? {
        if (!differs(child, plain, plainPresent)) return null
        if (child.kind == NodeKind.EXTENSION) {
            if (child.state != NodeState.ACTIVE) return null
            val items = child.children.mapNotNull { c -> render(c, plain?.children?.firstOrNull { it.id == c.id }, plain?.state == NodeState.ACTIVE, applied)?.let { c to it } }
            return { shape -> "${child.name} ${EditPlanner.block(shape, items.map { it.second }, child.name.length + 1)}" }
        }
        when (child.type.control) {
            is Control.ListOf, is Control.MapOf -> {
                // The preset contributes ops, and the same ops are written in the document as its own
                // (`docs/specs/visual-editor-edits.md` §8.3c). In a rule body, the planner reads the ops from the
                // contribution of the display tree. In the config, it reads them from the cell of the preset's layer.
                val slot = p.anchors[child.id] as? Anchor.Slot
                val contribution = (slot?.effective?.value as? EffectiveContainerContribution)?.contribution
                    ?: layerContribution(slot, child, applied)
                val ops = contribution?.let { ContributionLiterals.ops(it, p.registry) } ?: containerRefusal(child, applied)
                return { _ -> "${child.name} ${ContributionLiterals.opRecord(ops)}" }
            }
            else -> Unit
        }
        if (child.children.isNotEmpty()) {
            val counterpartHasValue = plain != null && plain.children.isNotEmpty()
            val items = child.children.mapNotNull { c ->
                render(c, plain?.children?.firstOrNull { it.id == c.id }, counterpartHasValue, applied)?.let { c to it }
            }
            val slot = p.anchors[child.id] as? Anchor.Slot
            val head = typedHead(slot?.property?.type, (slot?.effective?.value as? EffectiveRecord)?.type as? ResolvedRecord, items.mapTo(mutableSetOf()) { it.first.name }, p.registry)
            return { shape -> "${child.name} $head${EditPlanner.block(shape, items.map { it.second }, child.name.length + 1 + head.length)}" }
        }
        // The preset contributes this leaf in a shape that the tree does not show. Examples are a container's ops,
        // and a nested record read from a layer in a rule body. Nothing here can write it in place of the preset.
        if (child.source?.kind == SourceKind.PRESET && child.value == null && child.kind == NodeKind.PROPERTY) containerRefusal(child, applied)
        val value = child.value ?: return null
        return { _ -> "${child.name} $value" }
    }

    /**
     * Whether the subtree of [before] shows something that [plain] does not. [plainPresent] is false when the record
     * that holds [before] has no value after the head is made plain. Without a counterpart, only what a preset gave
     * counts, so that `clearPreset` writes no schema default of a record that the preset made present.
     */
    private fun differs(before: Node, plain: Node?, plainPresent: Boolean): Boolean {
        if (!plainPresent || plain == null) return before.source?.kind == SourceKind.PRESET ||
            before.children.any { differs(it, null, false) }
        if (before.state != plain.state || before.value != plain.value || before.branch != plain.branch || where(before) != where(plain)) return true
        return before.children.any { c -> differs(c, plain.children.firstOrNull { it.id == c.id }, true) } ||
            plain.children.any { c -> before.children.none { it.id == c.id } }
    }

    /**
     * What the preset [applied] contributes to the container [child] in the config, read from the cell of the
     * preset's layer.
     */
    private fun layerContribution(slot: Anchor.Slot?, child: Node, applied: String): ContainerContribution? {
        val scope = slot?.scope ?: return null
        val type = slot.property?.type ?: return null
        val layer = p.presets[applied] as? PresetLayer ?: return null
        // The bundle of a root preset keys what it reaches by its path from the root
        // (`docs/specs/composable-defaults-spec.md` §7.2). The path is the activations and the record values between
        // the root and the container, as the ancestors in the model spell them. A preset headed at the scope of the
        // container keys the cell at that scope.
        val root = p.before.indexed.model.root!!
        val ancestors = EditPlanner.ancestorsOf(root, child.id).drop(1)
        var node = layer.environment.root(layer.scope)
        for (a in ancestors) {
            val step = p.anchors[a.id] as? Anchor.Slot ?: break
            node = when {
                step.extension != null -> node?.child(step.extension.blockName, step.extension)
                step.property?.type is ResolvedRecord -> node?.child(step.property.name, step.property.type as ResolvedRecord)
                else -> null
            }
        }
        val cell = node?.takeIf { ancestors.size == ancestors.count { p.anchors[it.id] is Anchor.Slot } }?.cells?.get(child.name)
            ?: layer.environment.forScope(scope)[child.name]
        return when (cell) {
            is ListComposedCell -> (type as? ResolvedList)?.let { ContributionLiterals.contributionOf(cell, it) }
            is MapComposedCell -> (type as? ResolvedMap)?.let { ContributionLiterals.contributionOf(cell, it) }
            else -> null
        }
    }

    private fun containerRefusal(child: Node, applied: String): Nothing =
        refuse("'${child.id}' composes elements of preset '$applied'; clearing it would take container ops")

    /**
     * Why the plan of `clearPreset` breaks its promise (`docs/specs/visual-editor-edits.md` §9.2), or null when it
     * keeps it.
     */
    private fun verifyCleared(applied: String, before: Node, after: Node): String? {
        if (after.presetApplied != null) return "the planned edit leaves ${where()} applying preset '${after.presetApplied}'"
        fun walk(b: Node): String? {
            val a = find(after, b.id) ?: return "clearing preset '$applied' would remove '${b.id}'"
            // A leaf whose source is the preset, and a container that a preset's layer contributed, must be this
            // document's after the edit. The source of such a container is that layer's default, with the preset
            // named on it. A root preset's bundle names the nested preset that it invoked.
            val fromPreset = b.source?.kind == SourceKind.PRESET || b.source?.preset != null
            val same = a.kind == b.kind && a.value == b.value && a.branch == b.branch &&
                if (fromPreset) a.state == NodeState.SET_HERE && a.source?.kind == SourceKind.CONFIG
                else a.state == b.state && where(a) == where(b)
            if (!same && b !== before) return "clearing preset '$applied' would change '${b.id}'"
            return b.children.firstNotNullOfOrNull(::walk)
        }
        return walk(before)
    }

    // endregion
}
