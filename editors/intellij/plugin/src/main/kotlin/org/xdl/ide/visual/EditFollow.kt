package org.xdl.ide.visual

/**
 * What the Visual editor follows after an edit, and what it leaves where the user put it
 * (`docs/specs/visual-editor-ux.md` §2, §3a and §4). The editor follows only what the user cannot see without its
 * help, since the user may already be elsewhere when an edit is applied. A value commits when its field loses the
 * focus, and the edit reaches the file a moment later.
 */
internal object EditFollow {

    /** The operations whose result the tree selects and brings into view, an item that appears or moves. */
    private val FOLLOWED = setOf("addElement", "addEntry", "addPreset", "addRule", "moveElement", "moveRule", "addOp", "moveOp")

    /**
     * Whether the tree selects the node that an applied [op] names. It does not after the edit of a value, since
     * the user may have left that value.
     */
    fun selectsResult(op: String): Boolean = op in FOLLOWED

    /** The operations that take an item out of its container. */
    private val REMOVES = setOf("removeElement", "removeOp", "removeRule", "removePreset")

    /**
     * Whether, after an applied [op], the row that the plan names takes the selection and the focus when the
     * model with the change arrives. The row is the next item after a removed item, or its container when
     * there is no next item (the `select` of the planner). The keys then go on from that row.
     *
     * Deliberate: the row is not focused at once. In the model shown until then, a keyed next item is still
     * at its old position.
     */
    fun focusesResultRow(op: String): Boolean = op in REMOVES

    /**
     * Whether the tree selects the row at the text caret as the caret moves. [editMovedIt] is whether an applied edit
     * or the tree moved the caret, and not the user.
     */
    fun rowFollowsCaret(sideBySide: Boolean, editMovedIt: Boolean): Boolean = sideBySide && !editMovedIt

    /**
     * The offset of the text caret after [edits], which are ranged against the text before them, or null for no
     * edits. The offset is in the text after the edits.
     *
     * The caret goes to the first non-blank character of the first text that the plan writes. The user then sees what
     * the Visual editor put in the file. A plan that only deletes leaves the caret where the deletion was.
     * The edits before the followed one shift the offset by what they write, less what they remove.
     *
     * Deliberate: the caret does not go to the start of the written text. The planner adds a property on a line of its
     * own as a newline and an indent at the end of the line before it. That start is one line above the property.
     */
    fun caretAfter(edits: List<PlannedEdits.Edit>): Int? {
        val ordered = edits.sortedBy { it.start }
        val followed = ordered.firstOrNull { it.newText.isNotBlank() } ?: ordered.firstOrNull() ?: return null
        val shift = ordered.takeWhile { it !== followed }.sumOf { it.newText.length - (it.end - it.start) }
        return followed.start + shift + followed.newText.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
    }
}
