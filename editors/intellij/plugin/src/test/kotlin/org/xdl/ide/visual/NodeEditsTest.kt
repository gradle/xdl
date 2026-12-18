package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xdl.editor.model.BranchShape
import xdl.editor.model.Control
import xdl.editor.model.Location
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.Plane
import xdl.editor.model.PresetChoice
import xdl.editor.model.PresetHeadKind
import xdl.editor.model.Source
import xdl.editor.model.SourceKind
import xdl.editor.model.Range
import xdl.editor.model.TypeInfo

/** The literals that a field writes and shows, the actions of a row and the value controls ([NodeEdits]). */
class NodeEditsTest {

    private val string = Control.Text(symbol = false)
    private val symbol = Control.Text(symbol = true)

    private fun node(kind: NodeKind, state: NodeState, control: Control, written: Range? = null) = Node(
        id = "n", kind = kind, name = "n", state = state, type = TypeInfo("T", control),
        written = written, writtenValue = written,
    )

    @Test
    fun `strings are quoted and escaped, symbols get a colon, numbers are trimmed`() {
        assertEquals("\"a \\\"b\\\" \\\\ c\"", NodeEdits.literal(string, "a \"b\" \\ c"))
        assertEquals(":fast", NodeEdits.literal(symbol, "fast"))
        assertEquals(":fast", NodeEdits.literal(symbol, ":fast"))
        assertEquals("17", NodeEdits.literal(Control.Number(integral = true), " 17 "))
    }

    @Test
    fun `a field shows a string unquoted and a symbol without its colon, and round-trips`() {
        assertEquals("a \"b\"\n", NodeEdits.fieldText(string, "\"a \\\"b\\\"\\n\""))
        assertEquals("fast", NodeEdits.fieldText(symbol, ":fast"))
        val text = "tab\there \\ \"q\""
        assertEquals(text, NodeEdits.fieldText(string, NodeEdits.literal(string, text)))
    }

    @Test
    fun `actions follow the node's state`() {
        val w = Range(0, 3)
        assertEquals(listOf("reset"), NodeEdits.actions(node(NodeKind.PROPERTY, NodeState.SET_HERE, string, w)).map { it.op })
        assertEquals(listOf("override"), NodeEdits.actions(node(NodeKind.PROPERTY, NodeState.INHERITED, string)).map { it.op })
        assertEquals(listOf("add"), NodeEdits.actions(node(NodeKind.PROPERTY, NodeState.MISSING, Control.Record)).map { it.op })
        assertEquals(emptyList<String>(), NodeEdits.actions(node(NodeKind.PROPERTY, NodeState.NOT_SET, string)).map { it.op })
        assertEquals(NodeEdits.Toggle(false, "activate"), NodeEdits.extensionToggle(node(NodeKind.EXTENSION, NodeState.AVAILABLE, Control.Extension)))
        assertEquals(NodeEdits.Toggle(true, "deactivate"), NodeEdits.extensionToggle(node(NodeKind.EXTENSION, NodeState.ACTIVE, Control.Extension, w)))
        // An extension activated by a default, which this document does not write.
        assertEquals(NodeEdits.Toggle(true, null), NodeEdits.extensionToggle(node(NodeKind.EXTENSION, NodeState.ACTIVE, Control.Extension)))
        assertEquals(emptyList<String>(), NodeEdits.actions(node(NodeKind.EXTENSION, NodeState.AVAILABLE, Control.Extension)).map { it.op })
        assertNull(NodeEdits.extensionToggle(node(NodeKind.PROPERTY, NodeState.SET_HERE, string, w)))
    }

    @Test
    fun `an inherited record value offers override`() {
        // The planner writes such a record as an empty block (`docs/specs/visual-editor-edits.md` §2).
        assertEquals(listOf("override"), NodeEdits.actions(node(NodeKind.PROPERTY, NodeState.INHERITED, Control.Record)).map { it.op })
        val union = Control.Union(listOf(
            Control.Union.Branch("Heating", shape = BranchShape.RECORD),
            Control.Union.Branch("Int", shape = BranchShape.SCALAR),
        ))
        val inherited = node(NodeKind.PROPERTY, NodeState.INHERITED, union)
        assertEquals(listOf("override"), NodeEdits.actions(inherited.copy(branch = "Heating")).map { it.op })
        assertEquals(listOf("override"), NodeEdits.actions(inherited.copy(branch = "Int", value = "3")).map { it.op })
        // An inherited map entry whose value is a record, then one whose value is a list.
        assertEquals(listOf("override"), NodeEdits.actions(node(NodeKind.ENTRY, NodeState.INHERITED, Control.Record)).map { it.op })
        assertEquals(emptyList<String>(), NodeEdits.actions(node(NodeKind.ENTRY, NodeState.INHERITED, Control.ListOf(string))).map { it.op })
    }

