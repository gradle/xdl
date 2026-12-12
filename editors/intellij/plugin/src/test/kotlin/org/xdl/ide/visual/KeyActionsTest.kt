package org.xdl.ide.visual

import org.junit.Assert.assertEquals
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
import xdl.editor.model.RuleInfo
import xdl.editor.model.Source
import xdl.editor.model.SourceKind
import xdl.editor.model.TypeInfo

/**
 * What the keys do on a focused row: Delete and Backspace ([NodeEdits.deleteAction]), Enter ([NodeEdits.enterAction]),
 * and the arrows after a row is closed (`docs/specs/visual-editor-ux.md` §3a).
 */
class KeyActionsTest {

    private val string = Control.Text(symbol = false)
    private val list = Control.ListOf(string)
    private val map = Control.MapOf(string, string)
    private val w = Range(0, 3)

    private fun node(
        id: String, kind: NodeKind, state: NodeState, control: Control, written: Range? = null, children: List<Node> = emptyList(),
        removable: Boolean = false, name: String = id.substringAfterLast('.'), rule: RuleInfo? = null, restriction: Source? = null,
        shape: ContainerShape? = null,
    ) = Node(
        id = id, kind = kind, name = name, state = state, type = TypeInfo("T", control), written = written, writtenValue = written,
        children = children, removable = removable, rule = rule, restriction = restriction, container = shape,
    )

    private val element = node("tags[0]", NodeKind.ELEMENT, NodeState.SET_HERE, string, w, removable = true)
    private val tags = node("tags", NodeKind.PROPERTY, NodeState.SET_HERE, list, w, children = listOf(element))
    private val entry = node("env[\"A\"]", NodeKind.ENTRY, NodeState.SET_HERE, string, w, removable = true, name = "[\"A\"]")
    private val env = node("env", NodeKind.PROPERTY, NodeState.SET_HERE, map, w, children = listOf(entry))
    private val op = node("defaults[0].tags{0}", NodeKind.OP, NodeState.SET_HERE, list, name = "append", removable = true)
    private val opContainer = node("defaults[0].tags", NodeKind.PROPERTY, NodeState.SET_HERE, list, children = listOf(op), shape = ContainerShape.OPS)
    private val rule = node("defaults[0]", NodeKind.RULE, NodeState.SET_HERE, Control.Record, rule = RuleInfo("javaLib", w), children = listOf(opContainer))
    private val slot = node("defaults", NodeKind.PROPERTY, NodeState.SET_HERE, Control.ListOf(Control.Record), w, children = listOf(rule))
    private val preset = node("presets[\"fast\"]", NodeKind.RULE, NodeState.SET_HERE, Control.Record, rule = RuleInfo("javaLib", w, preset = "fast"), name = "[\"fast\"]")
    private val presets = node("presets", NodeKind.PROPERTY, NodeState.SET_HERE, Control.MapOf(string, Control.Record), w, children = listOf(preset))

    @Test
    fun `delete on an item sends the remove its buttons offer`() {
        assertEquals("removeElement", NodeEdits.deleteAction(element, tags)?.op)
        assertEquals("removeElement", NodeEdits.deleteAction(entry, env)?.op)
        assertEquals("removeOp", NodeEdits.deleteAction(op, opContainer)?.op)
        assertEquals("removeRule", NodeEdits.deleteAction(rule, slot)?.op)
        assertEquals("removePreset", NodeEdits.deleteAction(preset, presets)?.op)
        // An inherited element, which offers no remove.
        assertNull(NodeEdits.deleteAction(node("tags[1]", NodeKind.ELEMENT, NodeState.INHERITED, string), tags))
    }

