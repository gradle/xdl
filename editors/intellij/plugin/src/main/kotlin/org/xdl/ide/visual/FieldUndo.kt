package org.xdl.ide.visual

/**
 * What Undo and Redo do in the Visual editor, typing in a field included. The history of the file is the
 * platform's. The uncommitted typing of a field, and the edits sent but not yet in the file, come before it:
 *
 * - Undo with uncommitted typing, or with an edit not yet applied, cancels them. The field shows the value of
 *   the file again, and the file is not changed. A second Undo undoes the last step of the file.
 * - Redo right after that puts the cancelled typing back in the field, where it commits as typing does.
 *   Otherwise Redo redoes the last undone step of the file. With typing pending, Redo does nothing, as typing
 *   ends the redo chain in a text editor.
 *
 * Deliberate: the text undo of the field, which Compose keeps for each field, is not used. It also records each
 * value that the file put into the field. Undoing it could then put back a value that an undo had just removed.
 */
internal object FieldUndo {

    /** The step that Undo or Redo takes. */
    enum class Step {
        /** The step that drops the field's uncommitted typing and the edits not yet applied. */
        CANCEL_PENDING,
        /** The step that puts back the typing that the last Undo dropped. */
        RESTORE_TYPING,
        /** The platform's undo or redo of the file. */
        FILE,
        /** No step, since there is nothing to undo or redo. */
        NOTHING,
    }

    /**
     * The step of Undo. [typing] is whether the focused field holds uncommitted text. [pending] is whether edits
     * sent to the server, or waiting for the model, are not yet in the file.
     */
    fun undo(typing: Boolean, pending: Boolean, fileUndoAvailable: Boolean): Step = when {
        typing || pending -> Step.CANCEL_PENDING
        fileUndoAvailable -> Step.FILE
        else -> Step.NOTHING
    }

    /**
     * The step of Redo, with [typing] and [pending] as for [undo]. [restorable] is whether the focused field still
     * has the typing that the last Undo dropped, and that typing differs from its text.
     */
    fun redo(typing: Boolean, pending: Boolean, restorable: Boolean, fileRedoAvailable: Boolean): Step = when {
        typing || pending -> Step.NOTHING
        restorable -> Step.RESTORE_TYPING
        fileRedoAvailable -> Step.FILE
        else -> Step.NOTHING
    }
}

/** A text field of the Visual editor, as Undo, Redo and the completion shortcut use it while it has the focus. */
internal interface FieldHandle {
    /** Whether it holds typing not yet committed. */
    val typing: Boolean
    /** Whether the typing the last [discard] dropped can be put back. */
    val restorable: Boolean
    /** Drops the typing, and stops its pause from committing it. The field then shows the file's value. */
    fun discard()
    /** Puts back what [discard] dropped, which then commits as typing does. */
    fun restore()
    /**
     * Makes the field show the value of the file as it arrives, before a file undo or redo, also while it has the
     * focus.
     */
    fun followFile()
    /**
     * Shows the suggestions of the field for its current text, on the completion shortcut (the platform's Code
     * Completion action, Ctrl+Space by default). A field without suggestions does nothing.
     */
    fun complete()
}

/** The field that has the focus in one Visual editor, if any. It is used only on the EDT. */
internal class FocusedField {
    var current: FieldHandle? = null
}
