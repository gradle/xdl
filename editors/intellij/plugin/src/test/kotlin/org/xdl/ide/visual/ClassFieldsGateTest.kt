package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Test
import xdl.editor.model.BranchShape
import xdl.editor.model.ClassRef
import xdl.editor.model.Control
import xdl.editor.model.EditorModel
import xdl.editor.model.ModelState
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.TypeInfo

/**
 * The class fields that the Visual tab drops from a model when the server does not serve `classRef`
 * ([withoutClassFields], `docs/specs/intellij-lsp4ij-plugin.md` §4.13).
 */
class ClassFieldsGateTest {

    private val classRef = ClassRef("org.gradle.api.Plugin", nestedAllowed = false)

    private fun node(id: String, control: Control, children: List<Node> = emptyList()) =
        Node(id, NodeKind.PROPERTY, id, state = NodeState.NOT_SET, type = TypeInfo("T", control), children = children)

    @Test
    fun withoutClassFieldsEveryTextControlIsAPlainField() {
        val classField = Control.Text(symbol = true, classRef = classRef)
        val model = EditorModel(
            ModelState.CURRENT,
            node(
                "", Control.Record,
                listOf(
                    node("implementationClass", classField),
                    node("reactions", Control.ListOf(classField)),
                    node("byName", Control.MapOf(Control.Text(symbol = false), classField)),
                    node(
                        "either",
                        Control.Union(listOf(Control.Union.Branch("LIST", shape = BranchShape.LIST, control = Control.ListOf(classField)))),
                        listOf(node("either[0]", classField)),
                    ),
                ),
            ),
        )
        val plain = Control.Text(symbol = true)
        val expected = EditorModel(
            ModelState.CURRENT,
            node(
                "", Control.Record,
                listOf(
                    node("implementationClass", plain),
                    node("reactions", Control.ListOf(plain)),
                    node("byName", Control.MapOf(Control.Text(symbol = false), plain)),
                    node(
                        "either",
                        Control.Union(listOf(Control.Union.Branch("LIST", shape = BranchShape.LIST, control = Control.ListOf(plain)))),
                        listOf(node("either[0]", plain)),
                    ),
                ),
            ),
        )
        assertEquals(expected, withoutClassFields(model))
    }
}
