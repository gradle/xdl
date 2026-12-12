package org.xdl.ide.visual

import org.junit.Assert.assertEquals
import org.junit.Test
import org.xdl.ide.visual.FieldUndo.Step

/** What undo and redo do in a field, by what the field and the file have pending ([FieldUndo]). */
class FieldUndoTest {

    @Test
    fun `undo with typing not yet committed cancels it, not the file's last step`() {
        assertEquals(Step.CANCEL_PENDING, FieldUndo.undo(typing = true, pending = false, fileUndoAvailable = true))
        assertEquals(Step.CANCEL_PENDING, FieldUndo.undo(typing = true, pending = false, fileUndoAvailable = false))
    }

    @Test
    fun `undo with an edit sent but not yet applied cancels it, so its plan cannot redo the undo`() {
        assertEquals(Step.CANCEL_PENDING, FieldUndo.undo(typing = false, pending = true, fileUndoAvailable = true))
    }

    @Test
    fun `undo with nothing pending undoes the file, even in a field without text history`() {
        assertEquals(Step.FILE, FieldUndo.undo(typing = false, pending = false, fileUndoAvailable = true))
        assertEquals(Step.NOTHING, FieldUndo.undo(typing = false, pending = false, fileUndoAvailable = false))
    }

    @Test
    fun `redo puts back the typing undo dropped before redoing the file`() {
        assertEquals(Step.RESTORE_TYPING, FieldUndo.redo(typing = false, pending = false, restorable = true, fileRedoAvailable = true))
        assertEquals(Step.FILE, FieldUndo.redo(typing = false, pending = false, restorable = false, fileRedoAvailable = true))
        assertEquals(Step.NOTHING, FieldUndo.redo(typing = false, pending = false, restorable = false, fileRedoAvailable = false))
    }

    @Test
    fun `redo does nothing while typing or an edit is pending`() {
        assertEquals(Step.NOTHING, FieldUndo.redo(typing = true, pending = false, restorable = true, fileRedoAvailable = true))
        assertEquals(Step.NOTHING, FieldUndo.redo(typing = false, pending = true, restorable = true, fileRedoAvailable = true))
    }
}
