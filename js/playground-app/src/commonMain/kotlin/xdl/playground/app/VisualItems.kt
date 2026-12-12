package xdl.playground.app

import xdl.editor.model.Control
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpKind
import xdl.editor.model.Node
import xdl.editor.model.NodeState
import xdl.editor.presentation.FieldKeys
import xdl.editor.presentation.FieldPhase
import xdl.editor.presentation.FieldState
import xdl.editor.presentation.ModelRows
import xdl.editor.presentation.NodeEdits

// The state of the Visual pane between its edits:
//
// - the new item that waits on a row of its own (`docs/specs/visual-editor-ux.md` §6);
// - the drafts of the fields (§4);
// - the focus after an edit.
//
// `VisualPane` holds this state and draws it.

/**
 * A new entry of the map [container], typed on a row of its own before anything is written. It is complete with its key
 * and, for a union value, its branch. A scalar value with none entered starts as the planner's starting value. With a
 * [head], it is a preset of a presets slot, and its key is the name of the preset.
 */
data class NewEntry(
    val container: String,
    /** The literal of the key entered so far. */
    val key: String? = null,
    /** The text typed for [key]. */
    val keyText: String? = null,
    /** The literal of the value entered so far. */
    val value: String? = null,
    /** The text typed for [value]. */
    val valueText: String? = null,
    /** The branch of a union value. */
    val branch: String? = null,
    /** The head of the preset, picked before its name. */
    val head: String? = null,
    /** Whether the entry is sent. The row then shows what was entered until the entry replaces it. */
    val sent: Boolean = false,
    /** The count of live entries of the map that holds the sent entry ([NewEntries.settle]). */
    val expected: Int = 0,
) {
    /** The id of the row of the entry, which is not the id of a node. */
    val rowId: String get() = "$container#new"
}

/**
 * The only [NewEntry] of the pane. It stays, partly entered or not, until one of these:
 *
 * - it is complete, sent ([enter]) and held by its map ([settle]);
 * - it is discarded, by Escape or by its Discard button ([close]);
 * - an edit elsewhere rewrites or removes its map ([edited], [settle]);
 * - another entry starts in its place ([start]).
 *
 * A refused entry is the user's again, with what they entered ([refused]). A field left empty, or
 * the focus leaving the row, keeps the entry.
 */
class NewEntries {
    var current: NewEntry? = null
        private set

    fun start(container: String, head: String? = null) {
        current = NewEntry(container, head = head)
    }

    fun close() {
        current = null
    }

    /**
     * Gives the sent entry back to the user after the planner refused it, with what was entered. A refusal that reaches
     * an entry not sent, such as one left at the container by an earlier attempt, changes nothing
     * (`docs/specs/visual-editor-ux.md` §4).
     */
    fun refused() {
        current = current?.let { if (it.sent) it.copy(sent = false) else it }
    }

    /**
     * Drops the pending entry when [op], sent from elsewhere in the tree, edits its container or anything above it.
     * Examples are a reset, a removal or an applied preset. The container is then rewritten or gone. An `add`, which
     * writes the container empty for the entry, and an `own` keep the entry. So does any op while the entry is sent.
     */
    fun edited(op: EditOp) {
        val item = current?.takeIf { !it.sent } ?: return
        if (op.kind == EditOpKind.ADD || op.kind == EditOpKind.OWN) return
        if (op.node == item.container || FieldKeys.under(item.container, op.node)) current = null
    }

    /**
     * The op that writes the entry when [change] completes it, or null while it is not complete. Applies [change], what
     * a part of the row entered, to the entry, with the parts in any order. [valueControl] is the value control of the
     * map, whose kind says whether the entry takes a branch. [liveEntries] is the count of live entries of the map.
     */
    fun enter(valueControl: Control, liveEntries: Int, change: (NewEntry) -> NewEntry): EditOp? {
        val item = current?.takeIf { !it.sent }?.let(change) ?: return null
        val complete = item.key != null && (item.head != null || valueControl !is Control.Union || item.branch != null)
        if (!complete) {
            current = item
            return null
        }
        current = item.copy(sent = true, expected = liveEntries + 1)
        return if (item.head != null) EditOp(EditOpKind.ADD_PRESET, item.container, key = item.key, head = item.head)
        else EditOp(EditOpKind.ADD_ENTRY, item.container, literal = item.value, key = item.key, branch = item.branch)
    }

