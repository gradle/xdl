package org.xdl.ide.visual

import androidx.compose.runtime.mutableStateOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xdl.editor.model.BranchShape
import xdl.editor.model.Control
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.Range
import xdl.editor.model.TypeInfo

/**
 * What sends, keeps or drops the pending new item of a container ([NewItems]), whatever is entered first, and which
 * of its controls takes the focus.
 */
class NewItemsTest {

    private val logger = Control.Union.Branch("LogToStdout", shape = BranchShape.RECORD)
    private val destinations = Control.Union(listOf(logger, Control.Union.Branch("String", shape = BranchShape.SCALAR)))
    private val state = mutableStateOf<NewItem?>(null)
    private val opened = mutableListOf<String>()
    private val items = NewItems(state, open = { opened += it }, count = { 4 }, under = { id, ancestor -> id.startsWith("$ancestor.") })
    private val sent = mutableListOf<EditPlanClient.Op>()

    @Test
    fun `an entry's branch picked before its key keeps the entry pending, and the key then sends it`() {
        items.start("loggingDestinations", NewItemKind.ENTRY)
        assertEquals(listOf("loggingDestinations"), opened)

        items.enter(destinations, sent::add) { it.copy(branch = logger) }
        val pending = items.current
        assertNotNull(pending)
        assertFalse(pending!!.sent)
        assertTrue(sent.isEmpty())

        items.enter(destinations, sent::add) { it.copy(key = ":warn", keyText = "warn") }
        assertEquals(listOf(EditPlanClient.Op("addEntry", "loggingDestinations", key = ":warn", branch = "LogToStdout")), sent)
        assertTrue(items.current!!.sent)
        assertEquals(5, items.current!!.expected)
    }

    @Test
    fun `a pending entry's branch can be picked again, the last pick sent`() {
        val text = Control.Union.Branch("String", shape = BranchShape.SCALAR)
        items.start("loggingDestinations", NewItemKind.ENTRY)
        items.enter(destinations, sent::add) { it.copy(branch = logger) }
        items.enter(destinations, sent::add) { it.copy(branch = text, value = null, valueText = null) }
        assertEquals(text, items.current!!.branch)
        assertTrue(sent.isEmpty())
        items.enter(destinations, sent::add) { it.copy(key = ":warn", keyText = "warn") }
        assertEquals(listOf(EditPlanClient.Op("addEntry", "loggingDestinations", key = ":warn", branch = "String")), sent)
    }

    @Test
    fun `an entry left with no key stays pending until a discard drops it`() {
        items.start("env", NewItemKind.ENTRY)
        assertNotNull(items.current)
        items.close()
        assertNull(items.current)
    }

    @Test
    fun `a refused entry is the user's again, with what they entered`() {
        items.start("env", NewItemKind.ENTRY)
        items.enter(Control.Text(symbol = false), sent::add) { it.copy(key = "\"A\"", keyText = "A") }
        assertTrue(items.current!!.sent)
        items.refused()
        assertFalse(items.current!!.sent)
        assertEquals("A", items.current!!.keyText)
    }

    @Test
    fun `a refused entry sent again with another key, and a second refusal, keep it the user's`() {
        items.start("env", NewItemKind.ENTRY)
        items.enter(Control.Text(symbol = false), sent::add) { it.copy(key = "\"A\"", keyText = "A") }
        items.refused()
        items.enter(Control.Text(symbol = false), sent::add) { it.copy(key = "\"B\"", keyText = "B") }
        assertEquals(listOf("\"A\"", "\"B\""), sent.map { it.key })
        assertTrue(items.current!!.sent)
        items.refused()
        assertFalse(items.current!!.sent)
        assertEquals("B", items.current!!.keyText)
        // The value edited, and not the key.
        items.enter(Control.Text(symbol = false), sent::add) { it.copy(value = "\"v\"", valueText = "v") }
        assertEquals(3, sent.size)
        assertEquals("\"B\"", sent.last().key)
    }

