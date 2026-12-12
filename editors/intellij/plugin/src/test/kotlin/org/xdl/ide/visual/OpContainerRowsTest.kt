package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xdl.editor.model.ContainerShape
import xdl.editor.model.Control
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.TypeInfo

/**
 * What the rows of a rule-body container and of its ops offer, and where a pending item goes under them
 * (`docs/specs/visual-editor-ux.md` §4, `docs/specs/visual-editor-edits.md` §8.3b).
 */
class OpContainerRowsTest {

    private val list = Control.ListOf(Control.Text(false))
    private val map = Control.MapOf(Control.Text(false), Control.Text(false))

    private fun node(id: String, kind: NodeKind, control: Control, children: List<Node> = emptyList(), ops: List<String> = emptyList(),
                     shape: ContainerShape? = null, removable: Boolean = false, name: String = id.substringAfterLast('.')) =
        Node(id = id, kind = kind, name = name, state = NodeState.SET_HERE, type = TypeInfo("[String]", control), children = children, ops = ops,
            container = shape, removable = removable)

    private val append = node("defaults[0].tags{0}", NodeKind.OP, list, name = "append", removable = true,
        children = listOf(node("defaults[0].tags{0}[0]", NodeKind.ELEMENT, Control.Text(false), removable = true)))
    private val remove = node("defaults[0].tags{1}", NodeKind.OP, list, name = "remove", removable = true)
    private val tags = node("defaults[0].tags", NodeKind.PROPERTY, list, children = listOf(append, remove), ops = listOf("seed", "prepend", "append", "remove"), shape = ContainerShape.OPS)
    private val put = node("defaults[0].env{0}", NodeKind.OP, map, name = "put", removable = true)
    private val env = node("defaults[0].env", NodeKind.PROPERTY, map, children = listOf(put), ops = listOf("put"), shape = ContainerShape.OPS)
    private val rule = node("defaults[0]", NodeKind.RULE, Control.Record, children = listOf(tags, env))
    private val root = node("", NodeKind.ROOT, Control.Record, children = listOf(rule))

    @Test
    fun `the container row adds ops and nothing else, each op row adds its items, moves and removes itself`() {
        assertEquals(listOf("addOp"), NodeEdits.actions(tags).map { it.op })
        assertEquals(listOf("addElement", "moveOp", "removeOp"), NodeEdits.actions(append, tags).map { it.op })
        assertEquals(listOf("addElement", "moveOp", "removeOp"), NodeEdits.actions(remove, tags).map { it.op })
        assertEquals(listOf("Move down"), NodeEdits.actions(append, tags).filter { it.op == "moveOp" }.map { it.label })
        assertEquals(listOf("Move up"), NodeEdits.actions(remove, tags).filter { it.op == "moveOp" }.map { it.label })
        // A `put` op of a map, whose items are entries.
        assertEquals(listOf("addEntry", "removeOp"), NodeEdits.actions(put, env).map { it.op })
    }

    @Test
    fun `a payload item is removable and adds after itself, like a list's element`() {
        val item = append.children[0]
        val ops = NodeEdits.actions(item, append).map { it.op }
        assertTrue(ops.contains("removeElement"))
        assertTrue(ops.contains("addElement"))
    }

    @Test
    fun `the add slot sits under each op, an empty one included, and never under the container`() {
        val rows = ModelRows.visible(root, setOf("", "defaults[0]", "defaults[0].tags", "defaults[0].tags{0}", "defaults[0].tags{1}", "defaults[0].env", "defaults[0].env{0}"))
        val slots = rows.filter { it.addSlot }.map { it.node.id }
        assertEquals(listOf("defaults[0].tags{0}", "defaults[0].tags{1}", "defaults[0].env{0}"), slots)
    }

    @Test
    fun `a pending item added from an op row goes under that op, before its add slot`() {
        val rows = ModelRows.visible(root, setOf("", "defaults[0]", "defaults[0].tags", "defaults[0].tags{0}", "defaults[0].tags{1}"))
        val item = NewItem("defaults[0].tags{1}", NewItemKind.ELEMENT)
        val shown = ModelRows.withNewItem(rows, item)
        val keys = shown.map { it.key }
        val pending = keys.indexOf(item.rowId)
        assertTrue(pending > keys.indexOf("defaults[0].tags{1}"))
        assertEquals("defaults[0].tags{1}#add", keys[pending + 1])
    }

    @Test
    fun `the container's count is its ops' items, and its summary says so`() {
        assertEquals(1, ModelRows.liveCount(tags))
        assertEquals("1 item", ModelRows.containerSummary(tags))
        assertEquals("empty", ModelRows.containerSummary(env))
    }
}
