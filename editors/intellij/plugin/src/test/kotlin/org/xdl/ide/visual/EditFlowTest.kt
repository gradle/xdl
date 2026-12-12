package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
 * [EditFlow] as a user drives it, with operations sent, answered, applied, refused, deferred and cancelled, and the
 * drafts of the fields beside them (`docs/specs/visual-editor-ux.md` §4). [EditFlowInterleavingTest] walks other
 * interleavings of these events.
 */
class EditFlowTest {

    private val flow = EditFlow()
    private var state = VisualState(textSha = "t0")

    private fun op(kind: String, node: String, literal: String? = null, key: String? = null, index: Int? = null) =
        EditPlanClient.Op(kind, node, literal = literal, key = key, index = index)

    private fun plan(select: String?, sha: String = "t0") = EditPlanClient.Plan(sha, "label", emptyList(), select)

    private fun node(id: String, kind: NodeKind = NodeKind.PROPERTY, value: String? = null, children: List<Node> = emptyList()) =
        Node(id = id, kind = kind, name = id.substringAfterLast('.'), state = NodeState.SET_HERE, type = TypeInfo("String", Control.Text(false)), value = value, children = children)

    private fun model(vararg nodes: Node, sha: String = "t1") = EditorModel(ModelState.CURRENT, node("", NodeKind.ROOT, children = nodes.toList()), textSha = sha)

    /**
     * The operations to resend when [model] arrives and is current, taken with [EditFlow.takeResend] as
     * [XdlVisualEditor] takes them in a later event. Stores the new state in [state].
     */
    private fun arrive(model: EditorModel): List<EditPlanClient.Op> {
        val arrival = flow.modelArrived(model, state, current = true, gaveUp = false)
        state = arrival.state
        return flow.takeResend().also { assertEquals(arrival.resend, it) }
    }

    private fun send(op: EditPlanClient.Op): EditFlow.Next {
        val (next, decision) = flow.sending(op, state)
        state = next
        return decision
    }

    @Test
    fun `a removal's next item takes the row focus once the model that has the change arrives`() {
        // See `EditFollow.focusesResultRow` for when the focus moves.
        arrive(model(node("env", children = listOf(node("env[\"A\"]", NodeKind.ENTRY), node("env[\"B\"]", NodeKind.ENTRY)))))
        val remove = op("removeElement", "env[\"A\"]")
        val decision = send(remove) as EditFlow.Next.Send
        flow.answered(remove, decision.generation)
        val applied = flow.applied(remove, plan("env[\"B\"]"), state)
        state = applied.state
        assertNull(state.focusRowOf)
        arrive(model(node("env", children = listOf(node("env[\"B\"]", NodeKind.ENTRY))), sha = "t1"))
        assertEquals("env[\"B\"]", state.focusRowOf)
        state = state.focusTaken("env[\"B\"]")
        assertNull(state.focusRowOf)
        arrive(model(node("env", children = listOf(node("env[\"B\"]", NodeKind.ENTRY))), sha = "t2"))
        assertNull(state.focusRowOf)
    }

    @Test
    fun `a value's edit asks for no row focus, and a reset row keeps the one it has`() {
        arrive(model(node("port", value = "8")))
        val reset = op("reset", "port")
        val decision = send(reset) as EditFlow.Next.Send
        flow.answered(reset, decision.generation)
        state = flow.applied(reset, plan("port"), state).state
        arrive(model(node("port", value = "8"), sha = "t1"))
        assertNull(state.focusRowOf)
        assertFalse(EditFollow.focusesResultRow("reset"))
        assertTrue(listOf("removeElement", "removeOp", "removeRule", "removePreset").all(EditFollow::focusesResultRow))
    }