    @Test
    fun `delete on a node this document writes resets it, on an unwritten one does nothing`() {
        assertEquals("reset", NodeEdits.deleteAction(node("port", NodeKind.PROPERTY, NodeState.SET_HERE, string, w))?.op)
        assertEquals("reset", NodeEdits.deleteAction(tags)?.op)
        assertNull(NodeEdits.deleteAction(node("port", NodeKind.PROPERTY, NodeState.NOT_SET, string)))
        assertNull(NodeEdits.deleteAction(node("port", NodeKind.PROPERTY, NodeState.INHERITED, string)))
        assertNull(NodeEdits.deleteAction(node("port", NodeKind.PROPERTY, NodeState.MISSING, Control.Record)))
    }

    @Test
    fun `delete on an active extension deactivates it only when this document activates it`() {
        assertEquals("deactivate", NodeEdits.deleteAction(node("hot", NodeKind.EXTENSION, NodeState.ACTIVE, Control.Extension, w))?.op)
        // An extension activated by a default, which this document does not write.
        assertNull(NodeEdits.deleteAction(node("hot", NodeKind.EXTENSION, NodeState.ACTIVE, Control.Extension)))
        assertNull(NodeEdits.deleteAction(node("hot", NodeKind.EXTENSION, NodeState.AVAILABLE, Control.Extension)))
    }

    @Test
    fun `delete does nothing in a restricted container or on a read-only row`() {
        val restricted = tags.copy(restriction = Source(SourceKind.USER_DEFAULT, layer = "plugin"))
        assertNull(NodeEdits.deleteAction(element, restricted))
        assertNull(NodeEdits.deleteAction(restricted))
        // A row under an inactive extension, which the tree shows read-only (`ModelRows.insideInactiveExtension`).
        val ext = node("hot", NodeKind.EXTENSION, NodeState.AVAILABLE, Control.Extension, children = listOf(tags))
        val root = node("", NodeKind.ROOT, NodeState.ACTIVE, Control.Record, children = listOf(ext))
        val inactive = ModelRows.insideInactiveExtension(root)
        assertTrue(element.id in inactive && tags.id in inactive)
        assertNull(NodeEdits.deleteAction(element, tags, readOnly = element.id in inactive))
        assertNull(NodeEdits.deleteAction(tags, ext, readOnly = tags.id in inactive))
    }

    @Test
    fun `enter toggles a row with something under it, open or closed, read-only or not`() {
        assertEquals(NodeEdits.EnterAction.Toggle, NodeEdits.enterAction(tags, expandable = true))
        assertEquals(NodeEdits.EnterAction.Toggle, NodeEdits.enterAction(rule, slot, expandable = true))
        assertEquals(NodeEdits.EnterAction.Toggle, NodeEdits.enterAction(op, opContainer, expandable = true))
        assertEquals(NodeEdits.EnterAction.Toggle, NodeEdits.enterAction(node("hot", NodeKind.EXTENSION, NodeState.ACTIVE, Control.Extension, w), expandable = true))
        assertEquals(NodeEdits.EnterAction.Toggle, NodeEdits.enterAction(tags, expandable = true, readOnly = true))
    }

    @Test
    fun `enter goes into an editable row's control`() {
        assertEquals(NodeEdits.EnterAction.FocusValue, NodeEdits.enterAction(node("port", NodeKind.PROPERTY, NodeState.SET_HERE, string, w), expandable = false))
        // An unset scalar.
        assertEquals(NodeEdits.EnterAction.FocusValue, NodeEdits.enterAction(node("port", NodeKind.PROPERTY, NodeState.NOT_SET, string), expandable = false))
        assertEquals(NodeEdits.EnterAction.FocusValue, NodeEdits.enterAction(element, tags, expandable = false))
        val union = Control.Union(listOf(Control.Union.Branch("Coords", shape = BranchShape.RECORD), Control.Union.Branch("String", shape = BranchShape.SCALAR)))
        assertEquals(NodeEdits.EnterAction.FocusValue, NodeEdits.enterAction(node("at", NodeKind.PROPERTY, NodeState.SET_HERE, union, w).copy(branch = "String"), expandable = false))
        // A map entry and a preset, whose rows open with their key field.
        assertEquals(NodeEdits.EnterAction.FocusKey, NodeEdits.enterAction(entry, env, expandable = false))
        assertEquals(NodeEdits.EnterAction.FocusKey, NodeEdits.enterAction(preset, presets, expandable = false))
    }