    /**
     * Drops a sent entry when the map holds it, that is, when [liveEntries] reaches [NewEntry.expected]. Also drops any
     * entry whose map is gone ([liveEntries] null). The pane calls it in the frame that draws the written entry, so
     * that the tree has a row for the entry in every frame.
     */
    fun settle(liveEntries: Int?) {
        val item = current ?: return
        if (liveEntries == null || (item.sent && liveEntries >= item.expected)) current = null
    }
}

/** Where the row of a [NewEntry] stands among the rows of the tree, and what it counts. */
object NewEntryRows {

    /** The count of live entries of the map [container], or null when [root] has no node [container]. */
    fun liveEntries(root: Node, container: String): Int? =
        ModelRows.find(root, container)?.children?.count { it.state != NodeState.REMOVED }

    /**
     * The index in [rows] where the row of the new entry goes. That is after the entries of the map
     * and before its add row, or directly under the row of an empty map. Null when the map is not
     * shown.
     */
    fun position(rows: List<ModelRows.Row>, container: String): Int? {
        val at = rows.indexOfFirst { !it.addSlot && it.node.id == container }
        if (at < 0) return null
        val depth = rows[at].depth
        val end = (at + 1 until rows.size).firstOrNull { rows[it].depth <= depth } ?: rows.size
        return (at + 1 until end).firstOrNull { rows[it].addSlot && rows[it].node.id == container } ?: end
    }
}

/** The errors that each visible row shows, by row id; see [ModelRows.errorRows]. */
fun errorRows(root: Node, visible: Set<String>): Map<String, List<String>> = ModelRows.errorRows(root, visible)

/**
 * The drafts of the text fields of the pane, and the refusals shown under its rows (`docs/specs/visual-editor-ux.md`
 * §4). The pane holds them, and not the elements of the rows, so that a row rebuilt for a new model keeps its draft. A
 * draft is keyed by the id of its field, as [FieldKeys] says, and follows its node through the edits of the pane
 * ([follow]).
 */
class FieldDrafts {
    /**
     * The draft of one field: its text, the text last committed, and its [FieldPhase], whose transitions [FieldState]
     * gives.
     */
    class Draft(var text: String, var committed: String, var phase: FieldPhase = FieldPhase.IDLE)

    private val drafts = HashMap<String, Draft>()
    /** The refusals shown under rows, by node id: a field's, or an operation's until the next operation on the node. */
    private val refusals = HashMap<String, String>()

    fun find(id: String): Draft? = drafts[id]

    /**
     * The draft of [id]'s field as the field is built, a new one on the file's [fileValue]. A draft takes each new
     * [fileValue] while [FieldState.takesFileValue], and keeps its text in any other phase.
     */
    fun record(id: String, fileValue: String): Draft {
        val draft = drafts[id] ?: return Draft(fileValue, fileValue).also { drafts[id] = it }
        if (FieldState.takesFileValue(draft.phase)) { draft.text = fileValue; draft.committed = fileValue }
        return draft
    }

    /** Records that the user typed [text] into [id]'s field. */
    fun typed(id: String, text: String) {
        val draft = drafts[id] ?: return
        draft.text = text
        draft.phase = FieldState.typed(draft.phase, text, draft.committed)
    }

    /**
     * The outcome of a commit of [id]'s field by Enter, a pause or a pick ([FieldState.commit]). Applies it to the
     * draft.
     */
    fun commit(id: String, fileValue: String): FieldState.Outcome = apply(id, fileValue) { FieldState.commit(it.phase, it.text, it.committed, fileValue) }

    /** The outcome when the focus leaves [id]'s field ([FieldState.leave]). Applies it to the draft. */
    fun leave(id: String, fileValue: String): FieldState.Outcome = apply(id, fileValue) { FieldState.leave(it.phase, it.text, it.committed, fileValue) }

    /** The outcome when [id]'s field follows the file again, for Escape in the field. Applies it to the draft. */
    fun followFile(id: String, fileValue: String): FieldState.Outcome = apply(id, fileValue) { FieldState.followFile() }