    @Test
    fun `scalar properties are editable, contributed elements are not`() {
        assertTrue(NodeEdits.editable(node(NodeKind.PROPERTY, NodeState.NOT_SET, string)))
        assertFalse(NodeEdits.editable(node(NodeKind.PROPERTY, NodeState.SET_HERE, Control.Record)))
        assertFalse(NodeEdits.editable(node(NodeKind.ELEMENT, NodeState.INHERITED, string)))
        assertTrue(NodeEdits.editable(node(NodeKind.ELEMENT, NodeState.SET_HERE, string, Range(4, 7))))
    }

    private val union = Control.Union(listOf(
        Control.Union.Branch("Coords", displayName = "By coordinates", shape = BranchShape.RECORD),
        Control.Union.Branch("String", shape = BranchShape.SCALAR),
    ))

    @Test
    fun `a union value gets a branch picker, and its literal is edited only on a scalar branch`() {
        val written = node(NodeKind.PROPERTY, NodeState.SET_HERE, union, Range(0, 5)).copy(value = "\"x\"", branch = "String")
        assertTrue(NodeEdits.branchSwitchable(written))
        assertTrue(NodeEdits.scalarBranch(written))
        assertFalse(NodeEdits.scalarBranch(written.copy(value = null, branch = "Coords")))
        assertTrue(NodeEdits.branchSwitchable(node(NodeKind.PROPERTY, NodeState.NOT_SET, union)))
        assertFalse(NodeEdits.branchSwitchable(node(NodeKind.ELEMENT, NodeState.INHERITED, union)))
        assertFalse(NodeEdits.editable(written))
        assertEquals("By coordinates", NodeEdits.branchName(union.branches[0]))
        assertEquals("String", NodeEdits.branchName(union.branches[1]))
    }

    @Test
    fun `a union value names its branch by display name`() {
        val inherited = node(NodeKind.ELEMENT, NodeState.INHERITED, union).copy(value = "\"x\"", branch = "String")
        assertEquals("String", NodeEdits.currentBranchName(inherited))
        assertEquals("By coordinates", NodeEdits.currentBranchName(inherited.copy(branch = "Coords")))
        assertNull(NodeEdits.currentBranchName(node(NodeKind.ELEMENT, NodeState.INHERITED, string)))
    }

    private val strings = Control.ListOf(Control.Text(false))

    private fun element(id: String, state: NodeState, plane: Plane? = Plane.SEED, removable: Boolean = false, restorable: Boolean = false) =
        node(NodeKind.ELEMENT, state, string).copy(id = id, plane = plane, removable = removable, restorable = restorable)

    @Test
    fun `lists and maps offer add and, when not all this file's, own`() {
        val composed = node(NodeKind.PROPERTY, NodeState.SET_HERE, strings, Range(0, 9)).copy(source = Source(SourceKind.COMPOSED))
        assertEquals(listOf("addElement", "own", "reset"), NodeEdits.actions(composed).map { it.op })
        val mine = composed.copy(source = Source(SourceKind.CONFIG))
        assertEquals(listOf("addElement", "reset"), NodeEdits.actions(mine).map { it.op })
        val map = node(NodeKind.PROPERTY, NodeState.NOT_SET, Control.MapOf(string, string))
        assertEquals(listOf("addEntry"), NodeEdits.actions(map).map { it.op })
        val inherited = node(NodeKind.PROPERTY, NodeState.INHERITED, strings).copy(source = Source(SourceKind.USER_DEFAULT, layer = "plugin"))
        assertEquals(listOf("addElement", "own"), NodeEdits.actions(inherited).map { it.op })
    }

