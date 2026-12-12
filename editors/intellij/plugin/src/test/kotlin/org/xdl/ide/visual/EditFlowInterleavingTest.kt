package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import xdl.editor.model.Control
import xdl.editor.model.EditorModel
import xdl.editor.model.ModelState
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.TypeInfo
import xdl.editor.presentation.FieldPhase

/**
 * [EditFlow] under interleavings of events that the IDE can produce and [EditFlowTest] does not walk
 * (`docs/specs/visual-editor-ux.md` §4).
 */
class EditFlowInterleavingTest {

    private val flow = EditFlow()
    private var state = VisualState(textSha = "t0")

    private fun op(kind: String, node: String, literal: String? = null, key: String? = null, index: Int? = null, at: String? = null) =
        EditPlanClient.Op(kind, node, literal = literal, key = key, index = index, at = at)

    private fun plan(select: String?) = EditPlanClient.Plan("t0", "label", emptyList(), select)

    private fun node(id: String, kind: NodeKind = NodeKind.PROPERTY, value: String? = null, children: List<Node> = emptyList()) =
        Node(id = id, kind = kind, name = id.substringAfterLast('.'), state = NodeState.SET_HERE, type = TypeInfo("String", Control.Text(false)), value = value, children = children)

    private fun model(vararg nodes: Node, sha: String = "t1") = EditorModel(ModelState.CURRENT, node("", NodeKind.ROOT, children = nodes.toList()), textSha = sha)

    /**
     * The operations to resend when [model] arrives, taken with [EditFlow.takeResend] as [XdlVisualEditor] takes them
     * in a later event. Stores the new state in [state].
     */
    private fun arrive(model: EditorModel, current: Boolean = true, gaveUp: Boolean = false): List<EditPlanClient.Op> {
        val arrival = flow.modelArrived(model, state, current = current, gaveUp = gaveUp)
        state = arrival.state
        return flow.takeResend().also { assertEquals(arrival.resend, it) }
    }

    private fun send(op: EditPlanClient.Op): EditFlow.Next {
        val (next, decision) = flow.sending(op, state)
        state = next
        return decision
    }

    private fun sent(op: EditPlanClient.Op): Int = (send(op) as EditFlow.Next.Send).generation

    @Test
    fun `two operations in flight, the second answered first, both applied, both pending until the model has them`() {
        arrive(model(node("port", value = "8"), node("name", value = "\"a\"")))
        val a = op("set", "port", literal = "9")
        val b = op("set", "name", literal = "\"b\"")
        val ga = sent(a)
        val gb = sent(b)
        assertEquals(ga, gb)
        assertTrue(flow.hasPending())
        assertEquals(mapOf("port" to "9", "name" to "\"b\""), state.pending)
        assertTrue(flow.answered(b, gb))
        state = flow.applied(b, plan(null), state).state
        assertTrue(flow.hasPending())
        assertTrue(flow.answered(a, ga))
        state = flow.applied(a, plan(null), state).state
        assertFalse(flow.hasPending())
        assertEquals(mapOf("port" to "9", "name" to "\"b\""), state.pending)
        arrive(model(node("port", value = "9"), node("name", value = "\"b\"")))
        assertTrue(state.pending.isEmpty())
    }

    @Test
    fun `two operations in flight, one refused after the model echoed the other's value`() {
        arrive(model(node("port", value = "8"), node("name", value = "\"a\"")))
        val a = op("set", "port", literal = "9")
        val b = op("set", "name", literal = "\"b\"")
        val ga = sent(a)
        val gb = sent(b)
        flow.answered(a, ga)
        state = flow.applied(a, plan(null), state).state
        flow.documentChanged()
        arrive(model(node("port", value = "9"), node("name", value = "\"a\"")))
        // TODO: Keep the literal of an operation that has no answer yet when a current model arrives. Then assert here
        // that `state.pending` holds only the literal of `b`. Today a current model drops every pending literal
        // (`EditFlow.modelArrived`).
        assertTrue(state.pending.isEmpty())
        assertTrue(flow.hasPending())
        flow.answered(b, gb)
        state = flow.refused(b, "no", state)
        assertEquals("no", state.refusals["name"])
        assertTrue(state.pending.isEmpty())
        assertNull(state.refusals["port"])
    }