    @Test
    fun `a refusal reaching an item not sent leaves it pending`() {
        // A refusal of an earlier attempt, still shown at the container, reaches the new item when it starts.
        items.start("env", NewItemKind.ENTRY)
        items.refused()
        assertNotNull(items.current)
        assertFalse(items.current!!.sent)
        items.enter(Control.Text(symbol = false), sent::add) { it.copy(key = "\"C\"", keyText = "C") }
        assertEquals(1, sent.size)
    }

    @Test
    fun `after a refusal and a discard, a new item starts and sends afresh`() {
        items.start("env", NewItemKind.ENTRY)
        items.enter(Control.Text(symbol = false), sent::add) { it.copy(key = "\"A\"", keyText = "A") }
        items.refused()
        items.close()
        assertNull(items.current)
        items.start("env", NewItemKind.ENTRY)
        assertNull(items.current!!.key)
        items.enter(Control.Text(symbol = false), sent::add) { it.copy(key = "\"D\"", keyText = "D") }
        assertEquals(2, sent.size)
        assertTrue(items.current!!.sent)
    }

    private fun map(state: NodeState, written: Range? = null) = Node(
        id = "extra", kind = NodeKind.PROPERTY, name = "extra", state = state,
        type = TypeInfo("[String: Int]", Control.MapOf(Control.Text(symbol = false), Control.Number(integral = true))),
        written = written, writtenValue = written,
    )

    @Test
    fun `adding to a missing map writes the map at once and keeps the entry pending`() {
        // "+" on a required map that the file does not write, before the entry is complete.
        items.start(map(NodeState.MISSING), NewItemKind.ENTRY, sent::add)
        assertEquals(listOf(EditPlanClient.Op("add", "extra")), sent)
        assertEquals("extra", items.current!!.container)
        assertFalse(items.current!!.sent)
    }

    @Test
    fun `adding to a map not set writes it too, and to a written or inherited one does not`() {
        assertEquals(EditPlanClient.Op("add", "extra"), containerWrite(map(NodeState.NOT_SET)))
        assertNull(containerWrite(map(NodeState.SET_HERE, Range(0, 9))))
        assertNull(containerWrite(map(NodeState.INHERITED)))
    }

    @Test
    fun `resetting or removing the container, or anything above it, drops the pending item`() {
        // TODO: Send a removal too, such as `removeElement` on an ancestor of the container, and assert that it drops
        // the pending item. Today the test sends only a `reset` and an `applyPreset`.
        //
        // A map reset while an entry is pending, which removes the map from the file.
        items.start("app.extra", NewItemKind.ENTRY)
        items.edited(EditPlanClient.Op("reset", "app.extra"))
        assertNull(items.current)
        items.start("app.extra", NewItemKind.ENTRY)
        items.edited(EditPlanClient.Op("applyPreset", "app"))
        assertNull(items.current)
    }

    @Test
    fun `writing or owning the container, and edits elsewhere, keep the pending item`() {
        items.start("app.extra", NewItemKind.ENTRY)
        items.edited(EditPlanClient.Op("add", "app.extra"))
        items.edited(EditPlanClient.Op("own", "app.extra"))
        items.edited(EditPlanClient.Op("set", "app.name", "\"x\""))
        items.edited(EditPlanClient.Op("reset", "app.extras"))
        assertNotNull(items.current)
    }

    @Test
    fun `a new entry's key control takes the focus first, whatever control enters the key`() {
        // An entry whose key is picked from a set, with no text field for the key.
        val entry = NewItem("flags", NewItemKind.ENTRY)
        assertTrue(entry.focusesKey)
        assertFalse(entry.focusesValue)
        val keyed = entry.copy(key = ":a", keyText = "a")
        assertFalse(keyed.focusesKey)
        assertTrue(keyed.focusesValue)
        assertFalse(keyed.copy(value = "true").focusesValue)
    }

    @Test
    fun `a new element's value control takes the focus at once`() {
        assertTrue(NewItem("names", NewItemKind.ELEMENT).focusesValue)
        assertTrue(NewItem("names", NewItemKind.ELEMENT, branch = logger).focusesValue)
    }
}