    @Test
    fun `an own element moves only among own elements of its plane`() {
        val list = node(NodeKind.PROPERTY, NodeState.SET_HERE, strings).copy(children = listOf(
            element("t[0]", NodeState.INHERITED, Plane.PREPEND, removable = true),
            element("t[1]", NodeState.SET_HERE, removable = true),
            element("t[2]", NodeState.SET_HERE, removable = true),
            element("t[3]", NodeState.SET_HERE, Plane.APPEND, removable = true),
            element("t[removed:0]", NodeState.REMOVED, plane = null, restorable = true),
        ))
        fun acts(i: Int) = NodeEdits.actions(list.children[i], list)
        val addAfter = { i: Int -> NodeEdits.Action("addElement", "Add after", index = i) }
        val remove = NodeEdits.Action("removeElement", "Remove")
        assertEquals(listOf(addAfter(0), remove), acts(0))
        assertEquals(listOf(NodeEdits.Action("moveElement", "Move down", index = 2), addAfter(1), remove), acts(1))
        assertEquals(listOf(NodeEdits.Action("moveElement", "Move up", index = 1), addAfter(2), remove), acts(2))
        assertEquals(listOf(addAfter(3), remove), acts(3))
        assertEquals(listOf("restoreElement"), acts(4).map { it.op })
    }

    @Test
    fun `an inherited map entry can be overridden and its value set through put`() {
        val entry = node(NodeKind.ENTRY, NodeState.INHERITED, string).copy(removable = true)
        assertEquals(listOf("override", "removeElement"), NodeEdits.actions(entry).map { it.op })
        val map = node(NodeKind.PROPERTY, NodeState.SET_HERE, Control.MapOf(string, string)).copy(children = listOf(entry))
        assertEquals(listOf("override", "removeElement"), NodeEdits.actions(entry, map).map { it.op })
        assertTrue(NodeEdits.editable(entry))
        assertFalse(NodeEdits.editable(node(NodeKind.ELEMENT, NodeState.INHERITED, string)))
    }

    @Test
    fun `a number without a slider hints at its accepted range`() {
        fun hint(min: Double? = null, max: Double? = null, minIn: Boolean = true, maxIn: Boolean = true, integral: Boolean = true) =
            NodeEdits.rangeHint(Control.Number(integral, min, max, minIn, maxIn))
        assertEquals("1–65535", hint(1.0, 65535.0))
        assertEquals("-10 – 10", hint(-10.0, 10.0))
        assertEquals("≥ 1", hint(min = 1.0))
        assertEquals("> 0", hint(min = 0.0, minIn = false))
        assertEquals("≤ 10", hint(max = 10.0))
        assertEquals("< 100", hint(max = 100.0, maxIn = false))
        assertEquals("0 < x < 100", hint(0.0, 100.0, minIn = false, maxIn = false))
        assertEquals("0 ≤ x < 1000", hint(0.0, 1000.0, maxIn = false))
        assertEquals("0.5–2.25", hint(0.5, 2.25, integral = false))
        assertEquals("> 0", hint(min = 0.0, minIn = false, integral = false))
        assertEquals("≤ 10000000000", hint(max = 1e10, integral = false))
        assertEquals("≥ 0.1", hint(min = 0.1, integral = false))
    }

    @Test
    fun `a number with no bounds or with a slider gets no range hint`() {
        assertNull(NodeEdits.rangeHint(Control.Number(integral = true)))
        assertNull(NodeEdits.rangeHint(Control.Number(integral = true, min = 1.0, max = 10.0, slider = true)))
    }

    @Test
    fun `a list adds at its end from its own row, and with items also from the row after them`() {
        val withItems = node(NodeKind.PROPERTY, NodeState.SET_HERE, strings, Range(0, 9)).copy(source = Source(SourceKind.CONFIG),
            children = listOf(element("t[0]", NodeState.SET_HERE)))
        assertEquals(listOf("addElement", "reset"), NodeEdits.actions(withItems).map { it.op })
        assertNull(NodeEdits.actions(withItems).first().index)
        val root = node(NodeKind.ROOT, NodeState.ACTIVE, Control.Record).copy(id = "", children = listOf(withItems))
        val rows = ModelRows.visible(root, setOf("", withItems.id))
        assertEquals(listOf(false, false, false, true), rows.map { it.addSlot })
        assertEquals(withItems.id + "#add", rows.last().key)
    }

