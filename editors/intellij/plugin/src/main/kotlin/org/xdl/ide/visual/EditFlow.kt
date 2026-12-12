package org.xdl.ide.visual

import xdl.editor.model.EditorModel
import xdl.editor.presentation.FieldKeys

/**
 * The edit flow of the Visual editor, apart from the IDE (`docs/specs/visual-editor-ux.md` §4). It gives the state
 * that the tab shows between a sent operation and the model that has its result. It holds the operations in flight
 * meanwhile. [XdlVisualEditor] has the side of the IDE, and calls this class at each step. That side is the plan
 * request, the plan applied to the document as an undo step, the previews and the new fetch of the model.
 *
 * The class is apart from the IDE so that the tests of this module run the sequences of a user without one, such as:
 *
 * - a value refused and typed again;
 * - an entry typed while it is written;
 * - a rename across several pauses;
 * - an undo while a plan is out.
 *
 * It is used on one thread, the EDT in the plugin. It keeps these invariants:
 *
 * - a sent literal shows at its draft ([VisualState.pending]) until a model has it. The field then does not go back
 *   to the value of the file meanwhile, and a refusal or a cancel removes the literal. A current model that arrives
 *   before the answer to the literal's operation drops it too (the `TODO` at [modelArrived]);
 * - an operation made while the model is behind the text is deferred, and sent when the model is current. Its
 *   node id is translated through the edits applied in between ([FieldKeys]), so that a rename typed on reaches
 *   the node under its new id;
 * - the drafts follow the ids that the applied edits changed only with the model that shows the edits;
 * - an undo that cancels the pending operations increments the generation, so that a plan returned for a
 *   cancelled operation is dropped.
 */
internal class EditFlow(val fields: FieldStore = FieldStore()) {

    /** Whether the shown model was built from the current text of the document. Operations are deferred until it is. */
    var current: Boolean = false
        private set

    /** The operations made while the model was behind the text, sent when the model is current. */
    private val deferred = ArrayList<EditPlanClient.Op>()

    /**
     * The deferred operations that a current model released, until the caller takes them with [takeResend]. An undo
     * in between cancels them.
     */
    private val resending = ArrayList<EditPlanClient.Op>()

    /** The operations sent for a plan, not yet applied or refused. */
    private val inFlight = ArrayList<EditPlanClient.Op>()

    /**
     * The generation of the pending operations, which an undo that cancels them increments. A plan that returns under
     * an older generation no longer counts ([answered]).
     */
    private var generation = 0

    /** The applied edits whose id changes the drafts follow when a model shows them, in order. */
    private val follows = ArrayList<Pair<EditPlanClient.Op, String?>>()

    private var revealSerial = 0

    /**
     * The row that the plan of a removal names, focused when the model with the change arrives
     * ([EditFollow.focusesResultRow]).
     */
    private var rowAfterEdit: String? = null

    /** What [sending] gives for an operation, which the caller sends now or later. */
    sealed interface Next {
        /** The caller sends the operation to the server now, under [generation]. */
        data class Send(val generation: Int) : Next
        /** The operation waits until the model is current. */
        data object Deferred : Next
    }

    /** The result of [applied]: the state, and the id that the tree selects (an item that appeared or moved). */
    data class Applied(val state: VisualState, val select: String?)

    /**
     * The result of [modelArrived]: the state, and the deferred operations that the model released. The caller sends
     * them through [takeResend].
     */
    data class Arrival(val state: VisualState, val resend: List<EditPlanClient.Op>)

    /** Marks the model as not current after the document changed. It describes an older text until the next model. */
    fun documentChanged() {
        current = false
    }

    fun hasPending(): Boolean = inFlight.isNotEmpty() || deferred.isNotEmpty() || resending.isNotEmpty()

    /**
     * A request to bring the row [id] into view. Each request has its own serial, so that a second request for the
     * same row reveals it again.
     */
    fun reveal(id: String): Reveal = Reveal(id, ++revealSerial)

    /**
     * The state after [op] is sent, and whether it is sent now. The literal of [op] shows at its draft until a model
     * has it. The state drops the last refusal of the node, since a new attempt is not the old one. [op] is sent now
     * while the model is current, and otherwise deferred until it is.
     */
    fun sending(op: EditPlanClient.Op, state: VisualState): Pair<VisualState, Next> {
        val sentLiteral = when (op.kind) { "set" -> op.literal; "renameKey" -> op.key; else -> null }
        val next = state.copy(
            pending = if (sentLiteral != null) state.pending + (draftKeyOf(op) to sentLiteral) else state.pending,
            refusals = state.refusals - op.node,
        )
        if (!current) {
            deferred += op
            return next to Next.Deferred
        }
        inFlight += op
        return next to Next.Send(generation)
    }

    /**
     * Whether the answer of the server to the plan request of [op] still counts, that is, no undo cancelled [op]
     * meanwhile. Removes [op] from the operations in flight.
     */
    fun answered(op: EditPlanClient.Op, generation: Int): Boolean {
        inFlight.remove(op)
        return generation == this.generation
    }

    /**
     * The result after the plan of [op] was applied to the document. The edit of the field is in the file, and its
     * draft is accepted. An item that appeared or moved is selected and revealed ([EditFollow]). The field of a new
     * value takes the focus with its starting value. A preset written with its name keeps the focus in its key.
     *
     * Deliberate: the drafts follow the ids that the edit changed only with the model that shows the change, not
     * now. The rows that still show the old model would each read the draft of a neighbor, and flicker.
     */
    fun applied(op: EditPlanClient.Op, plan: EditPlanClient.Plan, state: VisualState): Applied {
        fields.accepted(draftKeyOf(op))
        follows += op to plan.select
        if (EditFollow.focusesResultRow(op.kind)) rowAfterEdit = plan.select
        val follow = plan.select?.takeIf { EditFollow.selectsResult(op.kind) }
        val focusKey = plan.select?.takeIf { op.kind == "addPreset" }
        val next = state.copy(
            refusals = state.refusals - op.node, focusKeyOf = focusKey, focusValueOf = startingValueOf(op, plan),
            reveal = follow?.let(::reveal) ?: state.reveal,
        )
        return Applied(next, follow)
    }

