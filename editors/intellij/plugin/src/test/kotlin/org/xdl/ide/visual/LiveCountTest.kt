package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Test
import xdl.editor.model.ContainerShape
import xdl.editor.model.Control
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.TypeInfo

/**
 * The count of a container's items ([ModelRows.liveCount]) in a plain container and in a rule body, and the add slots
 * of a rule-body container.
 */
class LiveCountTest {

    private fun node(id: String, kind: NodeKind, state: NodeState = NodeState.SET_HERE, children: List<Node> = emptyList(), control: Control = Control.MapOf(Control.Text(false), Control.Text(false)), shape: ContainerShape? = null) =
        Node(id = id, kind = kind, name = id.substringAfterLast('.'), state = state, type = TypeInfo("[String: String]", control), children = children, container = shape)

    @Test
    fun `a plain container counts its live members`() {
        val env = node("env", NodeKind.PROPERTY, shape = ContainerShape.VALUE, children = listOf(
            node("env[\"a\"]", NodeKind.ENTRY), node("env[\"b\"]", NodeKind.ENTRY), node("env[\"c\"]", NodeKind.ENTRY, NodeState.REMOVED),
        ))
        assertEquals(2, ModelRows.liveCount(env))
    }

    @Test
    fun `a rule-body container counts its ops' payload items`() {
        val empty = node("defaults[1].env", NodeKind.PROPERTY, shape = ContainerShape.OPS, children = listOf(node("defaults[1].env{0}", NodeKind.OP)))
        assertEquals(0, ModelRows.liveCount(empty))
        val one = node("defaults[1].env", NodeKind.PROPERTY, shape = ContainerShape.OPS, children = listOf(
            node("defaults[1].env{0}", NodeKind.OP, children = listOf(node("defaults[1].env{0}[\"test\"]", NodeKind.ENTRY))),
        ))
        assertEquals(1, ModelRows.liveCount(one))
        assertEquals("1 entry", ModelRows.containerSummary(one))
        assertEquals("empty", ModelRows.containerSummary(empty))
    }

    @Test
    fun `a rule-body container offers no add slot of its own, its ops do`() {
        val env = node("defaults[1].env", NodeKind.PROPERTY, shape = ContainerShape.OPS, children = listOf(
            node("defaults[1].env{0}", NodeKind.OP, children = listOf(node("defaults[1].env{0}[\"test\"]", NodeKind.ENTRY))),
        ))
        val root = node("", NodeKind.ROOT, children = listOf(env), control = Control.Record)
        val rows = ModelRows.visible(root, setOf("", "defaults[1].env", "defaults[1].env{0}"))
        val slots = rows.filter { it.addSlot }.map { it.node.id }
        assertEquals(listOf("defaults[1].env{0}"), slots)
    }
}
