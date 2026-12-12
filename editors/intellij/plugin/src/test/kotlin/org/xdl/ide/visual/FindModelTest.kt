package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import xdl.editor.model.Control
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.Range
import xdl.editor.model.RuleInfo
import xdl.editor.model.TypeInfo

/** The rows that match a find query, the ranges of a match, and the steps between matches ([FindModel]). */
class FindModelTest {

    private val text = Control.Text(symbol = false)

    private fun node(id: String, displayName: String? = null, value: String? = null, control: Control = Control.Number(true), state: NodeState = NodeState.SET_HERE, children: List<Node> = emptyList()) =
        Node(id = id, kind = NodeKind.PROPERTY, name = id.substringAfterLast('.'), displayName = displayName, state = state,
            type = TypeInfo("T", control), value = value, children = children, written = Range(0, 1), writtenValue = Range(0, 1))

    private val root = Node(
        id = "", kind = NodeKind.ROOT, name = "app", state = NodeState.ACTIVE, type = TypeInfo("App", Control.Record),
        children = listOf(
            node("res", displayName = "Resources", control = Control.Record, children = listOf(
                node("res.cpu", displayName = "CPUs", value = "4"),
                node("res.memory", displayName = "Memory", value = "512"),
            )),
            node("mainClass", displayName = "Main class", value = "\"org.example.Main\"", control = text),
            node("env", control = Control.MapOf(text, text), children = listOf(
                node("env[\"MODE\"]", value = "\"main\"", control = text).copy(kind = NodeKind.ENTRY, name = "[\"MODE\"]"),
            )),
            node("tags", control = Control.ListOf(text), children = listOf(
                node("tags[0]", value = "\"fast\"", control = text).copy(kind = NodeKind.ELEMENT, name = "[0]"),
            )),
            node("debug", state = NodeState.NOT_SET),
        ),
    )

    private fun ids(query: String, readOnly: Boolean = false) = FindModel.matches(root, query, readOnly).map { it.id }

    @Test
    fun `occurrences ignore case and do not overlap`() {
        assertEquals(listOf(0..1, 4..5), FindModel.occurrences("abXXab", "AB"))
        assertEquals(listOf(0..1, 2..3), FindModel.occurrences("aaaa", "aa"))
        assertEquals(emptyList<IntRange>(), FindModel.occurrences("abc", ""))
        assertEquals(emptyList<IntRange>(), FindModel.occurrences("a", "ab"))
    }

    @Test
    fun `display names, code names, map keys and values match, in tree order with collapsed parts`() {
        // `cpu` is only in one row, in its display name and its code name. `main` is in a display name, a code name, a
        // value and the value of a map entry.
        assertEquals(listOf("res.cpu"), ids("cpu"))
        assertEquals(listOf("mainClass", "env[\"MODE\"]"), ids("main"))
        assertEquals(listOf("env[\"MODE\"]"), ids("mode"))
        assertEquals(listOf("tags[0]"), ids("fast"))
        assertEquals(listOf("res.memory"), ids("512"))
        assertEquals(emptyList<String>(), ids(""))
    }

    @Test
    fun `a preset's title line matches, apart from its key`() {
        val preset = Node(id = "presets[\"fast\"]", kind = NodeKind.RULE, name = "[\"fast\"]", displayName = "Fast build",
            state = NodeState.SET_HERE, type = TypeInfo("default", Control.Record),
            rule = RuleInfo("javaApp", Range(0, 7), preset = "fast"))
        val r = root.copy(children = listOf(preset))
        val byTitle = FindModel.matches(r, "build", readOnly = false).single()
        assertEquals(listOf(5..9), byTitle.presetTitle)
        assertEquals(emptyList<IntRange>(), byTitle.title)
        val byKey = FindModel.matches(r, "fast", readOnly = false).single()
        assertEquals(listOf(0..3), byKey.title)
        assertEquals(listOf(0..3), byKey.presetTitle)
    }

    @Test
    fun `a list element's marker and a state word are not text to find`() {
        assertEquals(emptyList<String>(), ids("•"))
        assertEquals(emptyList<String>(), ids("not set"))
    }

