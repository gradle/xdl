package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xdl.editor.model.BranchShape
import xdl.editor.model.ContainerShape
import xdl.editor.model.Control
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.Range
import xdl.editor.model.TypeInfo

/**
 * A union value in its list or map branch, which is a container wherever a plain list or map is one
 * (`docs/specs/visual-editor-edits.md` §6.1, [Control.Union.Branch.control]). The tests also check the row of a union
 * element in a record branch, and what nests under an inherited element or entry.
 */
class UnionBranchContainerTest {

    private val listBranch = Control.Union.Branch("[]", shape = BranchShape.LIST, control = Control.ListOf(Control.Text(false)))
    private val mapBranch = Control.Union.Branch("[:]", shape = BranchShape.MAP, control = Control.MapOf(Control.Choice(listOf("a", "b")), Control.Number(true)))
    private val union = Control.Union(listOf(Control.Union.Branch("Int", shape = BranchShape.SCALAR), Control.Union.Branch("Res", shape = BranchShape.RECORD), listBranch, mapBranch))

    private fun union(branch: String?, children: List<Node> = emptyList(), state: NodeState = NodeState.SET_HERE) = Node(
        id = "shape", kind = NodeKind.PROPERTY, name = "shape", state = state, type = TypeInfo("Shape", union), branch = branch, children = children,
        written = Range(0, 1), writtenValue = Range(0, 1), container = ContainerShape.VALUE.takeIf { branch == "[]" || branch == "[:]" },
    )

    private fun element(i: Int) = Node(id = "shape[$i]", kind = NodeKind.ELEMENT, name = "[$i]", state = NodeState.SET_HERE, type = TypeInfo("String", Control.Text(false)), value = "\"x\"", written = Range(0, 1), writtenValue = Range(0, 1), removable = true)
    private fun entry(key: String) = Node(id = "shape[$key]", kind = NodeKind.ENTRY, name = "[$key]", state = NodeState.SET_HERE, type = TypeInfo("Int", Control.Number(true)), value = "1", written = Range(0, 1), writtenValue = Range(0, 1), removable = true)

    @Test
    fun `the list branch's control is the branch's own, the other branches have none`() {
        assertEquals(listBranch.control, NodeEdits.containerControl(union("[]")))
        assertEquals(mapBranch.control, NodeEdits.containerControl(union("[:]")))
        assertNull(NodeEdits.containerControl(union("Int")))
        assertNull(NodeEdits.containerControl(union("Res")))
        assertNull(NodeEdits.containerControl(union(null, state = NodeState.NOT_SET)))
        assertTrue(NodeEdits.isContainer(union("[]")))
        assertTrue(NodeEdits.isMap(union("[:]")))
        assertFalse(NodeEdits.isMap(union("[]")))
    }

    @Test
    fun `the list branch adds and resets, the map branch adds entries, a scalar branch neither`() {
        assertEquals(listOf("addElement", "reset"), NodeEdits.actions(union("[]", listOf(element(0)))).map { it.op })
        assertEquals(listOf("addEntry", "reset"), NodeEdits.actions(union("[:]", listOf(entry("a")))).map { it.op })
        assertEquals(listOf("reset"), NodeEdits.actions(union("Int")).map { it.op })
    }

    @Test
    fun `a map branch's keys are edited and exhausted as a map's are`() {
        val map = union("[:]", listOf(entry("a"), entry("b")))
        assertTrue(NodeEdits.keyEditable(entry("a"), map))
        assertTrue(NodeEdits.keysExhausted(map))
        assertFalse(NodeEdits.keysExhausted(union("[:]", listOf(entry("a")))))
        assertFalse(NodeEdits.keyEditable(entry("a"), union("[]", listOf(entry("a")))))
    }

    @Test
    fun `the branch's items are counted and iconed as a container's, a scalar branch is not`() {
        assertEquals("2 items", ModelRows.containerSummary(union("[]", listOf(element(0), element(1)))))
        assertEquals("1 entry", ModelRows.containerSummary(union("[:]", listOf(entry("a")))))
        assertNull(ModelRows.containerSummary(union("Int")))
        assertEquals("list", ModelRows.kindIcon(union("[]")))
        assertEquals("map", ModelRows.kindIcon(union("[:]")))
        assertNull(ModelRows.kindIcon(union("Res")))
    }

    private val recordUnion = Control.Union(listOf(Control.Union.Branch("Coords", "Coordinates", shape = BranchShape.SCALAR), Control.Union.Branch("Dep", "Rich dependency", shape = BranchShape.RECORD)))
    private fun unionElement(id: String, branch: String) = Node(id = id, kind = NodeKind.ELEMENT, name = "[0]", state = NodeState.SET_HERE, type = TypeInfo("Dependency", recordUnion),
        branch = branch, value = if (branch == "Coords") "\"a\"" else null, written = Range(0, 1), writtenValue = Range(0, 1), removable = true,
        children = if (branch == "Dep") listOf(Node(id = "$id.on", kind = NodeKind.PROPERTY, name = "on", state = NodeState.NOT_SET, type = TypeInfo("String", Control.Text(false)))) else emptyList())

