package xdl.editor

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import xdl.editor.model.ContainerShape
import xdl.editor.model.Control
import xdl.editor.model.EditorModelJson
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.json.Json

/**
 * The invariants of the model (`docs/specs/visual-editor-model.md` §3 to §9), checked over the model of each
 * document of [ScenarioCorpus]. A golden asserts what one model is, and these tests assert what every model holds.
 * A scenario added for one feature then checks the others too.
 */
class ModelInvariantsSpec : FunSpec({

    val models = ScenarioCorpus.docs.map { it to it.session().model() }

    /** Every node of the tree with its parent (null for the root), preorder. */
    fun nodes(root: Node): List<Pair<Node, Node?>> = buildList {
        fun walk(n: Node, parent: Node?) {
            add(n to parent)
            n.children.forEach { walk(it, n) }
        }
        walk(root, null)
    }

    /** Runs [check] on each node of each model, with the document and the node id in the clue of a failure. */
    fun forEachNode(check: (ScenarioCorpus.Doc, Node, Node?) -> Unit) {
        for ((doc, model) in models) {
            val root = model.root ?: continue
            for ((node, parent) in nodes(root)) withClue("${doc.label}: node '${node.id}'") { check(doc, node, parent) }
        }
    }

    test("the corpus is not empty and every document models") {
        (models.size > 60) shouldBe true
    }

    test("every node id is unique and find resolves it to the node itself") {
        for ((doc, model) in models) {
            val root = model.root ?: continue
            val all = nodes(root).map { it.first }
            withClue(doc.label) {
                all.groupBy { it.id }.filterValues { it.size > 1 }.keys.shouldBeEmpty()
                for (n in all) (EditPlanner.find(root, n.id) === n) shouldBe true
            }
        }
    }

    test("a child's id extends its parent's by one step: `.name`, `[item]` or `{op}`") {
        forEachNode { _, node, parent ->
            if (parent == null) {
                node.id shouldBe ""
                node.kind shouldBe NodeKind.ROOT
            } else {
                val rest = node.id.removePrefix(parent.id)
                (node.id.startsWith(parent.id) && rest.isNotEmpty()) shouldBe true
                val step = rest.first()
                when (node.kind) {
                    NodeKind.PROPERTY, NodeKind.EXTENSION -> (step == '.' || parent.kind == NodeKind.ROOT) shouldBe true
                    NodeKind.ELEMENT, NodeKind.ENTRY, NodeKind.RULE -> step shouldBe '['
                    NodeKind.OP -> step shouldBe '{'
                    NodeKind.ROOT -> error("a root under a node")
                }
            }
        }
    }

    test("every written range lies in the document, holds its value range, and lies in the written parent's") {
        for ((doc, model) in models) {
            val root = model.root ?: continue
            val len = doc.config.length
            for ((node, parent) in nodes(root)) withClue("${doc.label}: node '${node.id}'") {
                node.written?.let { w ->
                    (0 <= w.start && w.start <= w.end && w.end <= len) shouldBe true
                    node.writtenValue?.let { v -> (w.start <= v.start && v.end <= w.end) shouldBe true }
                    parent?.written?.let { pw -> (pw.start <= w.start && w.end <= pw.end) shouldBe true }
                }
                node.writtenValue?.let { v -> (0 <= v.start && v.start <= v.end && v.end <= len) shouldBe true }
                node.rule?.headRange?.let { h ->
                    (0 <= h.start && h.start <= h.end && h.end <= len) shouldBe true
                    node.written?.let { w -> (w.start <= h.start && h.end <= w.end) shouldBe true }
                }
            }
        }
    }

    test("`container` is set exactly on list- and map-valued nodes, a union's list or map branch included") {
        forEachNode { _, node, _ ->
            val control = node.type.control
            val containerTyped = control is Control.ListOf || control is Control.MapOf
            val containerBranch = control is Control.Union && (node.branch == "[]" || node.branch == "[:]")
            // See `docs/specs/visual-editor-model.md` §6 for the list and map nodes that have no `container`.
            (node.container != null) shouldBe ((containerTyped || containerBranch) && !node.ruleSlot && node.kind != NodeKind.OP)
            if (node.container == ContainerShape.VALUE) {
                node.children.all { it.kind == NodeKind.ELEMENT || it.kind == NodeKind.ENTRY || it.kind == NodeKind.RULE } shouldBe true
            }
            if (node.container == ContainerShape.OPS) node.children.all { it.kind == NodeKind.OP } shouldBe true
        }
    }

    test("`ops` is non-empty exactly on an OPS container, and names only the type's ops") {
        val listOps = setOf("seed", "prepend", "append", "remove", "reset", "restrict")
        val mapOps = setOf("seed", "put", "remove", "reset", "restrict")
        val seedSettingOps = setOf("seed", "reset", "restrict")
        forEachNode { _, node, _ ->
            (node.ops.isNotEmpty()) shouldBe (node.container == ContainerShape.OPS)
            if (node.ops.isNotEmpty()) {
                val allowed = if (node.type.control is Control.MapOf) mapOps else listOps
                node.ops.filterNot { it in allowed }.shouldBeEmpty()
                // Only the ops written in this document count as present, which is an open question of
                // `docs/specs/visual-editor-model.md` §8.3.
                val ownSeedSetting = node.children.filter { it.state == NodeState.SET_HERE }.count { it.name in seedSettingOps }
                node.ops.count { it in seedSettingOps } shouldBe if (ownSeedSetting == 0) 3 else 0
            }
        }
    }

    test("`branch` is set exactly on a union-typed node with a value, in the union's own vocabulary") {
        forEachNode { _, node, _ ->
            val union = node.type.control as? Control.Union
            if (node.branch != null) {
                (union != null) shouldBe true
                union!!.branches.map { it.label }.contains(node.branch) shouldBe true
            }
            if (union != null && node.state == NodeState.INHERITED) (node.branch != null) shouldBe true
            if (union != null && node.state == NodeState.SET_HERE && node.diagnostics.isEmpty() && node.rule == null) (node.branch != null) shouldBe true
            if (node.state == NodeState.NOT_SET || node.state == NodeState.MISSING || node.state == NodeState.AVAILABLE) node.branch shouldBe null
        }
    }

    test("`activatedBy` sits only on an active extension, written here only as the very preset that activates it") {
        forEachNode { _, node, _ ->
            node.activatedBy?.let { by ->
                node.kind shouldBe NodeKind.EXTENSION
                node.state shouldBe NodeState.ACTIVE
                // An activation that a preset's bundle makes and that is written in this document, such as `deps` in
                // `editor-scenarios/presets-in-pickers.yaml` (`docs/specs/visual-editor-model.md` §6).
                if (node.written != null) node.presetApplied shouldBe by.preset
            }
            node.activatedByPreset?.let { p ->
                node.activatedBy!!.preset shouldBe p.name
            }
        }
    }

    test("the container facts sit where §7.1 puts them: plane on live elements, removable off removed, restorable on removed") {
        forEachNode { _, node, parent ->
            if (node.plane != null) {
                node.kind shouldBe NodeKind.ELEMENT
                (node.state != NodeState.REMOVED) shouldBe true
            }
            if (node.restorable) node.state shouldBe NodeState.REMOVED
            if (node.removable) (node.state != NodeState.REMOVED) shouldBe true
            if (node.state == NodeState.REMOVED) {
                (node.kind == NodeKind.ELEMENT || node.kind == NodeKind.ENTRY) shouldBe true
                node.id.contains("[removed:") shouldBe true
                node.written shouldBe null
            }
            if (node.kind == NodeKind.ELEMENT || node.kind == NodeKind.ENTRY) {
                (parent != null && (parent.container != null || parent.kind == NodeKind.OP)) shouldBe true
            }
        }
    }

    test("rules and slots: `rule` exactly on RULE nodes, `heads` only on slots, a rule's state SET_HERE") {
        forEachNode { _, node, parent ->
            (node.rule != null) shouldBe (node.kind == NodeKind.RULE)
            if (node.heads.isNotEmpty()) node.ruleSlot shouldBe true
            if (node.ruleSlot) {
                node.kind shouldBe NodeKind.PROPERTY
                node.value shouldBe null
                node.children.all { it.kind == NodeKind.RULE } shouldBe true
            }
            if (node.kind == NodeKind.RULE) {
                node.state shouldBe NodeState.SET_HERE
                parent!!.ruleSlot shouldBe true
                val rule = node.rule!!
                (rule.target == null) shouldBe (rule.problem != null)
                if (rule.target == null) node.children.shouldBeEmpty()
                (rule.preset != null) shouldBe (parent.type.control is Control.MapOf)
            }
            if (node.kind == NodeKind.OP) {
                // See `docs/specs/visual-editor-model.md` §8.3, "Presets in a rule body", for an `INHERITED` op.
                (node.state == NodeState.SET_HERE || node.state == NodeState.INHERITED) shouldBe true
                if (node.state == NodeState.SET_HERE) (node.written != null) shouldBe true
                parent!!.container shouldBe ContainerShape.OPS
            }
        }
    }

    test("presets: a choice names a head of the kind the node takes, and presetApplied is one of the invocation positions") {
        forEachNode { _, node, _ ->
            node.presetApplied?.let {
                (node.kind == NodeKind.ROOT || node.kind == NodeKind.PROPERTY || node.kind == NodeKind.EXTENSION) shouldBe true
                (node.state == NodeState.SET_HERE || node.state == NodeState.ACTIVE || node.state == NodeState.INVALID) shouldBe true
            }
            // The nodes that have an `invokedPreset`, none of them with a `presetApplied`
            // (`docs/specs/visual-editor-model.md` §9).
            node.invokedPreset?.let {
                node.presetApplied shouldBe null
                when (node.kind) {
                    NodeKind.PROPERTY -> node.state shouldBe NodeState.INHERITED
                    NodeKind.ELEMENT, NodeKind.ENTRY -> {}
                    else -> error("invokedPreset on ${node.kind}")
                }
            }
            for (p in node.presets) {
                p.name.isNotBlank() shouldBe true
                when (node.kind) {
                    NodeKind.EXTENSION -> p.head shouldBe node.name
                    NodeKind.PROPERTY -> (node.type.control is Control.Record || node.type.control is Control.Union) shouldBe true
                    else -> error("presets offered on ${node.kind}")
                }
            }
        }
    }

    test("an extension or the root is ACTIVE or AVAILABLE and nothing else is; a property is never one of those") {
        forEachNode { _, node, _ ->
            when (node.kind) {
                NodeKind.EXTENSION, NodeKind.ROOT -> (node.state == NodeState.ACTIVE || node.state == NodeState.AVAILABLE) shouldBe true
                else -> (node.state != NodeState.ACTIVE && node.state != NodeState.AVAILABLE) shouldBe true
            }
            if (node.state == NodeState.ACTIVE && node.kind == NodeKind.EXTENSION) {
                (node.written != null || node.activatedBy != null || node.source != null) shouldBe true
            }
        }
    }

    test("the JSON codec round-trips every model, and its rendering is byte-stable") {
        for ((doc, model) in models) withClue(doc.label) {
            val json = EditorModelJson.encode(model)
            EditorModelJson.decode(json) shouldBe model
            val text = json.render()
            Json.parse(text).render() shouldBe text
            EditorModelJson.decode(Json.parse(text)) shouldBe model
            EditorModelDump.render(EditorModelJson.decode(json)) shouldBe EditorModelDump.render(model)
        }
    }

    test("a model with a root offers it among its roots, and every root choice has a spelling") {
        for ((doc, model) in models) withClue(doc.label) {
            val root = model.root ?: continue
            model.roots.any { it.rootName == root.name } shouldBe true
            model.roots.all { it.spelling.isNotBlank() } shouldBe true
            model.roots.map { it.spelling }.distinct().size shouldBe model.roots.size
        }
    }
})