    /**
     * Defers [op] after its plan could not be applied, or after the text of the server changed. [op] is sent again
     * when the model is current.
     */
    fun stale(op: EditPlanClient.Op) {
        deferred += op
        current = false
    }

    /**
     * The state after the server refused [op]. The field keeps the refused text ([FieldState]), with the reason at
     * the row, and the sent literal no longer shows.
     */
    fun refused(op: EditPlanClient.Op, message: String, state: VisualState): VisualState {
        fields.refused(draftKeyOf(op))
        return state.copy(refusals = state.refusals + (op.node to message), pending = state.pending - draftKeyOf(op))
    }

    /** The state without the refusal at the row of [nodeId], after its field dropped or replaced the refused text. */
    fun refusalCleared(nodeId: String, state: VisualState): VisualState =
        if (nodeId in state.refusals) state.copy(refusals = state.refusals - nodeId) else state

    /**
     * The result after a model arrived. [current] is whether the model was built from the current text of the
     * document.
     *
     * - A model of an older text shows with the sent values still over it, and the caller asks for the model
     *   again.
     * - When the caller [gaveUp] on a model of this text, for example because the text does not parse, the waiting
     *   operations are dropped. The editor then does not show values that are never written.
     * - A current model drops the pending values. It applies the followed id changes to the drafts and to the
     *   deferred operations, and drops the drafts of the nodes that are gone. The deferred operations wait for
     *   [takeResend], and an undo cancels them meanwhile.
     *
     * TODO: Keep the literal of an operation that has no answer yet when a current model arrives. Today a current
     * model drops every pending literal, that of an operation in flight included.
     */
    fun modelArrived(model: EditorModel, previous: VisualState, current: Boolean, gaveUp: Boolean): Arrival {
        this.current = current
        if (!current) {
            if (!gaveUp) {
                return Arrival(VisualState(model, problem = null, loading = false, textSha = model.textSha, pending = previous.pending, refusals = previous.refusals,
                    focusKeyOf = previous.focusKeyOf, focusValueOf = previous.focusValueOf, focusRowOf = previous.focusRowOf, reveal = previous.reveal), emptyList())
            }
            deferred.clear()
            resending.clear()
            follows.clear()
            rowAfterEdit = null
            return Arrival(VisualState(model, problem = null, loading = false, textSha = model.textSha), emptyList())
        }
        // The next item after a removal, else its container, takes the selection and the focus now that the model
        // has the change.
        val rowFocus = rowAfterEdit?.takeIf { id -> model.root?.let { ModelRows.nodeById(it, id) } != null }
        rowAfterEdit = null
        val next = VisualState(model, problem = null, loading = false, textSha = model.textSha, focusKeyOf = previous.focusKeyOf, focusValueOf = previous.focusValueOf,
            focusRowOf = rowFocus ?: previous.focusRowOf,
            reveal = previous.reveal, changed = model.root?.let { ModelRows.changedIds(previous.model?.root, it) }.orEmpty(), refusals = previous.refusals)
        for ((op, select) in follows) {
            fields.follow(op, select)
            deferred.replaceAll { d -> d.copy(node = FieldKeys.translate(op, select, d.node) ?: d.node) }
            resending.replaceAll { d -> d.copy(node = FieldKeys.translate(op, select, d.node) ?: d.node) }
            if (select != null && (op.kind == "addElement" || op.kind == "addEntry")) fields.accepted(select)
            if (select != null && op.kind == "addPreset") fields.accepted("$select#key")
        }
        follows.clear()
        model.root?.let { root -> fields.prune { id -> id.contains("#new") || ModelRows.nodeById(root, id.removeSuffix("#key")) != null } }
        val resend = deferred.toList()
        resending += resend
        deferred.clear()
        return Arrival(next, resend)
    }

    /**
     * The state after an undo, which drops the operations that are not yet in the file. Their plans no longer count
     * when they return ([answered]), and their values no longer show.
     */
    fun cancelPending(state: VisualState): VisualState {
        val drafts = (inFlight + deferred + resending).mapTo(HashSet(), ::draftKeyOf)
        generation++
        inFlight.clear()
        deferred.clear()
        resending.clear()
        fields.cancelled(drafts)
        return state.copy(pending = state.pending - drafts)
    }

    /**
     * Takes the deferred operations that a current model released and that no undo cancelled since. The caller sends
     * them in a later event than [modelArrived].
     */
    fun takeResend(): List<EditPlanClient.Op> {
        val ops = resending.toList()
        resending.clear()
        return ops
    }

    companion object {
        /**
         * The key of the draft that [op] came from. It is the id of the node for a value, and `<id>#key` for a key
         * renamed from the key field of the entry.
         */
        fun draftKeyOf(op: EditPlanClient.Op): String = if (op.kind == "renameKey") "${op.node}#key" else op.node

        /** The node whose field takes the focus with a starting value to type over, when the model has it. */
        fun startingValueOf(op: EditPlanClient.Op, plan: EditPlanClient.Plan): String? = when {
            op.literal != null -> null
            op.kind == "addElement" || op.kind == "addEntry" -> plan.select
            op.kind == "switchBranch" -> op.node
            else -> null
        }
    }
}