    @Test
    fun `a union element in a record branch carries its picker in the name column with no marker, under a list and under an op alike`() {
        val inList = unionElement("deps[0]", "Dep")
        val inOp = unionElement("presets[\"p\"].deps{0}[0]", "Dep")
        for (element in listOf(inList, inOp)) {
            assertTrue(element.id, ModelRows.pickerInName(element))
            assertFalse(element.id, ModelRows.listMarker(element))
        }
        // An inherited element, whose name column shows its branch as text (`NodeEdits.pickerSwitchable`).
        assertTrue(NodeEdits.pickerSwitchable(inList))
        val inherited = inList.copy(state = NodeState.INHERITED, written = null, writtenValue = null)
        assertTrue(ModelRows.pickerInName(inherited))
        assertFalse(NodeEdits.pickerSwitchable(inherited))
        // The branch that the value column names when the element is read-only, in a record branch and in a scalar
        // branch.
        assertNull(NodeEdits.readOnlyBranchName(inList))
        assertNull(NodeEdits.readOnlyBranchName(inOp))
        assertEquals("Coordinates", NodeEdits.readOnlyBranchName(unionElement("deps[1]", "Coords")))
        // An element in a scalar branch, and an entry.
        val scalar = unionElement("deps[1]", "Coords")
        assertFalse(ModelRows.pickerInName(scalar))
        assertFalse(ModelRows.listMarker(scalar))
        assertFalse(ModelRows.pickerInName(entry("a")))
        assertTrue(ModelRows.listMarker(entry("a")))
        // The row of the element in the record branch, in a list.
        val list = Node(id = "deps", kind = NodeKind.PROPERTY, name = "deps", state = NodeState.SET_HERE, type = TypeInfo("[Dependency]", Control.ListOf(recordUnion)), children = listOf(inList), container = ContainerShape.VALUE)
        val root = Node(id = "", kind = NodeKind.ROOT, name = "", state = NodeState.ACTIVE, type = TypeInfo("App", Control.Record), children = listOf(list))
        val row = ModelRows.visible(root, setOf("", "deps")).first { it.node.id == "deps[0]" }
        assertTrue(row.expandable)
        assertFalse(row.markerBesideValue)
        assertEquals(listOf("deps[0].on"), ModelRows.visible(root, setOf("", "deps", "deps[0]")).filter { it.depth == 3 }.map { it.node.id })
        // See `ModelRows.Row.arrowShift` for the shift of the row's arrow and of what nests under it.
        val shown = ModelRows.visible(root, setOf("", "deps", "deps[0]"))
        assertEquals(ModelRows.PICKER_ARROW_SHIFT, shown.first { it.node.id == "deps[0]" }.arrowShift)
        assertEquals(0, shown.first { it.node.id == "deps[0]" }.shift)
        val leaf = shown.first { it.node.id == "deps[0].on" }
        assertEquals(ModelRows.PICKER_ARROW_SHIFT, leaf.shift)
        assertEquals(listOf(0, 0, ModelRows.PICKER_ARROW_SHIFT), leaf.levelShifts)
        assertEquals(0, shown.first { it.node.id == "deps" }.arrowShift)
        // A pending item of the list.
        val withItem = ModelRows.withNewItem(shown, NewItem("deps", NewItemKind.ELEMENT))
        assertEquals(0, withItem.first { it.node.id.endsWith("#new") }.shift)
    }

    @Test
    fun `what nests under an inherited element or entry is read-only, under a written one it is not`() {
        val inherited = unionElement("deps[0]", "Dep").copy(state = NodeState.INHERITED, written = null, writtenValue = null)
        val written = unionElement("deps[1]", "Dep")
        val entry = Node(id = "env[\"a\"]", kind = NodeKind.ENTRY, name = "[\"a\"]", state = NodeState.INHERITED, type = TypeInfo("Res", Control.Record),
            children = listOf(Node(id = "env[\"a\"].cpu", kind = NodeKind.PROPERTY, name = "cpu", state = NodeState.INHERITED, type = TypeInfo("Int", Control.Number(true)), value = "1")))
        val root = Node(id = "", kind = NodeKind.ROOT, name = "", state = NodeState.ACTIVE, type = TypeInfo("App", Control.Record), children = listOf(
            Node(id = "deps", kind = NodeKind.PROPERTY, name = "deps", state = NodeState.SET_HERE, type = TypeInfo("[Dependency]", Control.ListOf(recordUnion)), children = listOf(inherited, written)),
            Node(id = "env", kind = NodeKind.PROPERTY, name = "env", state = NodeState.INHERITED, type = TypeInfo("[String: Res]", Control.MapOf(Control.Text(false), Control.Record)), children = listOf(entry)),
        ))
        val notes = ModelRows.insideUnwrittenMember(root)
        assertEquals(setOf("deps[0].on", "env[\"a\"].cpu"), notes.keys)
        assertEquals("Inside a list element this document does not write", notes["deps[0].on"])
        assertEquals("Inside a map entry this document does not write", notes["env[\"a\"].cpu"])
    }

    @Test
    fun `the branch's rows get the add slot under its items, a scalar branch gets none`() {
        val list = union("[]", listOf(element(0)))
        val root = Node(id = "", kind = NodeKind.ROOT, name = "", state = NodeState.ACTIVE, type = TypeInfo("App", Control.Record), children = listOf(list))
        val rows = ModelRows.visible(root, setOf("", "shape"))
        assertEquals(listOf("shape"), rows.filter { it.addSlot }.map { it.node.id })
        val scalar = Node(id = "", kind = NodeKind.ROOT, name = "", state = NodeState.ACTIVE, type = TypeInfo("App", Control.Record), children = listOf(union("Int")))
        assertTrue(ModelRows.visible(scalar, setOf("", "shape")).none { it.addSlot })
        assertEquals(Control.Text(false), itemControl(list))
    }
}
