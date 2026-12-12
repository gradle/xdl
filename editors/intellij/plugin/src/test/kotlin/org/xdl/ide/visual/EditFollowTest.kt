package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the Visual editor selects and where it puts the caret after an edit, by the rules of [EditFollow]
 * (`docs/specs/visual-editor-ux.md` §3a).
 */
class EditFollowTest {

    @Test
    fun `a value's edit leaves the selection where the user is`() {
        // TODO: Take `removeRule` out of this list, and assert that `EditFollow.focusesResultRow` is false for each
        // operation left. Today the test asserts only `selectsResult`, and the selection moves after a `removeRule`.
        for (op in listOf("set", "renameKey", "switchBranch", "setHead", "applyPreset", "clearPreset", "activate", "removeRule")) {
            assertFalse(op, EditFollow.selectsResult(op))
        }
    }

    @Test
    fun `an item that appears or moves is selected`() {
        for (op in listOf("addElement", "addEntry", "addPreset", "addRule", "moveElement", "moveRule", "addOp", "moveOp")) {
            assertTrue(op, EditFollow.selectsResult(op))
        }
    }

    @Test
    fun `the caret goes to the first text an edit wrote`() {
        // See `EditFollow.caretAfter` for where the caret goes in each case.
        //
        // One insertion.
        assertEquals(12, EditFollow.caretAfter(listOf(PlannedEdits.Edit(12, 12, "port 8080\n"))))
        // A property on its own line, inserted at the end of the line before it as a newline and its indent.
        assertEquals(15, EditFollow.caretAfter(listOf(PlannedEdits.Edit(12, 12, "\n  port 8080"))))
        // An edit that writes only whitespace, and a later edit that writes text.
        assertEquals(21, EditFollow.caretAfter(listOf(PlannedEdits.Edit(12, 12, "\n"), PlannedEdits.Edit(20, 20, "x"))))
        // A replacement, listed after an insertion later in the text.
        assertEquals(4, EditFollow.caretAfter(listOf(PlannedEdits.Edit(30, 30, "x"), PlannedEdits.Edit(4, 9, "name"))))
        // A deletion before the written text.
        assertEquals(15, EditFollow.caretAfter(listOf(PlannedEdits.Edit(5, 10, ""), PlannedEdits.Edit(20, 20, "y 1"))))
        // Only deletions.
        assertEquals(5, EditFollow.caretAfter(listOf(PlannedEdits.Edit(5, 10, ""), PlannedEdits.Edit(20, 22, ""))))
        assertNull(EditFollow.caretAfter(emptyList()))
    }

    @Test
    fun `the caret an applied edit shifts does not select a row`() {
        assertFalse(EditFollow.rowFollowsCaret(sideBySide = true, editMovedIt = true))
        assertTrue(EditFollow.rowFollowsCaret(sideBySide = true, editMovedIt = false))
        assertFalse(EditFollow.rowFollowsCaret(sideBySide = false, editMovedIt = false))
    }
}
