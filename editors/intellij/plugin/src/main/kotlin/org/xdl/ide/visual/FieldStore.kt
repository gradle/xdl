package org.xdl.ide.visual

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import xdl.editor.presentation.FieldKeys
import xdl.editor.presentation.FieldPhase
import xdl.editor.presentation.FieldState

/**
 * The drafts of the text fields of the Visual editor, by node id. A draft follows its node through the operations
 * of the editor ([FieldKeys]), and [FieldState] has the transitions of its phase.
 *
 * Deliberate: the editor holds the drafts, and not the composables of the rows. A row then keeps its draft when it
 * leaves the composition, such as:
 *
 * - a row scrolled away;
 * - a row rebuilt for a new model;
 * - the row of a new item, which the row of the written node replaces.
 */
internal class FieldStore {

    /** One draft: its text, the text last committed, and its [FieldPhase]. */
    internal class Record(initial: String) {
        val text = TextFieldState(initial)
        var committed by mutableStateOf(initial)
        var phase by mutableStateOf(FieldPhase.IDLE)
    }

    // A row reads its draft from this snapshot-state map on each composition. A draft moved to another id
    // (`follow`) then leaves the row it was in, and shows in the row of its new id.
    private val records = mutableStateMapOf<String, Record>()

    /** The draft of [id]'s field, started on [initial] when the field has none. */
    fun record(id: String, initial: String): Record = records[id] ?: Record(initial).also { records[id] = it }

    /** The draft of [id]'s field, if it has one. */
    fun find(id: String): Record? = records[id]

    /** Moves the draft of [id] to its phase after the server applied its edit ([FieldState.accepted]). */
    fun accepted(id: String) {
        records[id]?.let { it.phase = FieldState.accepted(it.phase) }
    }

    /** Moves the draft of [id] to its phase after the server refused its edit ([FieldState.refused]). */
    fun refused(id: String) {
        records[id]?.let { it.phase = FieldState.refused(it.phase) }
    }

    /**
     * Moves the sent drafts of [ids] back to idle after an undo cancelled their edits. Their fields then follow the
     * file.
     */
    fun cancelled(ids: Collection<String>) {
        for (id in ids) records[id]?.let { if (it.phase == FieldPhase.SENT) it.phase = FieldPhase.IDLE }
    }

    /** Moves the drafts to the ids that their nodes have after [op] was applied with the [select] of its plan. */
    fun follow(op: EditPlanClient.Op, select: String?) {
        val moved = records.entries.mapNotNull { (id, record) ->
            val to = FieldKeys.translate(op, select, id)
            if (to == id) null else Triple(id, to, record)
        }
        if (moved.isEmpty()) return
        for ((id, _, _) in moved) records.remove(id)
        for ((_, to, record) in moved) if (to != null) records[to] = record
    }

    /**
     * Drops the idle drafts of the nodes that are not [live]. A draft in another phase holds text of the user, and
     * stays.
     */
    fun prune(live: (String) -> Boolean) {
        records.entries.removeIf { (id, record) -> record.phase == FieldPhase.IDLE && !live(id) }
    }
}

/** The editor's [FieldStore], for its fields. */
internal val LocalFieldStore = staticCompositionLocalOf { FieldStore() }