    @Test
    fun `an own map entry's key is editable, an inherited one is not`() {
        val map = node(NodeKind.PROPERTY, NodeState.SET_HERE, Control.MapOf(string, string))
        val own = node(NodeKind.ENTRY, NodeState.SET_HERE, string, Range(3, 9)).copy(name = "[\"A\"]")
        assertTrue(NodeEdits.keyEditable(own, map))
        assertEquals("\"A\"", NodeEdits.keyLiteral(own))
        assertFalse(NodeEdits.keyEditable(own.copy(state = NodeState.INHERITED, written = null), map))
        assertFalse(NodeEdits.keyEditable(own, null))
    }

    @Test
    fun `a value with presets, or with one applied, gets a preset picker`() {
        val record = node(NodeKind.PROPERTY, NodeState.NOT_SET, Control.Record)
        assertEquals(false, NodeEdits.presetPickable(record))
        val big = PresetChoice("big", displayName = "Big machine", head = "Resources", headKind = PresetHeadKind.RECORD)
        assertEquals(true, NodeEdits.presetPickable(record.copy(presets = listOf(big))))
        // A preset applied, with no other preset to apply.
        assertEquals(true, NodeEdits.presetPickable(record.copy(presetApplied = "big")))
    }

    @Test
    fun `a new string or number takes its field's focus, a record or a checkbox the row's`() {
        assertEquals(true, NodeEdits.hasField(node(NodeKind.ELEMENT, NodeState.SET_HERE, string, Range(0, 2))))
        assertEquals(true, NodeEdits.hasField(node(NodeKind.ELEMENT, NodeState.SET_HERE, Control.Number(integral = true), Range(0, 1))))
        assertEquals(false, NodeEdits.hasField(node(NodeKind.ELEMENT, NodeState.SET_HERE, Control.Record, Range(0, 2))))
        assertEquals(false, NodeEdits.hasField(node(NodeKind.ELEMENT, NodeState.SET_HERE, Control.Bool, Range(0, 4))))
    }

    @Test
    fun `a value is shown without its quotes or its colon, wherever it shows`() {
        assertEquals("fast", NodeEdits.choiceText(":fast"))
        assertEquals("a b", NodeEdits.choiceText("\"a b\""))
        assertEquals("8080", NodeEdits.choiceText("8080"))
        assertEquals("fast", NodeEdits.displayText(node(NodeKind.PROPERTY, NodeState.INHERITED, Control.Choice(listOf(":fast", ":slow"))), ":fast"))
        assertEquals("x", NodeEdits.displayText(node(NodeKind.PROPERTY, NodeState.INHERITED, symbol), ":x"))
        assertEquals("x", NodeEdits.displayText(node(NodeKind.PROPERTY, NodeState.INHERITED, string), "\"x\""))
    }

    @Test
    fun `a map whose key set is all taken offers no new entry`() {
        fun entry(key: String) = node(NodeKind.ENTRY, NodeState.SET_HERE, string).copy(id = "m[$key]", name = "[$key]")
        val modes = Control.Choice(listOf(":fast", ":slow"))
        val byMode = node(NodeKind.PROPERTY, NodeState.SET_HERE, Control.MapOf(modes, string)).copy(children = listOf(entry(":fast")))
        assertEquals(false, NodeEdits.keysExhausted(byMode))
        val full = byMode.copy(children = listOf(entry(":fast"), entry(":slow")))
        assertEquals(true, NodeEdits.keysExhausted(full))
        assertEquals(emptyList<String>(), NodeEdits.actions(full).filter { it.op == "addEntry" }.map { it.op })
    }

    @Test
    fun `a union property is set through its branch picker, never added`() {
        val union = Control.Union(listOf(Control.Union.Branch("Int", shape = BranchShape.SCALAR), Control.Union.Branch("Rec", shape = BranchShape.RECORD)))
        assertEquals(emptyList<String>(), NodeEdits.actions(node(NodeKind.PROPERTY, NodeState.NOT_SET, union)).map { it.op })
        assertEquals(listOf("add"), NodeEdits.actions(node(NodeKind.PROPERTY, NodeState.NOT_SET, Control.Record)).map { it.op })
    }

