package xdl.editor

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.editor.EditSession.Companion.op
import xdl.editor.model.ContainerShape
import xdl.editor.model.Control
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpKind
import xdl.editor.model.EditPlan
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.SourceKind

/**
 * The promises of the planner (`docs/specs/visual-editor-edits.md` §1, §4, §7.4 and §8.2). They are checked for
 * each operation that `offered` gives on each node of the model of each document of [ScenarioCorpus]. `offered` is
 * this spec's reading of what a client offers. Each plan is a refusal with a reason, or edits that:
 *
 * - do not overlap, and lie in the text;
 * - leave a document that parses and has a definition;
 * - select a node of the next model;
 * - change no node outside the scope of the edit.
 *
 * A golden asserts what one operation writes.
 */
class PlannerInvariantsSpec : FunSpec({

    /** A literal of [control]'s type other than [current], as a field would send it. */
    fun literalFor(control: Control, current: String?): String? = when (control) {
        Control.Bool -> if (current == "true") "false" else "true"
        is Control.Number -> {
            val lo = control.min
            val candidate = if (lo != null) (if (control.minInclusive) lo else lo + 1) else 1.0
            if (control.integral) candidate.toLong().toString() else candidate.toString()
        }
        is Control.Text -> if (control.symbol) ":zz" else "\"zz\""
        is Control.Choice -> control.values.firstOrNull { it != current } ?: control.values.firstOrNull()
        else -> null
    }

    /** The ops that a client offers on [node], a child of [parent] in [model], with their arguments. */
    fun offered(model: xdl.editor.model.EditorModel, node: Node, parent: Node?): List<EditOp> = buildList {
        val id = node.id
        val control = node.type.control
        val container = node.container
        when (node.kind) {
            NodeKind.ROOT -> {
                for (r in model.roots) add(op("switchRoot", "", root = r.spelling))
                for (p in model.rootPresets) add(op("applyPreset", "", preset = p.name))
                if (node.presetApplied != null) add(op("clearPreset", ""))
            }
            NodeKind.PROPERTY -> {
                if (node.ruleSlot) {
                    val head = node.heads.firstOrNull()?.spelling
                    if (head != null) {
                        if (control is Control.MapOf) add(op("addPreset", id, key = "zzNew", head = head)) else {
                            add(op("addRule", id, head = head))
                            add(op("addRule", id, head = head, at = "start"))
                        }
                    }
                    if (node.written != null) add(op("reset", id))
                    return@buildList
                }
                if (node.restriction != null) return@buildList
                if (container == ContainerShape.OPS) {
                    node.ops.forEach { add(op("addOp", id, opName = it)) }
                }
                if (container != null && node.state != NodeState.REMOVED && node.state != NodeState.CONFLICT) {
                    val c = (control as? Control.Union)?.branches?.firstOrNull { it.label == node.branch }?.control ?: control
                    if (c is Control.MapOf) {
                        val key = literalFor(c.key, null) ?: "\"zz\""
                        val value = c.value
                        if (value is Control.Union) value.branches.forEach { add(op("addEntry", id, key = key, branch = it.label)) }
                        else add(op("addEntry", id, key = key, literal = literalFor(value, null)))
                    } else if (c is Control.ListOf) {
                        val element = c.element
                        if (element is Control.Union) element.branches.forEach { add(op("addElement", id, branch = it.label)) }
                        else {
                            add(op("addElement", id, literal = literalFor(element, null)))
                            add(op("addElement", id, literal = literalFor(element, null), at = "start"))
                        }
                    }
                    if (node.source?.kind.let { it != null && it != SourceKind.CONFIG }) add(op("own", id))
                }
                when (node.state) {
                    NodeState.SET_HERE, NodeState.INVALID, NodeState.CONFLICT -> if (node.written != null) add(op("reset", id))
                    NodeState.INHERITED -> if (container == null) add(op("override", id))
                    else -> {}
                }
                if (node.state == NodeState.NOT_SET || node.state == NodeState.MISSING) add(op("add", id))
                if (control is Control.Union) {
                    control.branches.forEach { add(op("switchBranch", id, branch = it.label)) }
                } else if (control !is Control.Record && container == null) {
                    literalFor(control, node.value)?.let { add(op("set", id, literal = it)) }
                } else if (control is Control.Record) {
                    add(op("set", id, literal = "{}"))
                }
                node.presets.forEach { add(op("applyPreset", id, preset = it.name)) }
                if (node.presetApplied != null) add(op("clearPreset", id))
            }
            NodeKind.EXTENSION -> {
                add(op(if (node.state == NodeState.ACTIVE) "deactivate" else "activate", id))
                node.presets.forEach { add(op("applyPreset", id, preset = it.name)) }
                if (node.presetApplied != null) add(op("clearPreset", id))
            }
            NodeKind.ELEMENT, NodeKind.ENTRY -> {
                if (parent?.restriction != null) return@buildList
                if (node.restorable) add(op("restoreElement", id))
                if (node.removable) add(op("removeElement", id))
                if (node.kind == NodeKind.ENTRY && node.state == NodeState.INHERITED && control !is Control.Record) add(op("override", id))
                if (node.kind == NodeKind.ENTRY && node.written != null) {
                    val keyControl = ((parent?.type?.control as? Control.MapOf) ?: (parent?.type?.control as? Control.Union)?.branches?.firstOrNull { it.label == "[:]" }?.control as? Control.MapOf)?.key
                    add(op("renameKey", id, key = keyControl?.let { literalFor(it, null) } ?: "\"zz\""))
                    add(op("reset", id))
                }
                if (node.kind == NodeKind.ELEMENT && parent != null && node.state != NodeState.REMOVED) {
                    val live = parent.children.filter { it.state != NodeState.REMOVED }
                    val i = live.indexOfFirst { it.id == id }
                    for (j in live.indices) if (j != i) add(op("moveElement", id, index = j))
                    add(op("addElement", parent.id, index = i, literal = literalFor(control, null), branch = (control as? Control.Union)?.branches?.firstOrNull()?.label))
                }
                if (control is Control.Union) {
                    control.branches.forEach { add(op("switchBranch", id, branch = it.label)) }
                } else if (control !is Control.Record && node.container == null) {
                    literalFor(control, node.value)?.let { add(op("set", id, literal = it)) }
                }
            }
            NodeKind.RULE -> {
                val preset = node.rule?.preset != null
                add(op(if (preset) "removePreset" else "removeRule", id))
                if (preset) add(op("renameKey", id, key = "zzRenamed"))
                parent?.heads?.forEach { add(op("setHead", id, head = it.spelling)) }
                if (!preset && parent != null) {
                    val i = parent.children.indexOfFirst { it.id == id }
                    for (j in parent.children.indices) if (j != i) add(op("moveRule", id, index = j))
                }
            }
            NodeKind.OP -> {
                val ops = parent?.children?.filter { it.kind == NodeKind.OP }.orEmpty()
                val i = ops.indexOfFirst { it.id == id }
                for (j in ops.indices) if (j != i) add(op("moveOp", id, index = j))
                if (node.removable) add(op("removeOp", id))
                if (control is Control.MapOf && node.name != "remove") add(op("addEntry", id, key = literalFor(control.key, null) ?: "\"zz\"", literal = literalFor(control.value, null)))
                else {
                    val element = (control as? Control.ListOf)?.element ?: (control as? Control.MapOf)?.key
                    if (element is Control.Union) add(op("addElement", id, branch = element.branches.first().label))
                    else add(op("addElement", id, literal = element?.let { literalFor(it, null) }))
                }
            }
        }
    }

    /** Every node with its parent and its ancestors, preorder. */
    fun walk(root: Node): List<Triple<Node, Node?, List<Node>>> = buildList {
        fun go(n: Node, ancestors: List<Node>) {
            add(Triple(n, ancestors.lastOrNull(), ancestors))
            n.children.forEach { go(it, ancestors + n) }
        }
        go(root, emptyList())
    }

    /**
     * What [n] shows, as a line, without its ranges and the location of its source. It holds the fields that the
     * check of `docs/specs/visual-editor-edits.md` §4 compares, and more. With [withMessages], it also holds the
     * diagnostics and the warnings, which §4 does not compare. The caller leaves them out for an ancestor of the
     * edited node, since a missing required property is reported on its block. For example,
     * `reset services[0].name` puts "missing required property 'name'" on `services`.
     */
    fun line(n: Node, withMessages: Boolean): String = listOf(
        n.kind, n.name, n.state, n.value, n.branch, n.source?.copy(at = null), n.type.label, n.plane, n.removable, n.restorable,
        n.presetApplied, n.activatedBy?.copy(at = null), n.restriction?.copy(at = null), n.ops, n.rule?.let { Triple(it.head, it.target, it.preset) },
        if (withMessages) n.diagnostics else null, if (withMessages) n.warnings else null,
    ).joinToString("|")

    fun under(id: String, ancestor: String) = id == ancestor || id.startsWith("$ancestor.") || id.startsWith("$ancestor[") || id.startsWith("$ancestor{")

    for (doc in ScenarioCorpus.docs) {
        test(doc.label) {
            val s = doc.session()
            val model = s.model()
            val root = model.root ?: return@test
            // The nodes under an available extension (`docs/specs/visual-editor-model.md` §10) and under an unset
            // record (§13), whose ops the planner refuses with a reason of its own.
            fun shownUnder(opens: (Node) -> Boolean) = buildSet {
                fun go(n: Node, inside: Boolean) {
                    if (inside) add(n.id)
                    n.children.forEach { go(it, inside || opens(n)) }
                }
                go(root, false)
            }
            fun isAvailableExtension(n: Node) = n.kind == NodeKind.EXTENSION && n.state == NodeState.AVAILABLE
            fun isUnsetRecord(n: Node) = n.kind == NodeKind.PROPERTY && (n.state == NodeState.NOT_SET || n.state == NodeState.MISSING) && n.children.isNotEmpty()
            val underAvailableExtension = shownUnder(::isAvailableExtension)
            val underUnsetRecord = shownUnder(::isUnsetRecord)
            val beforeNodes = walk(root).associate { (n, _, _) -> n.id to n }
            var planned = 0
            var refused = 0
            for ((node, parent, ancestors) in walk(root)) {
                val slot = EditPlanner.ruleSlotOf(root, node.id)
                for (o in offered(model, node, parent)) {
                    val plan = s.plan(o)
                    withClue("${doc.label}: $o on '${node.id}' → $plan") {
                        when (plan) {
                            is EditPlan.Refused -> {
                                refused++
                                plan.reason.isNotBlank() shouldBe true
                                if (node.id in underAvailableExtension) plan.reason.startsWith("activate '") shouldBe true
                                else if (node.id in underUnsetRecord) plan.reason.startsWith("add '") shouldBe true
                            }
                            is EditPlan.Planned -> {
                                planned++
                                (node.id !in underAvailableExtension) shouldBe true
                                (node.id !in underUnsetRecord) shouldBe true
                                // See `docs/specs/visual-editor-edits.md` §1 for the edits of a plan.
                                val sorted = plan.edits.sortedBy { it.start }
                                sorted.all { it.start in 0..it.end && it.end <= doc.config.length } shouldBe true
                                sorted.zipWithNext().all { (a, b) -> a.end <= b.start } shouldBe true
                                val after = applyEdits(doc.config, plan)
                                (Parser.parse("after", after) is ParseResult.Valid) shouldBe true
                                val afterModel = s.at(after).model()
                                val afterRoot = afterModel.root.shouldNotBeNull()
                                val selected = EditPlanner.find(afterRoot, plan.select ?: o.node).shouldNotBeNull()
                                plan.label.isNotBlank() shouldBe true
                                // The node that a removal selects (`EditPlanner.afterRemove`), compared by its kind,
                                // its value and its key, and not by its id.
                                if (o.kind in setOf(EditOpKind.REMOVE_ELEMENT, EditOpKind.REMOVE_OP, EditOpKind.REMOVE_RULE, EditOpKind.REMOVE_PRESET)) {
                                    val container = parent.shouldNotBeNull()
                                    val live = container.children.filter { it.kind == node.kind && it.state != NodeState.REMOVED }
                                    val next = live.getOrNull(live.indexOfFirst { it.id == node.id } + 1)
                                    withClue("selection after removing '${node.id}'") {
                                        if (next == null) selected.id shouldBe container.id
                                        else {
                                            selected.kind shouldBe next.kind
                                            selected.value shouldBe next.value
                                            selected.rule?.preset shouldBe next.rule?.preset
                                            if (node.kind == NodeKind.ENTRY) selected.name shouldBe next.name
                                        }
                                    }
                                }
                                // The check of `docs/specs/visual-editor-edits.md` §4 and §7.4. The scope is the
                                // row, or its container for an item op, with the unwritten blocks that the edit writes
                                // through (§6.2). This check skips an op on the root, and an edit in a rule slot,
                                // whose consequences reach past the row (§8.2).
                                val rootOp = o.kind == EditOpKind.SWITCH_ROOT || (node.kind == NodeKind.ROOT)
                                if (!rootOp && slot == null) {
                                    val scope = when (node.kind) {
                                        NodeKind.ELEMENT, NodeKind.ENTRY, NodeKind.OP -> ancestors.lastOrNull { it.kind == NodeKind.PROPERTY }?.id ?: node.id
                                        else -> node.id
                                    }
                                    // The unwritten blocks on the path to the node, and the container of an
                                    // unwritten entry or element. A write through the entry (`put`) can change the
                                    // source of that container, for example from a layer's to `COMPOSED`
                                    // (`docs/specs/visual-editor-model.md` §6).
                                    val chain = ancestors.filter { it.kind != NodeKind.ROOT && it.written == null }.map { it.id } +
                                        ancestors.zipWithNext().filter { (_, c) -> c.written == null && (c.kind == NodeKind.ENTRY || c.kind == NodeKind.ELEMENT) }.map { it.first.id }
                                    val afterNodes = walk(afterRoot).associate { (n, _, _) -> n.id to n }
                                    val onPath = ancestors.map { it.id }.toSet()
                                    for ((id, n) in beforeNodes) {
                                        if (under(id, scope) || chain.any { under(id, it) }) continue
                                        val messages = id !in onPath
                                        withClue("node '$id' changed") { afterNodes[id]?.let { line(it, messages) } shouldBe line(n, messages) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            println("${doc.label}: $planned planned, $refused refused")
        }
    }
})