    /**
     * Makes every field follow the file again, for an undo or a redo of the file from the toolbar. Each draft goes back
     * to idle, and the refusals of the fields go.
     */
    fun followFileAll() {
        for ((id, draft) in drafts) {
            draft.phase = FieldState.followFile().phase
            refusals.remove(nodeOf(id))
        }
    }

    private fun apply(id: String, fileValue: String, transition: (Draft) -> FieldState.Outcome): FieldState.Outcome {
        val draft = drafts[id] ?: Draft(fileValue, fileValue).also { drafts[id] = it }
        val outcome = transition(draft)
        draft.phase = outcome.phase
        if (outcome.send) draft.committed = draft.text
        if (outcome.sync) { draft.text = fileValue; draft.committed = fileValue }
        if (outcome.clearRefusal) refusals.remove(nodeOf(id))
        return outcome
    }

    /** Records that the planner applied [id]'s edit, so that the file holds its text. */
    fun accepted(id: String) {
        drafts[id]?.let { it.phase = FieldState.accepted(it.phase) }
        refusals.remove(nodeOf(id))
    }

    /** Records that the planner refused [id]'s edit for [reason]. The field keeps its text; its row shows [reason]. */
    fun refused(id: String, reason: String) {
        drafts[id]?.let { it.phase = FieldState.refused(it.phase) }
        refusals[nodeOf(id)] = reason
    }

    /** Records the refusal of an operation on [node] that no field sent. Its row shows it until the next operation. */
    fun refusedOperation(node: String, reason: String) { refusals[node] = reason }

    /** Records that an operation on [node] was sent, which clears its earlier refusal. */
    fun operated(node: String) { refusals.remove(node) }

    /** The refusal shown under [node]'s row, if any. */
    fun refusal(node: String): String? = refusals[node]

    /**
     * Moves each draft to the id that its node has after [op], applied with the plan's [select], and drops
     * the drafts that [FieldKeys.translate] drops.
     */
    fun follow(op: EditOp, select: String?) {
        val moved = drafts.entries.mapNotNull { (id, draft) ->
            val to = FieldKeys.translate(op, select, id)
            if (to == id) null else Triple(id, to, draft)
        }
        if (moved.isEmpty()) return
        for ((id, _, _) in moved) drafts.remove(id)
        for ((_, to, draft) in moved) if (to != null) drafts[to] = draft
    }

    /** Drops the idle drafts of the fields that are not [live]. A draft in any other phase is the user's, and stays. */
    fun prune(live: (String) -> Boolean) {
        val gone = drafts.entries.filter { (id, draft) -> draft.phase == FieldPhase.IDLE && !live(id) }.map { it.key }
        gone.forEach(drafts::remove)
    }

    /** The phase of [id]'s draft, or null when it has none, for the tests of this module. */
    fun held(id: String): FieldPhase? = drafts[id]?.phase

    /** The id of the row that a refusal for field [id] shows under. The parts of a new item share its row. */
    private fun nodeOf(id: String): String = id.removeSuffix("#key").removeSuffix("#value")
}

/**
 * What takes the focus once after an edit (`docs/specs/visual-editor-ux.md` §6). It is the first shown field of [node]
 * whose role is in [roles], with its text selected when [selectText]. The field shows the value that the user is to
 * replace. When no field of [roles] is shown, the tree takes the focus, with the row of [node] selected. The render
 * after the edit takes the request, so that no later rebuild moves the focus back.
 */
data class FocusRequest(val node: String, val roles: List<String>, val selectText: Boolean = false) {
    /** The [focusKey]s of the fields, in the order of [roles]. */
    val keys: List<String> get() = roles.map { focusKey(node, it) }

    companion object {
        /** The roles of the field of a new or switched value: a scalar's value, then a scalar branch's literal. */
        val VALUE_ROLES = listOf("value", "literal")
    }
}

/** The key by which a render finds the control of [role] on the row [row] again, `<row>|<role>`. */
internal fun focusKey(row: String, role: String): String = "$row|$role"

/** The role of the field that shows [node]'s value as text, or null when it has none, such as a record or a toggle. */
fun valueFieldRole(node: Node): String? = when {
    NodeEdits.editable(node) && (node.type.control is Control.Text || node.type.control is Control.Number) -> "value"
    NodeEdits.branchSwitchable(node) && NodeEdits.scalarBranch(node) -> "literal"
    else -> null
}