    @Test
    fun `enter on a missing or unset row goes to what adds it`() {
        assertEquals(NodeEdits.EnterAction.FocusAction("add"), NodeEdits.enterAction(node("res", NodeKind.PROPERTY, NodeState.MISSING, Control.Record), expandable = false))
        assertEquals(NodeEdits.EnterAction.FocusAction("add"), NodeEdits.enterAction(node("res", NodeKind.PROPERTY, NodeState.NOT_SET, Control.Record), expandable = false))
        assertEquals(NodeEdits.EnterAction.FocusAction("activate"), NodeEdits.enterAction(node("hot", NodeKind.EXTENSION, NodeState.AVAILABLE, Control.Extension), expandable = false))
        // An unset record and an available extension, which show their schema under them, read-only
        // (`docs/specs/visual-editor-model.md` §10 and §13).
        assertEquals(NodeEdits.EnterAction.FocusAction("add"), NodeEdits.enterAction(node("res", NodeKind.PROPERTY, NodeState.NOT_SET, Control.Record), expandable = true))
        assertEquals(NodeEdits.EnterAction.FocusAction("activate"), NodeEdits.enterAction(node("hot", NodeKind.EXTENSION, NodeState.AVAILABLE, Control.Extension), expandable = true))
        // A missing or unset container, a rule slot among them.
        assertEquals(NodeEdits.EnterAction.FocusAction("addElement"), NodeEdits.enterAction(node("tags", NodeKind.PROPERTY, NodeState.NOT_SET, list), expandable = false))
        assertEquals(NodeEdits.EnterAction.FocusAction("addEntry"), NodeEdits.enterAction(node("env", NodeKind.PROPERTY, NodeState.MISSING, map), expandable = false))
        assertEquals(NodeEdits.EnterAction.FocusAction("addRule"), NodeEdits.enterAction(slot.copy(state = NodeState.NOT_SET, written = null, writtenValue = null, children = emptyList(), ruleSlot = true), expandable = false))
        // An unset record on a read-only row.
        assertEquals(NodeEdits.EnterAction.Toggle, NodeEdits.enterAction(node("res", NodeKind.PROPERTY, NodeState.NOT_SET, Control.Record), expandable = true, readOnly = true))
        // An inherited scalar and an inherited record.
        assertEquals(NodeEdits.EnterAction.FocusValue, NodeEdits.enterAction(node("port", NodeKind.PROPERTY, NodeState.INHERITED, string), expandable = false))
        assertEquals(NodeEdits.EnterAction.FocusAction("override"), NodeEdits.enterAction(node("res", NodeKind.PROPERTY, NodeState.INHERITED, Control.Record), expandable = false))
        // A read-only row, and a row with no control and no add.
        assertNull(NodeEdits.enterAction(node("port", NodeKind.PROPERTY, NodeState.SET_HERE, string, w), expandable = false, readOnly = true))
        assertNull(NodeEdits.enterAction(node("tags[1]", NodeKind.ELEMENT, NodeState.INHERITED, Control.Record), tags, expandable = false))
    }

    @Test
    fun `after a row is closed the keys move from it over its hidden children`() {
        // `Key.LEFT` closes the row, which leaves the selection and the open rows as Enter's toggle leaves them
        // (`enter` in `ModelTreeView.kt`).
        val root = node("", NodeKind.ROOT, NodeState.ACTIVE, Control.Record, children = listOf(tags, env))
        val open = setOf("", "tags", "env")
        val closed = ModelRows.navigate(ModelRows.visible(root, open), open, "tags", ModelRows.Key.LEFT)
        assertEquals("tags", closed.selected)
        assertEquals(open - "tags", closed.expanded)
        val down = ModelRows.navigate(ModelRows.visible(root, closed.expanded), closed.expanded, "tags", ModelRows.Key.DOWN)
        assertEquals("env", down.selected)
    }
}
