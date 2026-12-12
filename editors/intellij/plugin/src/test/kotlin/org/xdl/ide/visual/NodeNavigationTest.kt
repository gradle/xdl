package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.xdl.ide.visual.NodeNavigation.Declaration
import xdl.editor.model.Control
import xdl.editor.model.HeadKind
import xdl.editor.model.Location
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.Range
import xdl.editor.model.RuleInfo
import xdl.editor.model.RuleTarget
import xdl.editor.model.Source
import xdl.editor.model.SourceKind
import xdl.editor.model.TypeInfo

/**
 * Where Go to Declaration starts from a row, by the kind and the state of its node ([NodeNavigation.declaration],
 * `docs/specs/visual-editor-ux.md` §3a).
 */
class NodeNavigationTest {

    private val schema = Location("file:///app.xdls", Range(40, 44))
    private val rule = Location("file:///settings.gradle.xdl", Range(100, 120))

    private fun node(
        kind: NodeKind = NodeKind.PROPERTY, state: NodeState = NodeState.SET_HERE, written: Range? = null,
        declaredAt: Location? = null, source: Source? = null, rule: RuleInfo? = null,
    ) = Node(
        id = "n", kind = kind, name = "n", state = state, type = TypeInfo("Int", Control.Number(integral = true)),
        written = written, writtenValue = written, declaredAt = declaredAt, source = source, rule = rule,
    )

    @Test
    fun `a written property is asked at its name, whatever else the model knows of it`() {
        val written = Range(10, 20)
        assertEquals(Declaration.AtName(10), NodeNavigation.declaration(node(written = written, declaredAt = schema, source = Source(SourceKind.CONFIG))))
        // A written property that is invalid.
        assertEquals(Declaration.AtName(10), NodeNavigation.declaration(node(state = NodeState.INVALID, written = written, declaredAt = schema)))
    }

    @Test
    fun `a written extension, element and the root are asked at the start of what they write`() {
        assertEquals(Declaration.AtName(5), NodeNavigation.declaration(node(kind = NodeKind.EXTENSION, state = NodeState.ACTIVE, written = Range(5, 30), declaredAt = schema)))
        assertEquals(Declaration.AtName(7), NodeNavigation.declaration(node(kind = NodeKind.ELEMENT, written = Range(7, 9), source = Source(SourceKind.CONFIG))))
        assertEquals(Declaration.AtName(0), NodeNavigation.declaration(node(kind = NodeKind.ROOT, state = NodeState.ACTIVE, written = Range(0, 50), declaredAt = schema)))
    }

    @Test
    fun `a rule or preset entry is asked at its head, not at the start of its range`() {
        val info = RuleInfo("javaLib", Range(33, 40), preset = "fast", target = RuleTarget(HeadKind.ROOT, "a.JavaLibrary"))
        assertEquals(Declaration.AtName(33), NodeNavigation.declaration(node(kind = NodeKind.RULE, written = Range(25, 60), rule = info)))
    }

    @Test
    fun `a property the file does not write goes to its schema declaration, before where its value comes from`() {
        assertEquals(Declaration.At(schema), NodeNavigation.declaration(node(state = NodeState.NOT_SET, declaredAt = schema)))
        assertEquals(Declaration.At(schema), NodeNavigation.declaration(node(state = NodeState.MISSING, declaredAt = schema)))
        val inherited = Source(SourceKind.USER_DEFAULT, layer = "settings", at = rule)
        assertEquals(Declaration.At(schema), NodeNavigation.declaration(node(state = NodeState.INHERITED, declaredAt = schema, source = inherited)))
        assertEquals(Declaration.At(schema), NodeNavigation.declaration(node(kind = NodeKind.EXTENSION, state = NodeState.AVAILABLE, declaredAt = schema)))
    }

    @Test
    fun `without a schema declaration, an inherited node goes to where its value comes from`() {
        val inherited = Source(SourceKind.USER_DEFAULT, layer = "settings", at = rule)
        assertEquals(Declaration.At(rule), NodeNavigation.declaration(node(kind = NodeKind.ELEMENT, state = NodeState.INHERITED, source = inherited)))
        assertEquals(Declaration.At(rule), NodeNavigation.declaration(node(kind = NodeKind.ENTRY, state = NodeState.REMOVED, source = inherited)))
    }

    @Test
    fun `a node with no name written and no location known navigates nowhere`() {
        assertNull(NodeNavigation.declaration(node(state = NodeState.NOT_SET)))
        assertNull(NodeNavigation.declaration(node(kind = NodeKind.ELEMENT, state = NodeState.INHERITED, source = Source(SourceKind.COMPOSED))))
    }
}