    @Test
    fun `a set shows its literal until the model has it, then the model's value`() {
        arrive(model(node("port", value = "8")))
        val set = op("set", "port", literal = "9")
        val decision = send(set)
        assertTrue(decision is EditFlow.Next.Send)
        assertEquals("9", state.pending["port"])
        assertTrue(flow.answered(set, (decision as EditFlow.Next.Send).generation))
        state = flow.applied(set, plan(null), state).state
        assertEquals("9", state.pending["port"])
        arrive(model(node("port", value = "9")))
        assertNull(state.pending["port"])
    }

    @Test
    fun `a refusal while the sent value shows leaves the field refused, and the next send clears it`() {
        arrive(model(node("port", value = "8")))
        val draft = flow.fields.record("port", "8")
        draft.phase = FieldPhase.SENT
        val set = op("set", "port", literal = "99")
        val gen = (send(set) as EditFlow.Next.Send).generation
        // The sent value shows through `VisualState.pending` before the server answers.
        assertEquals("99", state.pending["port"])
        flow.answered(set, gen)
        state = flow.refused(set, "out of range", state)
        assertEquals(FieldPhase.REFUSED, draft.phase)
        assertEquals("out of range", state.refusals["port"])
        assertNull(state.pending["port"])
        send(op("set", "port", literal = "10"))
        assertNull(state.refusals["port"])
    }

    @Test
    fun `an operation while the model is behind is deferred and sent once it catches up, under its node's new id`() {
        arrive(model(node("presets[\"ja\"]", NodeKind.RULE)))
        val rename = op("renameKey", "presets[\"ja\"]", key = "\"jav\"")
        val gen = (send(rename) as EditFlow.Next.Send).generation
        flow.answered(rename, gen)
        state = flow.applied(rename, plan("presets[\"jav\"]"), state).state
        // The rename typed in the next pause, before the model shows the first rename.
        flow.documentChanged()
        val renameAgain = op("renameKey", "presets[\"ja\"]", key = "\"java\"")
        assertEquals(EditFlow.Next.Deferred, send(renameAgain))
        assertTrue(flow.hasPending())
        val resend = arrive(model(node("presets[\"jav\"]", NodeKind.RULE)))
        assertEquals(listOf(renameAgain.copy(node = "presets[\"jav\"]")), resend)
        assertFalse(flow.hasPending())
    }

    @Test
    fun `a value typed into a new entry's field as the entry lands carries on in the written node's field`() {
        arrive(model(node("env", children = emptyList())))
        val typed = flow.fields.record("env#new#value", "")
        typed.text.edit { replace(0, length, "v") }
        typed.phase = FieldPhase.TYPING
        val add = op("addEntry", "env", key = "\"k\"")
        val gen = (send(add) as EditFlow.Next.Send).generation
        flow.answered(add, gen)
        val applied = flow.applied(add, plan("env[\"k\"]"), state)
        state = applied.state
        assertEquals("env[\"k\"]", applied.select)
        assertEquals("env[\"k\"]", state.focusValueOf)
        // See `EditFlow` for when the drafts follow an applied edit.
        assertSame(typed, flow.fields.find("env#new#value"))
        arrive(model(node("env", children = listOf(node("env[\"k\"]", NodeKind.ENTRY, value = "\"\"")))))
        assertSame(typed, flow.fields.find("env[\"k\"]"))
        assertNull(flow.fields.find("env#new#value"))
        // See `FieldState.accepted`.
        assertEquals(FieldPhase.TYPING, typed.phase)
        assertEquals("v", typed.text.text.toString())
    }

    @Test
    fun `a preset written as it is named keeps the focus in its key field, its name draft carried over and accepted`() {
        arrive(model(node("presets")))
        val name = flow.fields.record("presets#new#key", "")
        name.text.edit { replace(0, length, "ja") }
        name.phase = FieldPhase.SENT
        val add = op("addPreset", "presets", key = "ja")
        val gen = (send(add) as EditFlow.Next.Send).generation
        flow.answered(add, gen)
        state = flow.applied(add, plan("presets[\"ja\"]"), state).state
        assertEquals("presets[\"ja\"]", state.focusKeyOf)
        arrive(model(node("presets", children = listOf(node("presets[\"ja\"]", NodeKind.RULE)))))
        assertSame(name, flow.fields.find("presets[\"ja\"]#key"))
        assertEquals(FieldPhase.IDLE, name.phase)
    }

