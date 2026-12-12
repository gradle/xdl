package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import xdl.editor.model.Control
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.Range
import xdl.editor.model.TypeInfo

/** Where the row of a new item goes among the rows of the tree, and what it holds ([ModelRows.withNewItem]). */
class NewItemRowsTest {

    private val symbol = Control.Text(symbol = true)

    private fun element(id: String, state: NodeState = NodeState.SET_HERE) = Node(
        id = id, kind = NodeKind.ELEMENT, name = id.substringAfter("reactions"), state = state,
        type = TypeInfo("ClassRef", symbol), value = ":a.R", written = Range(0, 1), writtenValue = Range(0, 1),
    )

    private val reactions = Node(
        id = "reactions", kind = NodeKind.PROPERTY, name = "reactions", state = NodeState.SET_HERE,
        type = TypeInfo("[ClassRef]", Control.ListOf(symbol)),
        children = listOf(element("reactions[0]"), element("reactions[1]", NodeState.REMOVED), element("reactions[2]")),
    )
    private val root = Node(
        id = "", kind = NodeKind.ROOT, name = "plugin", state = NodeState.ACTIVE, type = TypeInfo("Plugin", Control.Record),
        children = listOf(reactions, Node(id = "tags", kind = NodeKind.PROPERTY, name = "tags", state = NodeState.NOT_SET, type = TypeInfo("String", Control.Text(symbol = false)))),
    )
    private val rows = ModelRows.filtered(root, setOf("", "reactions"), ModelRows.Filter.ALL)

    private fun keys(item: NewItem) = ModelRows.withNewItem(rows, item).map { it.key }

    @Test
    fun `after the live element it follows, counting live elements only`() {
        assertEquals(listOf("", "reactions", "reactions[0]", "reactions#new", "reactions[1]", "reactions[2]", "reactions#add", "tags"),
            keys(NewItem("reactions", NewItemKind.ELEMENT, index = 0)))
        assertEquals(listOf("", "reactions", "reactions[0]", "reactions[1]", "reactions[2]", "reactions#new", "reactions#add", "tags"),
            keys(NewItem("reactions", NewItemKind.ELEMENT, index = 1)))
    }

    @Test
    fun `at the end, before the list's add row`() {
        assertEquals(listOf("", "reactions", "reactions[0]", "reactions[1]", "reactions[2]", "reactions#new", "reactions#add", "tags"),
            keys(NewItem("reactions", NewItemKind.ELEMENT)))
    }

    @Test
    fun `the row is an element of the list's element type, one level in`() {
        val row = ModelRows.withNewItem(rows, NewItem("reactions", NewItemKind.ELEMENT)).single { it.key == "reactions#new" }
        assertEquals(NodeKind.ELEMENT, row.node.kind)
        assertEquals(symbol, row.node.type.control)
        assertEquals(2, row.depth)
    }

    @Test
    fun `a map entry goes at the map's end, as an entry of its values' type`() {
        val env = Node(
            id = "env", kind = NodeKind.PROPERTY, name = "env", state = NodeState.SET_HERE,
            type = TypeInfo("[String: Int]", Control.MapOf(Control.Text(symbol = false), Control.Number(integral = true))),
            children = listOf(element("env[\"A\"]").copy(kind = NodeKind.ENTRY)),
        )
        val withMap = ModelRows.filtered(root.copy(children = root.children + env), setOf("", "reactions", "env"), ModelRows.Filter.ALL)
        val shown = ModelRows.withNewItem(withMap, NewItem("env", NewItemKind.ENTRY))
        assertEquals(listOf("env", "env#entry0", "env#new", "env#add"), shown.map { it.key }.dropWhile { it != "env" })
        val row = shown.single { it.key == "env#new" }
        assertEquals(NodeKind.ENTRY, row.node.kind)
        assertEquals(Control.Number(integral = true), row.node.type.control)
    }

    @Test
    fun `a container not shown, or a property that is no container, gets none`() {
        assertSame(rows, ModelRows.withNewItem(rows, NewItem("missing", NewItemKind.ELEMENT)))
        assertSame(rows, ModelRows.withNewItem(rows, NewItem("tags", NewItemKind.ELEMENT)))
    }
}