    @Test
    fun `a multi-line string round-trips, and a raw string stays raw while it can`() {
        val text = "line 1\n\tline 2\r"
        assertEquals(text, NodeEdits.fieldText(string, NodeEdits.literal(string, text)))
        assertEquals("a\nb", NodeEdits.fieldText(string, "r\"a\nb\""))
        assertEquals("r\"x\ny\"", NodeEdits.literal(string, "x\ny", previous = "r\"a\""))
        assertEquals("\"say \\\"hi\\\"\"", NodeEdits.literal(string, "say \"hi\"", previous = "r\"a\""))
        assertEquals("\"x\\ny\"", NodeEdits.literal(string, "x\ny", previous = "\"a\""))
    }

    @Test
    fun `a slider sits at its value, and at the range's start once the value is gone`() {
        assertEquals(8080f, NodeEdits.sliderPosition("8080", 1.0))
        // A reset property, whose value is gone, with a range start on this line and with none on the next.
        assertEquals(1f, NodeEdits.sliderPosition(null, 1.0))
        assertEquals(0f, NodeEdits.sliderPosition(null, null))
    }

    @Test
    fun `the root's applied preset is named from the model's root presets`() {
        val root = Node(id = "", kind = NodeKind.ROOT, name = "app", state = NodeState.ACTIVE, type = TypeInfo("App", Control.Record), presetApplied = "fast")
        val choices = listOf(PresetChoice("fast", displayName = "Fast app", head = "app", headKind = PresetHeadKind.ROOT))
        assertEquals("Fast app", NodeEdits.appliedPresetName(root, choices))
        assertEquals("fast", NodeEdits.appliedPresetName(root))
        // `lib8` stands for a preset of another root.
        val all = choices + PresetChoice("lib8", head = "lib", headKind = PresetHeadKind.ROOT)
        assertEquals(listOf("fast"), NodeEdits.presetsOfRoot(root, all).map { it.name })
        assertEquals(emptyList<String>(), NodeEdits.presetsOfRoot(root.copy(name = "svc"), all).map { it.name })
    }

    @Test
    fun `an activation made elsewhere says who made it, and its detach copies values`() {
        val byPreset = Node(id = "hot", kind = NodeKind.EXTENSION, name = "hot", state = NodeState.ACTIVE, type = TypeInfo("Hot", Control.Extension),
            activatedBy = Source(SourceKind.PRESET, layer = "settings", preset = "stack"),
            activatedByPreset = PresetChoice("stack", displayName = "Stacked app", head = "app", headKind = PresetHeadKind.ROOT))
        assertEquals("Activated by preset 'stack'. To deactivate it here, change preset 'stack'.", NodeEdits.activationNote(byPreset))
        val nested = byPreset.copy(activatedBy = Source(SourceKind.PRESET, layer = "settings", preset = "deps", at = Location("settings.xdl", Range(0, 1))))
        assertEquals("Activated by preset 'deps' through root preset 'stack', which this file applies. To deactivate it here, detach 'stack' at the top first, or change preset 'deps' in settings.xdl.", NodeEdits.activationNote(nested, rootPreset = "stack"))
        assertEquals("Copy the preset's values here; the activation stays (activated by preset 'deps' through root preset 'stack', which this file applies)", NodeEdits.detachNote(nested, rootPreset = "stack"))
        val byDefault = byPreset.copy(activatedBy = Source(SourceKind.USER_DEFAULT, layer = "settings"))
        assertEquals("Activated by a settings default; this file does not write it", NodeEdits.activationNote(byDefault))
        val own = byPreset.copy(activatedBy = null, written = Range(0, 1))
        assertEquals("Detach preset: keep its values, written here", NodeEdits.detachNote(own))
        assertEquals("preset", ModelRows.sourceText(byPreset))
        assertTrue(NodeEdits.presetPickable(byPreset))
        assertEquals("Stacked app" to true, NodeEdits.shownPreset(byPreset))
        assertEquals("stack" to true, NodeEdits.shownPreset(byPreset.copy(activatedByPreset = byPreset.activatedByPreset!!.copy(displayName = null))))
        assertEquals("mine" to false, NodeEdits.shownPreset(byPreset.copy(presetApplied = "mine")))
        assertNull(NodeEdits.shownPreset(byPreset.copy(activatedBy = null, activatedByPreset = null)))
        assertFalse(NodeEdits.presetPickable(byPreset.copy(activatedByPreset = null)))
    }