    @Test
    fun `match ranges are in the texts the row shows`() {
        val main = FindModel.matches(root, "main", readOnly = false).first { it.id == "mainClass" }
        assertEquals(listOf(0..3), main.title)
        assertEquals(listOf(0..3), main.name)
        assertEquals(FindModel.Shown("org.example.Main", FindModel.Shape.FIELD), main.shown)
        assertEquals(listOf(12..15), main.value)
        val readOnly = FindModel.matches(root, "main", readOnly = true).first { it.id == "mainClass" }
        assertEquals(FindModel.Shown("org.example.Main", FindModel.Shape.TEXT), readOnly.shown)
        assertEquals(listOf(12..15), readOnly.value)
    }

    @Test
    fun `the code name shows only where it differs from the title`() {
        assertEquals("mainClass", ModelRows.codeName(root.children[1]))
        assertNull(ModelRows.codeName(root.children[2]))
        assertNull(ModelRows.codeName(root.children[2].children[0]))
    }

    @Test
    fun `a filter limits the matches to the rows it shows`() {
        val among = ModelRows.filtered(root, emptySet(), ModelRows.Filter.NOT_SET).map { it.node.id }.toSet()
        assertEquals(listOf("debug"), FindModel.matches(root, "debug", readOnly = false, among = among).map { it.id })
        assertEquals(emptyList<String>(), FindModel.matches(root, "cpu", readOnly = false, among = among).map { it.id })
    }

    @Test
    fun `values just sent are found in place of the model's`() {
        assertEquals(listOf("res.cpu"), FindModel.matches(root, "16", readOnly = false, pending = mapOf("res.cpu" to "16")).map { it.id })
    }

    @Test
    fun `next and previous wrap around, from any row`() {
        val order = FindModel.order(root).map { it.id }
        assertEquals(listOf("", "res", "res.cpu", "res.memory", "mainClass", "env", "env[\"MODE\"]", "tags", "tags[0]", "debug"), order)
        val hits = listOf("res.cpu", "mainClass", "tags[0]")
        assertEquals("mainClass", FindModel.step(order, hits, "res.cpu", forward = true))
        assertEquals("res.cpu", FindModel.step(order, hits, "tags[0]", forward = true))
        assertEquals("tags[0]", FindModel.step(order, hits, "res.cpu", forward = false))
        assertEquals("res.cpu", FindModel.step(order, hits, "mainClass", forward = false))
        // From rows that are not matches.
        assertEquals("mainClass", FindModel.step(order, hits, "res.memory", forward = true))
        assertEquals("res.cpu", FindModel.step(order, hits, "res.memory", forward = false))
        assertEquals("res.cpu", FindModel.step(order, hits, "debug", forward = true))
        assertEquals("res.cpu", FindModel.step(order, hits, null, forward = true))
        assertEquals("tags[0]", FindModel.step(order, hits, null, forward = false))
        assertNull(FindModel.step(order, emptyList(), "res", forward = true))
    }

    @Test
    fun `typing keeps the current match while it still matches`() {
        val order = FindModel.order(root).map { it.id }
        assertEquals("mainClass", FindModel.step(order, listOf("mainClass", "tags[0]"), "mainClass", forward = true, inclusive = true))
        assertEquals("tags[0]", FindModel.step(order, listOf("tags[0]"), "mainClass", forward = true, inclusive = true))
    }

    @Test
    fun `going to a match opens its containers`() {
        assertEquals(listOf("", "res"), FindModel.ancestors(root, "res.cpu"))
        assertEquals(emptyList<String>(), FindModel.ancestors(root, ""))
    }

    @Test
    fun `the count says which match is current`() {
        assertEquals("2/3", FindModel.count(listOf("a", "b", "c"), "b"))
        assertEquals("3 results", FindModel.count(listOf("a", "b", "c"), "x"))
        assertEquals("1 result", FindModel.count(listOf("a"), null))
        assertEquals("0 results", FindModel.count(emptyList(), null))
    }

    @Test
    fun `docs match while the rows show them`() {
        val documented = Node(id = "", kind = NodeKind.ROOT, name = "app", state = NodeState.ACTIVE, type = TypeInfo("App", Control.Record),
            children = listOf(node("port").copy(docs = "The port the server listens on.")))
        assertEquals(emptyList<String>(), FindModel.matches(documented, "listens", readOnly = false).map { it.id })
        val match = FindModel.matches(documented, "listens", readOnly = false, docs = true).single()
        assertEquals("port", match.id)
        assertEquals(listOf(20 until 27), match.docs)
    }
}