    @Test
    fun `an undo cancels what is out, its plan dropped when it comes back, its literal no longer shown`() {
        arrive(model(node("port", value = "8")))
        val set = op("set", "port", literal = "9")
        val gen = (send(set) as EditFlow.Next.Send).generation
        flow.documentChanged()
        val deferredSet = op("set", "debug", literal = "true")
        send(deferredSet)
        assertTrue(flow.hasPending())
        state = flow.cancelPending(state)
        assertFalse(flow.hasPending())
        assertTrue(state.pending.isEmpty())
        // The plan of `set`, answered after the undo.
        assertFalse(flow.answered(set, gen))
        assertEquals(emptyList<EditPlanClient.Op>(), arrive(model(node("port", value = "8"))))
    }

    @Test
    fun `a stale plan is deferred and resent once the model catches up`() {
        arrive(model(node("port", value = "8")))
        val set = op("set", "port", literal = "9")
        val gen = (send(set) as EditFlow.Next.Send).generation
        flow.answered(set, gen)
        flow.stale(set)
        assertFalse(flow.current)
        assertEquals(listOf(set), arrive(model(node("port", value = "8"))))
        assertTrue(flow.current)
    }

    @Test
    fun `a model for an older text keeps the sent values, and giving up on it drops what waited`() {
        arrive(model(node("port", value = "8")))
        val set = op("set", "port", literal = "9")
        val gen = (send(set) as EditFlow.Next.Send).generation
        flow.answered(set, gen)
        state = flow.applied(set, plan(null), state).state
        val behind = flow.modelArrived(model(node("port", value = "8"), sha = "old"), state, current = false, gaveUp = false)
        assertEquals("9", behind.state.pending["port"])
        flow.documentChanged()
        send(op("set", "debug", literal = "true"))
        assertTrue(flow.hasPending())
        val givenUp = flow.modelArrived(model(node("port", value = "8"), sha = "old"), behind.state, current = false, gaveUp = true)
        assertTrue(givenUp.state.pending.isEmpty())
        assertFalse(flow.hasPending())
    }

    @Test
    fun `elements added before a typed one shift its draft with the model, and the deferred edits with it`() {
        arrive(model(node("deps", children = listOf(node("deps[0]", NodeKind.ELEMENT), node("deps[1]", NodeKind.ELEMENT)))))
        val typed = flow.fields.record("deps[1]", "")
        typed.phase = FieldPhase.TYPING
        val add = op("addElement", "deps", index = 0)
        val gen = (send(add) as EditFlow.Next.Send).generation
        flow.answered(add, gen)
        state = flow.applied(add, plan("deps[1]"), state).state
        flow.documentChanged()
        // The commit of the typed element comes before the model, and names the element by its old index.
        val set = op("set", "deps[1]", literal = "\"x\"")
        send(set)
        val resend = arrive(model(node("deps", children = listOf(node("deps[0]", NodeKind.ELEMENT), node("deps[1]", NodeKind.ELEMENT), node("deps[2]", NodeKind.ELEMENT)))))
        assertSame(typed, flow.fields.find("deps[2]"))
        assertEquals(listOf(set.copy(node = "deps[2]")), resend)
    }

    @Test
    fun `a refusal cleared by the field goes from the row, one left by another node stays`() {
        arrive(model(node("port"), node("debug")))
        state = flow.refused(op("set", "port", literal = "99"), "no", state)
        state = flow.refused(op("set", "debug", literal = "x"), "no", state)
        state = flow.refusalCleared("port", state)
        assertNull(state.refusals["port"])
        assertNotNull(state.refusals["debug"])
    }
}
