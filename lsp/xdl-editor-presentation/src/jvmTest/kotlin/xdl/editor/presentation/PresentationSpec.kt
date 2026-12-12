package xdl.editor.presentation

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.editor.model.BranchShape
import xdl.editor.model.Control
import xdl.editor.model.Location
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.Range
import xdl.editor.model.Source
import xdl.editor.model.SourceKind
import xdl.editor.model.TypeInfo

/**
 * Further rules of [ModelRows], [NameColumn] and [NodeEdits], such as the order of the quotation slots
 * ([ModelRows.isRuleSlot]) and the width of the name column.
 */
class PresentationSpec : FunSpec({

    fun node(id: String, label: String = "Int", control: Control = Control.Number(true), state: NodeState = NodeState.SET_HERE, children: List<Node> = emptyList()) =
        Node(id = id, kind = NodeKind.PROPERTY, name = id.substringAfterLast('.'), state = state, type = TypeInfo(label, control), children = children)

    val rules = Control.ListOf(Control.Record)

    test("defaults and presets slots are listed after a block's other properties") {
        val defaults = node("defaults", "[default]?", rules, NodeState.NOT_SET)
        val presets = node("presets", "[String: default]", Control.MapOf(Control.Text(false), Control.Record), NodeState.NOT_SET)
        ModelRows.isRuleSlot(defaults) shouldBe true
        ModelRows.isRuleSlot(presets) shouldBe true
        ModelRows.isRuleSlot(node("tags", "[String]?", Control.ListOf(Control.Text(false)))) shouldBe false
        val root = Node("", NodeKind.ROOT, "app", state = NodeState.ACTIVE, type = TypeInfo("App", Control.Record),
            children = listOf(defaults, node("a"), presets, node("b")))
        ModelRows.visible(root, setOf("")).map { it.node.id } shouldBe listOf("", "a", "b", "defaults", "presets")
        ModelRows.filtered(root, emptySet(), ModelRows.Filter.NOT_SET, "").map { it.node.id } shouldBe listOf("", "defaults", "presets")
        val plain = listOf(node("a"), node("b"))
        (ModelRows.ordered(plain) === plain) shouldBe true
    }

    test("a read-only value says its condition, else its value") {
        ModelRows.valueText(node("p", state = NodeState.NOT_SET)) shouldBe "not set"
        ModelRows.valueText(node("p", state = NodeState.CONFLICT)) shouldBe "conflict"
        ModelRows.valueText(node("p").copy(value = "1"), "2") shouldBe "2"
        ModelRows.valueText(node("fast", state = NodeState.ACTIVE).copy(kind = NodeKind.EXTENSION)) shouldBe "active"
        ModelRows.valueTone(node("p", state = NodeState.MISSING)) shouldBe ModelRows.Tone.ERROR
        ModelRows.valueTone(node("p", state = NodeState.INHERITED)) shouldBe ModelRows.Tone.MUTED
        ModelRows.isErrorIcon("conflict") shouldBe true
        ModelRows.isErrorIcon("absent") shouldBe false
    }

    test("an extension a default activates is labelled so in the source column") {
        val ext = node("fast", state = NodeState.ACTIVE).copy(kind = NodeKind.EXTENSION)
        ModelRows.sourceLabel(ext) shouldBe ModelRows.ACTIVATED_LABEL
        ModelRows.sourceLabel(ext.copy(written = Range(0, 4))) shouldBe null
        ModelRows.sourceLabel(node("p").copy(source = Source(SourceKind.SCHEMA_DEFAULT))) shouldBe "schema default"
    }

    test("names of what this file writes read as modified") {
        val written = node("p").copy(written = Range(0, 5))
        ModelRows.writtenHere(written) shouldBe true
        ModelRows.writtenHere(node("p")) shouldBe false
        ModelRows.writtenHere(written.copy(state = NodeState.INHERITED)) shouldBe false
        ModelRows.writtenHere(written.copy(state = NodeState.INVALID)) shouldBe false
        ModelRows.writtenHere(written.copy(kind = NodeKind.EXTENSION, state = NodeState.ACTIVE)) shouldBe true
        ModelRows.writtenHere(written.copy(id = "", kind = NodeKind.ROOT, state = NodeState.ACTIVE)) shouldBe false
    }

    test("the docs line is the summary, marked when the docs go on") {
        ModelRows.docsLine(node("p")) shouldBe null
        ModelRows.docsLine(node("p").copy(summary = "One.", docs = "One.")) shouldBe ModelRows.DocsLine("One.", more = false)
        ModelRows.docsLine(node("p").copy(summary = "One.", docs = "One.\n\nTwo.")) shouldBe ModelRows.DocsLine("One. …", more = true)
    }

    test("the tooltip has the path and type, the docs and where the value comes from") {
        val n = node("res.cpu").copy(docs = "CPUs.", source = Source(SourceKind.USER_DEFAULT, layer = "plugin",
            at = Location("file:///p/plugin.xdl", Range(1, 2))))
        ModelRows.tooltip(n) shouldBe listOf("res.cpu: Int", "CPUs.", "Value from: plugin default (plugin.xdl)")
        ModelRows.tooltip(node("x")) shouldBe listOf("x: Int")
    }

    test("the name column is measured from every row, a bullet beside its value taking no text") {
        val tags = node("tags", "[String]", Control.ListOf(Control.Text(false)), children = listOf(
            node("tags[0]", "String", Control.Text(false)).copy(kind = NodeKind.ELEMENT, name = "[0]"),
        ))
        val root = Node("", NodeKind.ROOT, "app", state = NodeState.ACTIVE, type = TypeInfo("App", Control.Record), children = listOf(tags))
        ModelRows.nameCells(root) shouldBe listOf(
            ModelRows.NameCell("app", 0, false),
            ModelRows.NameCell("tags", 1, true),
            ModelRows.NameCell(null, 2, false),
            ModelRows.NameCell(null, 2, false),
        )
        val env = node("env", "[String: String]", Control.MapOf(Control.Text(false), Control.Text(false)), children = listOf(
            node("env[\"k\"]", "String", Control.Text(false)).copy(kind = NodeKind.ENTRY, name = "[\"k\"]"),
        ))
        ModelRows.nameCell(ModelRows.Row(env.children[0], 2, false)) shouldBe ModelRows.NameCell("k", 2, false, bullet = true)
        ModelRows.nameCell(ModelRows.Row(env, 1, true)).bullet shouldBe false
        NameColumn.width(300.0, 1000.0) shouldBe 300.0
        NameColumn.width(800.0, 1000.0) shouldBe 550.0
        NameColumn.width(50.0, 1000.0) shouldBe NameColumn.MIN
        NameColumn.width(null, 400.0) shouldBe NameColumn.MIN_COMPACT
        NameColumn.width(300.0, 400.0) shouldBe 180.0
        NameColumn.compact(519.0) shouldBe true
    }

    test("actions name their icons, and adding from an element adds to its list") {
        NodeEdits.actionIcon(NodeEdits.Action("reset", "Reset")) shouldBe "remove"
        NodeEdits.actionIcon(NodeEdits.Action("own", "Own this list")) shouldBe "edit"
        NodeEdits.actionIcon(NodeEdits.Action("addElement", "Add after", 0)) shouldBe "add"
        NodeEdits.actionIcon(NodeEdits.Action("restoreElement", "Restore")) shouldBe "restore"
        NodeEdits.actionIcon(NodeEdits.Action("moveElement", "Move up", 0)) shouldBe "up"
        NodeEdits.actionIcon(NodeEdits.Action("moveElement", "Move down", 1)) shouldBe "down"
        val list = node("tags", "[String]", Control.ListOf(Control.Text(false)))
        val element = node("tags[0]", "String", Control.Text(false)).copy(kind = NodeKind.ELEMENT)
        NodeEdits.actionTarget(element, list, NodeEdits.Action("addElement", "Add after", 0)) shouldBe list
        NodeEdits.actionTarget(element, list, NodeEdits.Action("removeElement", "Remove")) shouldBe element
    }

    test("a slider covers the inclusive range, and bounds print as plain decimals") {
        NodeEdits.sliderRange(Control.Number(true, 8.0, 25.0, slider = true)) shouldBe 8L..25L
        NodeEdits.sliderRange(Control.Number(true, 0.0, 10.0, minInclusive = false, maxInclusive = false, slider = true)) shouldBe 1L..9L
        NodeEdits.sliderRange(Control.Number(true, 8.0, 25.0)) shouldBe null
        NodeEdits.number(1e-5) shouldBe "0.00001"
        NodeEdits.number(-2.5e-7) shouldBe "-0.00000025"
        NodeEdits.number(1.5e20) shouldBe "150000000000000000000"
        NodeEdits.number(0.25) shouldBe "0.25"
        NodeEdits.number(-3.0) shouldBe "-3"
    }

    test("a union's String branch is edited as text, any other scalar branch as its literal") {
        val union = Control.Union(listOf(Control.Union.Branch("String", shape = BranchShape.SCALAR)))
        val n = node("src", "Source", union).copy(value = "\"lib\"", branch = "String")
        NodeEdits.branchFieldText(n, n.value) shouldBe "lib"
        NodeEdits.branchLiteral(n, "app") shouldBe "\"app\""
        NodeEdits.branchFieldText(n.copy(branch = "Int", value = "3"), "3") shouldBe "3"
        NodeEdits.branchLiteral(n.copy(branch = "Int"), " 4 ") shouldBe "4"
    }

    test("docs wrapped over several lines say no more than their summary") {
        ModelRows.docsLine(node("p").copy(summary = "One long sentence wrapped.", docs = "One long\nsentence wrapped.")) shouldBe
            ModelRows.DocsLine("One long sentence wrapped.", more = false)
        ModelRows.hasMore("One long\nsentence.\n\nTwo.", "One long sentence.") shouldBe true
    }
})
