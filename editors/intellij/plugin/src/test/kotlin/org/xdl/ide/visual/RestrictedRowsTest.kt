package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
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
 * A container that a lower `restrict` seals, which offers no edit control and says where the restriction is
 * (`docs/specs/visual-editor-ux.md` §4).
 */
class RestrictedRowsTest {

    private val restriction = Source(SourceKind.USER_DEFAULT, layer = "settings", at = Location("/b/settings.gradle.xdl", Range(10, 20)))

    private fun node(id: String, kind: NodeKind, control: Control, restriction: Source? = null, children: List<Node> = emptyList()) =
        Node(id = id, kind = kind, name = id, state = NodeState.SET_HERE, type = TypeInfo("[String]", control), restriction = restriction, children = children, removable = true)

    private val list = Control.ListOf(Control.Text(false))
    private val tags = node("tags", NodeKind.PROPERTY, list, restriction, listOf(node("tags[0]", NodeKind.ELEMENT, Control.Text(false))))
    private val root = node("", NodeKind.ROOT, Control.Record, children = listOf(tags))

    @Test
    fun `the container and its elements offer no actions`() {
        assertEquals(emptyList<NodeEdits.Action>(), NodeEdits.actions(tags))
        assertEquals(emptyList<NodeEdits.Action>(), NodeEdits.actions(tags.children[0], tags))
    }

    @Test
    fun `the container has no add slot`() {
        val rows = ModelRows.visible(root, setOf("", "tags"))
        assertTrue(rows.none { it.addSlot })
    }

    @Test
    fun `the container and everything under it is read-only, with the restriction as the reason`() {
        val notes = ModelRows.restrictionNotes(root)
        assertEquals(setOf("tags", "tags[0]"), notes.keys)
        assertEquals("restricted by settings default (settings.gradle.xdl)", notes["tags[0]"])
        assertEquals("restricted by settings default (settings.gradle.xdl)", ModelRows.restrictionNote(tags))
        assertEquals("1 item, restricted", ModelRows.containerSummary(tags))
    }
}