    @Test
    fun `an undo while an operation waits for the model drops it, nothing is resent and its literal goes`() {
        arrive(model(node("port", value = "8")))
        flow.documentChanged()
        val set = op("set", "port", literal = "9")
        assertEquals(EditFlow.Next.Deferred, send(set))
        assertEquals("9", state.pending["port"])
        state = flow.cancelPending(state)
        assertNull(state.pending["port"])
        assertFalse(flow.hasPending())
        assertTrue(arrive(model(node("port", value = "8"))).isEmpty())
    }

    @Test
    fun `an undo after the current model and before the resend cancels the deferred operation`() {
        arrive(model(node("port", value = "8")))
        flow.documentChanged()
        val set = op("set", "port", literal = "9")
        assertEquals(EditFlow.Next.Deferred, send(set))
        // `XdlVisualEditor` resends `set` in a later event, and the undo comes before that event.
        val arrival = flow.modelArrived(model(node("port", value = "8")), state, current = true, gaveUp = false)
        state = arrival.state
        assertEquals(listOf(set), arrival.resend)
        assertTrue(flow.hasPending())
        state = flow.cancelPending(state)
        assertFalse(flow.hasPending())
        assertTrue(flow.takeResend().isEmpty())
    }

    @Test
    fun `an undo while an operation is in flight, its answer no longer counts, and a new send is a new generation`() {
        arrive(model(node("port", value = "8")))
        val set = op("set", "port", literal = "9")
        val gen = sent(set)
        state = flow.cancelPending(state)
        assertFalse(flow.answered(set, gen))
        assertFalse(flow.hasPending())
        val again = op("set", "port", literal = "10")
        val next = sent(again)
        assertTrue(next != gen)
        assertTrue(flow.answered(again, next))
    }

    @Test
    fun `a model for an older text keeps the pending literal and the refusals, the current one drops the literal`() {
        arrive(model(node("port", value = "8")))
        val set = op("set", "port", literal = "9")
        val gen = sent(set)
        flow.answered(set, gen)
        state = flow.applied(set, plan(null), state).state
        flow.documentChanged()
        state = state.copy(refusals = mapOf("name" to "old"))
        val resend = arrive(model(node("port", value = "8"), sha = "old"), current = false)
        assertTrue(resend.isEmpty())
        assertEquals("9", state.pending["port"])
        assertEquals("old", state.refusals["name"])
        assertFalse(flow.current)
        arrive(model(node("port", value = "9"), sha = "new"))
        assertTrue(flow.current)
        assertNull(state.pending["port"])
        assertEquals("old", state.refusals["name"])
    }

    @Test
    fun `giving up on an older text drops what was waiting, so nothing never written shows`() {
        arrive(model(node("port", value = "8")))
        flow.documentChanged()
        val set = op("set", "port", literal = "9")
        assertEquals(EditFlow.Next.Deferred, send(set))
        val resend = arrive(model(node("port", value = "8"), sha = "old"), current = false, gaveUp = true)
        assertTrue(resend.isEmpty())
        assertNull(state.pending["port"])
        assertFalse(flow.hasPending())
    }

    @Test
    fun `a deferred operation follows its node through a rename and an add applied before the model`() {
        arrive(model(node("env", children = listOf(node("env[\"a\"]", NodeKind.ENTRY, value = "1"), node("env[\"b\"]", NodeKind.ENTRY, value = "2")))))
        val rename = op("renameKey", "env[\"a\"]", key = "\"c\"")
        val gr = sent(rename)
        flow.answered(rename, gr)
        state = flow.applied(rename, plan("env[\"c\"]"), state).state
        flow.documentChanged()
        // A value typed on the row of the old id, before the model shows the rename.
        val setOld = op("set", "env[\"a\"]", literal = "3")
        assertEquals(EditFlow.Next.Deferred, send(setOld))
        val resend = arrive(model(node("env", children = listOf(node("env[\"c\"]", NodeKind.ENTRY, value = "1"), node("env[\"b\"]", NodeKind.ENTRY, value = "2")))))
        assertEquals(listOf(setOld.copy(node = "env[\"c\"]")), resend)
    }

