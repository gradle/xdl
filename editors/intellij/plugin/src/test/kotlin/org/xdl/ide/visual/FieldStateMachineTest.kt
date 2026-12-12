package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xdl.editor.presentation.FieldPhase
import xdl.editor.presentation.FieldPhase.IDLE
import xdl.editor.presentation.FieldPhase.REFUSED
import xdl.editor.presentation.FieldPhase.SENT
import xdl.editor.presentation.FieldPhase.TYPING
import xdl.editor.presentation.FieldState
import kotlin.random.Random

/**
 * [FieldState] as a state machine, under the events of a field (`docs/specs/visual-editor-ux.md` §4). Two tests run
 * random sequences of them, with [check] after each step.
 */
class FieldStateMachineTest {

    /** A field as `CommitField` in `NodeEditor.kt` drives it, with the facts that [check] reads. */
    private class Field(initial: String) {
        var text = initial
        var committed = initial
        var file = initial
        var phase = IDLE
        var refusalShown = false
        /** Whether a sent edit has no answer from the server yet. */
        var outstanding = false
        var sends = 0
        val log = ArrayList<String>()

        fun type(typed: String) {
            log += "type($typed)"
            text = typed
            phase = FieldState.typed(phase, text, committed)
        }

        fun commit() { log += "commit"; apply(FieldState.commit(phase, text, committed, file)) }
        fun leave() { log += "leave"; apply(FieldState.leave(phase, text, committed, file)) }
        fun followFile() { log += "followFile"; apply(FieldState.followFile()); outstanding = false }

        fun fileValue(value: String) {
            log += "file($value)"
            file = value
            if (FieldState.takesFileValue(phase)) { text = value; committed = value }
        }

        /** Records that the server applied the edit. The file then holds the committed text, as the next model does. */
        fun accepted() { log += "accepted"; phase = FieldState.accepted(phase); outstanding = false; file = committed }
        fun refused() { log += "refused"; phase = FieldState.refused(phase); refusalShown = true; outstanding = false }

        private fun apply(o: FieldState.Outcome) {
            phase = o.phase
            if (o.send) { committed = text; sends++; outstanding = true }
            if (o.sync) { text = file; committed = file }
            if (o.clearRefusal) refusalShown = false
        }
    }

    private fun check(f: Field) {
        val where = f.log.joinToString(" → ")
        if (f.phase == IDLE) {
            assertEquals("idle shows the file: $where", f.file, f.text)
            assertEquals("idle committed the file: $where", f.file, f.committed)
        }
        if (f.phase != TYPING) assertEquals("not typing: text is committed: $where", f.committed, f.text)
        if (f.phase == SENT) assertTrue("sent is outstanding: $where", f.outstanding)
        if (f.phase == REFUSED) assertTrue("refused shows its refusal: $where", f.refusalShown)
        if (f.phase == SENT) assertFalse("a sent field shows no refusal: $where", f.refusalShown)
        // `IDLE` is not checked for a refusal. A refusal of an edit that the user typed over with the value in the file
        // reaches an `IDLE` field. It stays at the row until the user leaves the field or the next operation on the
        // node is sent. An undo or a redo that makes the field follow the file clears it too.
    }

    @Test
    fun `random sequences keep the invariants`() {
        val values = listOf("1", "2", "3")
        for (seed in 1..400) {
            val rnd = Random(seed)
            val f = Field("1")
            repeat(40) {
                when (rnd.nextInt(8)) {
                    0, 1 -> f.type(values.random(rnd))
                    2 -> f.commit()
                    3 -> f.leave()
                    4 -> f.fileValue(values.random(rnd))
                    5 -> if (f.outstanding) f.accepted()
                    6 -> if (f.outstanding) f.refused()
                    7 -> if (rnd.nextInt(4) == 0) f.followFile()
                }
                check(f)
            }
        }
    }

    @Test
    fun `a refusal typed over, typed back and left goes with the field's text`() {
        // A typing field whose text is the refused text again, then left (`docs/specs/visual-editor-ux.md` §4).
        val f = Field("1")
        f.type("2")
        f.commit()
        f.refused()
        f.type("3")
        f.type("2")
        assertEquals(TYPING, f.phase)
        assertTrue(f.refusalShown)
        f.leave()
        assertEquals(IDLE, f.phase)
        assertEquals("1", f.text)
        assertFalse(f.refusalShown)
    }

    @Test
    fun `leaving a field whose edit has been answered never leaves a refusal at the row`() {
        for (seed in 1..300) {
            val rnd = Random(seed)
            val f = Field("1")
            repeat(rnd.nextInt(1, 25)) {
                when (rnd.nextInt(6)) {
                    0, 1 -> f.type(listOf("1", "2", "3").random(rnd))
                    2 -> f.commit()
                    3 -> f.leave()
                    4 -> f.fileValue(listOf("1", "2").random(rnd))
                    5 -> if (f.outstanding) (if (rnd.nextBoolean()) f.accepted() else f.refused())
                }
            }
            if (f.outstanding) f.refused()
            if (f.phase == SENT) f.accepted()
            f.leave()
            if (f.phase == SENT) { f.refused(); f.leave() }
            assertEquals("left on the file: ${f.log}", IDLE, f.phase)
            assertFalse("no refusal after leaving: ${f.log}", f.refusalShown)
        }
    }

    @Test
    fun `a commit sends at most once per new text, and never the file's own value`() {
        for (seed in 1..200) {
            val rnd = Random(seed)
            val f = Field("a")
            repeat(30) {
                val before = f.sends
                val textBefore = f.text
                when (rnd.nextInt(5)) {
                    0, 1 -> f.type(listOf("a", "b", "c").random(rnd))
                    2 -> f.commit()
                    3 -> f.leave()
                    4 -> if (f.outstanding) (if (rnd.nextBoolean()) f.accepted() else f.refused())
                }
                if (f.sends > before) {
                    assertEquals("one send per step", before + 1, f.sends)
                    assertTrue("the file's value is never sent: ${f.log}", textBefore != f.file || f.phase == SENT && textBefore != f.committed)
                }
                // The first of two more commits can send the text typed.
                f.commit()
                val sends = f.sends
                f.commit()
                assertEquals("a second commit of the same text sends nothing: ${f.log}", sends, f.sends)
                check(f)
            }
        }
    }

    @Test
    fun `every phase reaches idle on the file's value by leaving, after the server has answered`() {
        for (seed in 1..200) {
            val rnd = Random(seed)
            val f = Field("x")
            repeat(rnd.nextInt(1, 20)) {
                when (rnd.nextInt(5)) {
                    0, 1 -> f.type(listOf("x", "y", "z").random(rnd))
                    2 -> f.commit()
                    3 -> f.fileValue(listOf("x", "y").random(rnd))
                    4 -> if (f.outstanding) (if (rnd.nextBoolean()) f.accepted() else f.refused())
                }
            }
            if (f.outstanding) f.accepted()
            // See `FieldState.leave` for the send of a field left with new text.
            f.leave()
            if (f.phase == SENT) { f.accepted(); f.fileValue(f.committed); f.leave() }
            assertEquals("idle after leaving: ${f.log}", IDLE, f.phase)
            assertEquals(f.file, f.text)
            assertFalse("no refusal shown once left: ${f.log}", f.refusalShown)
        }
    }
}