    @Test
    fun `a branch picker's tooltip shows its current choice's docs`() {
        val union = Control.Union(listOf(
            Control.Union.Branch("Int", shape = BranchShape.SCALAR),
            Control.Union.Branch("Rec", displayName = "A record", summary = "A `record` value.", shape = BranchShape.RECORD),
        ))
        val node = Node(id = "u", kind = NodeKind.PROPERTY, name = "u", state = NodeState.SET_HERE, type = TypeInfo("U", union), branch = "Rec",
            presets = listOf(PresetChoice("big", displayName = "Big", summary = "A big one.", head = "Rec", headKind = PresetHeadKind.RECORD), PresetChoice("bare", head = "Rec", headKind = PresetHeadKind.RECORD)))
        assertEquals(NodeEdits.ChoiceDocs("A record", "Rec", "A `record` value."), NodeEdits.selectedChoiceDocs(node))
        // An applied preset with docs.
        assertEquals(NodeEdits.ChoiceDocs("Big", "big", "A big one."), NodeEdits.selectedChoiceDocs(node.copy(presetApplied = "big")))
        // A choice with no docs, and no choice yet.
        assertEquals(null, NodeEdits.selectedChoiceDocs(node.copy(presetApplied = "bare")))
        assertEquals(null, NodeEdits.selectedChoiceDocs(node.copy(branch = "Int")))
        assertEquals(null, NodeEdits.selectedChoiceDocs(node.copy(branch = null)))
    }

    @Test
    fun `a preset picker's tooltip shows the preset it names, applied or locked in`() {
        val big = PresetChoice("big", displayName = "Big", summary = "A **big** one.", head = "Rec", headKind = PresetHeadKind.RECORD)
        val bare = PresetChoice("bare", head = "Rec", headKind = PresetHeadKind.RECORD)
        val node = Node(id = "r", kind = NodeKind.PROPERTY, name = "r", state = NodeState.SET_HERE, type = TypeInfo("Rec", Control.Record), presets = listOf(big, bare))
        assertEquals(null, NodeEdits.shownPresetDocs(node))
        assertEquals(NodeEdits.ChoiceDocs("Big", "big", "A **big** one."), NodeEdits.shownPresetDocs(node.copy(presetApplied = "big")))
        assertEquals(null, NodeEdits.shownPresetDocs(node.copy(presetApplied = "bare")))
        // An activation by the bundle of a preset with docs.
        assertEquals(NodeEdits.ChoiceDocs("Big", "big", "A **big** one."), NodeEdits.shownPresetDocs(node.copy(activatedByPreset = big)))
        // The picker of the root, given choices other than the presets of the node.
        assertEquals(null, NodeEdits.shownPresetDocs(node.copy(presetApplied = "big"), choices = listOf(bare)))
    }

    @Test
    fun `a preset a value only inherits is named, locked`() {
        // The node stands for a value whose definition invokes `hot` (`docs/specs/visual-editor-model.md` §9).
        val hot = PresetChoice("hot", displayName = "Hot", summary = "Runs hot.", head = "Heating", headKind = PresetHeadKind.RECORD)
        val union = Control.Union(listOf(
            Control.Union.Branch("Heating", shape = BranchShape.RECORD),
            Control.Union.Branch("Cooling", shape = BranchShape.RECORD),
        ))
        val inherited = node(NodeKind.PROPERTY, NodeState.INHERITED, union).copy(branch = "Heating", invokedPreset = hot)
        assertEquals(true, NodeEdits.presetPickable(inherited))
        assertEquals("Hot" to true, NodeEdits.shownPreset(inherited))
        assertEquals("Hot" to true, NodeEdits.branchPreset(inherited))
        assertEquals("hot" to true, NodeEdits.branchPreset(inherited.copy(invokedPreset = hot.copy(displayName = null))))
        assertEquals(NodeEdits.ChoiceDocs("Hot", "hot", "Runs hot."), NodeEdits.shownPresetDocs(inherited))
        assertEquals(NodeEdits.ChoiceDocs("Hot", "hot", "Runs hot."), NodeEdits.selectedChoiceDocs(inherited))
        // A preset that this file applies is not locked.
        val big = PresetChoice("big", head = "Heating", headKind = PresetHeadKind.RECORD)
        assertEquals("big" to false, NodeEdits.branchPreset(inherited.copy(state = NodeState.SET_HERE, invokedPreset = null, presetApplied = "big", presets = listOf(big))))
        assertEquals(null, NodeEdits.branchPreset(inherited.copy(invokedPreset = null)))
    }
}