    @Test
    fun `a deferred operation on an element removed before the model keeps its id, for the server to refuse`() {
        arrive(model(node("deps", children = listOf(node("deps[0]", NodeKind.ELEMENT, value = "1"), node("deps[1]", NodeKind.ELEMENT, value = "2")))))
        val remove = op("removeElement", "deps[0]")
        val gr = sent(remove)
        flow.answered(remove, gr)
        state = flow.applied(remove, plan(null), state).state
        flow.documentChanged()
        val setGone = op("set", "deps[0]", literal = "9")
        val setAfter = op("set", "deps[1]", literal = "8")
        assertEquals(EditFlow.Next.Deferred, send(setGone))
        assertEquals(EditFlow.Next.Deferred, send(setAfter))
        val resend = arrive(model(node("deps", children = listOf(node("deps[0]", NodeKind.ELEMENT, value = "2")))))
        // See `FieldKeys.translate` for the ids of the two edits.
        assertEquals(listOf(setGone, setAfter.copy(node = "deps[0]")), resend)
    }

    @Test
    fun `a stale answer defers the operation and marks the model behind, the next current model resends it`() {
        arrive(model(node("port", value = "8")))
        val set = op("set", "port", literal = "9")
        val gen = sent(set)
        flow.answered(set, gen)
        flow.stale(set)
        assertFalse(flow.current)
        assertTrue(flow.hasPending())
        // An edit made before the next current model.
        val more = op("set", "name", literal = "\"n\"")
        assertEquals(EditFlow.Next.Deferred, send(more))
        assertEquals(listOf(set, more), arrive(model(node("port", value = "8"), node("name", value = "\"a\""))))
        assertFalse(flow.hasPending())
    }

    @Test
    fun `drafts follow applied edits only with the model that shows them, through two adds in a row`() {
        arrive(model(node("deps", children = listOf(node("deps[0]", NodeKind.ELEMENT, value = "1")))))
        val draft = flow.fields.record("deps[0]", "1")
        draft.phase = FieldPhase.TYPING
        val first = op("addElement", "deps", at = "start")
        val g1 = sent(first)
        flow.answered(first, g1)
        state = flow.applied(first, plan("deps[0]"), state).state
        flow.documentChanged()
        val second = op("addElement", "deps", at = "start")
        assertEquals(EditFlow.Next.Deferred, send(second))
        assertSame(draft, flow.fields.find("deps[0]"))
        val resend = arrive(model(node("deps", children = listOf(node("deps[0]", NodeKind.ELEMENT, value = "\"\""), node("deps[1]", NodeKind.ELEMENT, value = "1")))))
        assertSame(draft, flow.fields.find("deps[1]"))
        assertEquals(listOf(second), resend)
        val g2 = sent(second)
        flow.answered(second, g2)
        state = flow.applied(second, plan("deps[0]"), state).state
        arrive(model(node("deps", children = listOf(node("deps[0]", NodeKind.ELEMENT, value = "\"\""), node("deps[1]", NodeKind.ELEMENT, value = "\"\""), node("deps[2]", NodeKind.ELEMENT, value = "1")))))
        assertSame(draft, flow.fields.find("deps[2]"))
        assertNull(flow.fields.find("deps[0]"))
    }

    @Test
    fun `a refusal cleared by the field, then a new send and a refusal again, keeps one refusal per node`() {
        arrive(model(node("port", value = "8")))
        val a = op("set", "port", literal = "99")
        val ga = sent(a)
        flow.answered(a, ga)
        state = flow.refused(a, "one", state)
        state = flow.refusalCleared("port", state)
        assertTrue(state.refusals.isEmpty())
        state = flow.refusalCleared("port", state)
        val b = op("set", "port", literal = "100")
        val gb = sent(b)
        flow.answered(b, gb)
        state = flow.refused(b, "two", state)
        assertEquals(mapOf("port" to "two"), state.refusals)
    }

    @Test
    fun `an element added selects and reveals it once, a value's edit reveals nothing`() {
        arrive(model(node("deps", children = emptyList())))
        val add = op("addElement", "deps")
        val ga = sent(add)
        flow.answered(add, ga)
        val applied = flow.applied(add, plan("deps[0]"), state)
        state = applied.state
        assertEquals("deps[0]", applied.select)
        assertEquals("deps[0]", state.reveal?.id)
        assertEquals("deps[0]", state.focusValueOf)
        val serial = state.reveal!!.serial
        val set = op("set", "deps[0]", literal = "\"v\"")
        val gs = sent(set)
        flow.answered(set, gs)
        val again = flow.applied(set, plan(null), state)
        state = again.state
        assertNull(again.select)
        assertEquals(serial, state.reveal!!.serial)
        assertNull(state.focusValueOf)
    }
}
