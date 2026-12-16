package xdl.editor.presentation

import xdl.editor.model.BranchShape
import xdl.editor.model.Control
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.PresetChoice
import xdl.editor.model.SourceKind
import kotlin.math.abs
import kotlin.math.floor

/**
 * The edit rules of the visual editor's rows (`docs/specs/visual-editor-ux.md` §3a, §5 and §6). They set the
 * operations that a row offers on its node, the control that edits a value, and the `.xdl` literals that the controls
 * produce. This object only shapes a literal, and the planner validates it (`docs/specs/visual-editor-edits.md` §2).
 */
object NodeEdits {

    // region Activation and detach
    /**
     * The checkbox of an extension's activation. [op] is the operation that a click sends. It is null for an active
     * extension not written in this document, which a default or a preset's bundle activates.
     */
    data class Toggle(val active: Boolean, val op: String?)

    fun extensionToggle(node: Node): Toggle? = when {
        node.kind != NodeKind.EXTENSION -> null
        node.state == NodeState.AVAILABLE -> Toggle(false, "activate")
        node.state == NodeState.ACTIVE -> Toggle(true, if (node.written != null) "deactivate" else null)
        else -> null
    }

    /** The tooltip of a disabled checkbox when a default activates the extension and [Node.activatedBy] is null. */
    const val ACTIVATED_BY_DEFAULT = "Activated by a default; this file does not write it"

    /**
     * The tooltip of a disabled activation checkbox, which says who activates the extension ([Node.activatedBy]) and
     * where to deactivate it (`docs/specs/visual-editor-ux.md` §5). [rootPreset] is the root preset that this document
     * applies, which may carry the preset that activates the extension.
     */
    fun activationNote(node: Node, rootPreset: String? = null): String {
        val by = node.activatedBy
        return when {
            by?.preset != null -> {
                val where = by.at?.document?.let { " in $it" } ?: ""
                val through = if (rootPreset != null && rootPreset != by.preset) " through root preset '$rootPreset', which this file applies" else ""
                "Activated by preset '${by.preset}'$through. To deactivate it here, " +
                    (if (rootPreset != null) "detach '$rootPreset' at the top first, or " else "") + "change preset '${by.preset}'$where."
            }
            by != null -> "Activated by a ${by.layer?.let { "$it " } ?: ""}default${by.at?.document?.let { " in $it" } ?: ""}; this file does not write it"
            else -> ACTIVATED_BY_DEFAULT
        }
    }

    /** The note of a picker that names a preset which this document does not apply ([Node.invokedPreset]). */
    fun invokedNote(node: Node): String? {
        val invoked = node.invokedPreset ?: return null
        return if (node.state == NodeState.INHERITED) {
            val from = node.source?.preset?.let { " in preset '$it'" } ?: ""
            "Invokes preset '${invoked.name}' where this value is defined$from; this file does not write it. Pick a preset to apply one here."
        } else "Invokes preset '${invoked.name}'. A list element or map entry takes no preset here; edit its values."
    }

    /**
     * The tooltip of [node]'s detach button. On an extension activated elsewhere ([Node.activatedBy]), detaching copies
     * the preset's values into this document, and the activation stays. On any other node, detaching writes the
     * preset's values here in place of the preset.
     */
    fun detachNote(node: Node, rootPreset: String? = null): String = when {
        node.kind == NodeKind.EXTENSION && node.activatedBy != null ->
            "Copy the preset's values here; the activation stays (${activationNote(node, rootPreset).replaceFirstChar { it.lowercaseChar() }.substringBefore('.').substringBefore(';')})"
        else -> "Detach preset: keep its values, written here"
    }
    // endregion

    // region Actions
    /**
     * One action of a row, which sends the operation whose wire name is [op] ([xdl.editor.model.EditOpKind.wire]).
     * [index] is the operation's [xdl.editor.model.EditOp.index], where it takes one.
     */
    data class Action(val op: String, val label: String, val index: Int? = null)

    /**
     * The actions that [node]'s row offers besides editing its value; an extension's are its [Toggle]. [parent] is the
     * parent of [node], which an item's actions read. For example, it gives where an element may move
     * (`docs/specs/visual-editor-edits.md` §7.1).
     */
    fun actions(node: Node, parent: Node? = null): List<Action> = when (node.kind) {
        NodeKind.PROPERTY -> propertyActions(node)
        NodeKind.ELEMENT, NodeKind.ENTRY -> elementActions(node, parent)
        NodeKind.RULE -> ruleActions(node, parent)
        NodeKind.OP -> opActions(node, parent)
        else -> emptyList()
    }

    /** The operations that take an item out of its container, which Delete sends on a focused row ([deleteAction]). */
    private val REMOVE_OPS = setOf("removeElement", "removeOp", "removeRule", "removePreset")

    /**
     * What Delete or Backspace on a focused row sends, by
     * `docs/specs/visual-editor-ux.md` §3a. It is the remove that [actions] offers, else the node's `reset`, else the
     * deactivation of an extension that this document activates. Null when the row offers none, and on a read-only
     * row ([readOnly]), one that [ModelRows.readOnlyNotes] gives a note.
     */
    fun deleteAction(node: Node, parent: Node? = null, readOnly: Boolean = false): Action? {
        if (readOnly) return null
        val actions = actions(node, parent)
        return actions.firstOrNull { it.op in REMOVE_OPS }
            ?: actions.firstOrNull { it.op == "reset" }
            ?: extensionToggle(node)?.op?.takeIf { it == "deactivate" }?.let { Action(it, "Deactivate") }
    }

    /** What Enter on a focused row does ([enterAction]). */
    sealed interface EnterAction {
        /** A toggle of the row between open and closed, as the arrow and a double-click do. */
        data object Toggle : EnterAction

        /** A move of the focus into the row's value control: a field with its text selected, a picker or a checkbox. */
        data object FocusValue : EnterAction

        /**
         * A move of the focus into the row's key field, a map entry's key or a preset's name, with the caret after the
         * text.
         */
        data object FocusKey : EnterAction

        /**
         * A move of the focus to the control that adds, activates or overrides what the row stands for. It is the
         * control of the action [op], or the checkbox for `activate`.
         */
        data class FocusAction(val op: String) : EnterAction
    }

    /**
     * What Enter on a focused row does, or null when it does nothing, by
     * `docs/specs/visual-editor-ux.md` §3a. [expandable] is whether the row opens onto rows under it, and [readOnly]
     * whether it is read-only, as for [deleteAction].
     */
    fun enterAction(node: Node, parent: Node? = null, expandable: Boolean, readOnly: Boolean = false): EnterAction? {
        val adding = if (readOnly) null else addingAction(node, parent)
        return when {
            // A missing or unset row's add control comes before its toggle. Enter on an unset record
            // (`ModelRows.isUnsetRecord`) or an available extension adds it, since the view under it is read-only. The
            // arrow opens that view.
            adding != null -> EnterAction.FocusAction(adding)
            expandable -> EnterAction.Toggle
            readOnly -> null
            keyEditable(node, parent) -> EnterAction.FocusKey
            editable(node) || branchSwitchable(node) -> EnterAction.FocusValue
            else -> actions(node, parent).firstOrNull { it.op == "override" }?.let { EnterAction.FocusAction(it.op) }
        }
    }

    /**
     * The operations whose control Enter focuses on a missing or unset row ([addingAction]): what writes the row, or
     * its first item.
     */
    private val ADDING_OPS = setOf("add", "addElement", "addEntry", "addRule", "addPreset")

    /**
     * The operation of the control that adds a missing or unset [node], or that activates an available extension. An
     * unset scalar has none, since its field sets it.
     */
    private fun addingAction(node: Node, parent: Node?): String? = when {
        extensionToggle(node)?.op == "activate" -> "activate"
        node.state == NodeState.NOT_SET || node.state == NodeState.MISSING -> actions(node, parent).firstOrNull { it.op in ADDING_OPS }?.op
        else -> null
    }

    /**
     * The actions of a container op in a rule body, an item of its container
     * (`docs/specs/visual-editor-edits.md` §8.3b).
     */
    private fun opActions(node: Node, parent: Node?): List<Action> = buildList {
        // The payload takes items from the op's row, as a container does from its row. The payload of a map's
        // `remove` takes elements, since it lists keys (`docs/specs/visual-editor-model.md` §8.3).
        add(if (isMap(node) && node.name != "remove") Action("addEntry", "Add entry") else Action("addElement", "Add"))
        val ops = parent?.children?.filter { it.kind == NodeKind.OP }.orEmpty()
        addAll(moveActions("moveOp", ops.indexOfFirst { it.id == node.id }, ops.size))
        if (node.removable) add(Action("removeOp", "Remove"))
    }

    /** The actions of a rule or a preset (`docs/specs/visual-editor-edits.md` §8.1). */
    private fun ruleActions(node: Node, parent: Node?): List<Action> = buildList {
        add(Action("setHead", "Change head"))
        val preset = ModelRows.isPreset(node)
        if (!preset && parent != null) addAll(moveActions("moveRule", parent.children.indexOfFirst { it.id == node.id }, parent.children.size))
        add(if (preset) Action("removePreset", "Remove preset") else Action("removeRule", "Remove rule"))
    }

    private fun propertyActions(node: Node): List<Action> = buildList {
        // A container that a lower layer's `restrict` seals takes no edit from this document
        // (`docs/specs/visual-editor-ux.md` §4).
        if (node.restriction != null) return@buildList
        val container = isContainer(node)
        // An `OPS` container (`ContainerShape.OPS`) adds an op, which a client picks from the ops that the container
        // can take (`Node.ops`, `docs/specs/visual-editor-edits.md` §8.3b).
        if (ModelRows.isOpContainer(node)) add(Action("addOp", "Add op"))
        if (ModelRows.isRuleSlot(node)) {
            // A quotation slot adds a rule from its row, as from the row after its rules. It takes none of the
            // container operations of `docs/specs/visual-editor-edits.md` §7, which the planner refuses on a slot
            // (§8.3). It takes a `reset` of the whole slot.
            add(if (node.type.control is Control.MapOf) Action("addPreset", "Add preset") else Action("addRule", "Add rule"))
            if (node.written != null) add(Action("reset", "Reset"))
            return@buildList
        }
        // The items of an `OPS` container are added under its ops (`ModelRows.hasAddSlot`).
        if (container && !ModelRows.isOpContainer(node) && node.state != NodeState.REMOVED && node.state != NodeState.CONFLICT) {
            // The container adds an item at its end from its row, as from the row after its last item. The user then
            // reaches the add of a long or collapsed container with no scrolling (`docs/specs/visual-editor-ux.md` §6).
            if (!keysExhausted(node)) add(if (isMap(node)) Action("addEntry", "Add entry") else Action("addElement", "Add element"))
            // `own` makes every later edit of the container local (`docs/specs/visual-editor-edits.md` §7.2). This
            // function offers it only on a container with a source other than `CONFIG`, whose content is not all this
            // document's (§7.1).
            if (node.source?.kind.let { it != null && it != SourceKind.CONFIG }) add(Action("own", if (isMap(node)) "Own this map" else "Own this list"))
        }
        when (node.state) {
            NodeState.SET_HERE, NodeState.INVALID, NodeState.CONFLICT ->
                if (node.written != null) add(Action("reset", "Reset"))
            NodeState.INHERITED -> if (!container) add(Action("override", "Override"))
            // `add` writes a record empty. A scalar or a union takes its value from its control, and a container its
            // items from its add actions above.
            NodeState.NOT_SET, NodeState.MISSING -> if (!container && !isScalar(node.type.control) && node.type.control !is Control.Union) add(Action("add", "Add"))
            // An extension available or active, and a removed item, offer none of these actions.
            else -> {}
        }
    }

    private fun elementActions(node: Node, parent: Node?): List<Action> = buildList {
        if (parent?.restriction != null) return@buildList
        if (node.restorable) add(Action("restoreElement", "Restore"))
        // The planner writes an inherited entry with its value, and a record entry as an empty block
        // (`docs/specs/visual-editor-edits.md` §7.2).
        if (node.kind == NodeKind.ENTRY && node.state == NodeState.INHERITED && !isContainer(node)) add(Action("override", "Override"))
        if (node.kind == NodeKind.ELEMENT && parent != null) {
            val live = parent.children.filter { it.state != NodeState.REMOVED }
            // An own element moves only past a neighbor that is own and of its plane
            // (`docs/specs/visual-editor-edits.md` §7.1).
            addAll(moveActions("moveElement", live.indexOfFirst { it.id == node.id }, live.size) { j ->
                node.state == NodeState.SET_HERE && live[j].state == NodeState.SET_HERE && live[j].plane == node.plane
            })
        }
        // "Add after" adds right after this element, or at the nearest position that this document controls
        // (`docs/specs/visual-editor-edits.md` §7.3). An entry has no such action, since a map adds an entry at its end
        // (§7.3).
        if (node.kind == NodeKind.ELEMENT && node.state != NodeState.REMOVED && parent != null) {
            val i = parent.children.filter { it.state != NodeState.REMOVED }.indexOfFirst { it.id == node.id }
            if (i >= 0) add(Action("addElement", "Add after", index = i))
        }
        if (node.removable) add(Action("removeElement", "Remove"))
    }

    /**
     * The move actions of the item at [i] among [size] siblings, up past the sibling before it and down past the
     * sibling after it. This function offers each where [past] admits that sibling's index, and each sends [op] with
     * that index. None when [i] is negative, for an item not among the siblings.
     */
    private fun moveActions(op: String, i: Int, size: Int, past: (Int) -> Boolean = { true }): List<Action> = buildList {
        if (i < 0) return@buildList
        if (i > 0 && past(i - 1)) add(Action(op, MOVE_UP, index = i - 1))
        if (i < size - 1 && past(i + 1)) add(Action(op, MOVE_DOWN, index = i + 1))
    }

    private const val MOVE_UP = "Move up"
    private const val MOVE_DOWN = "Move down"

    /**
     * The icon of [action], by name, or null. The names stand for a circled x (`remove`), a pencil (`edit`), a circled
     * plus (`add`), an undo arrow (`restore`) and two arrows (`up`, `down`).
     */
    fun actionIcon(action: Action): String? = when (action.op) {
        "reset", "removeElement", "removeOp", "removeRule", "removePreset" -> "remove"
        "override", "own", "setHead" -> "edit"
        "add", "addElement", "addEntry", "addRule", "addPreset", "addOp" -> "add"
        "restoreElement" -> "restore"
        "moveElement", "moveOp", "moveRule" -> if (action.label == MOVE_UP) "up" else "down"
        else -> null
    }

    /**
     * The node that [action] acts on, the [xdl.editor.model.EditOp.node] that it sends: [parent] for an add from an
     * element or an entry, else [node].
     */
    fun actionTarget(node: Node, parent: Node?, action: Action): Node =
        if (action.op == "addElement" && (node.kind == NodeKind.ELEMENT || node.kind == NodeKind.ENTRY)) parent ?: node else node
    // endregion

    // region Map keys
    /**
     * Whether [node]'s key is edited in place with `renameKey`: a preset's name, or the key of an entry written in
     * this document. An inherited entry's key is not, since `renameKey` takes only an own entry
     * (`docs/specs/visual-editor-edits.md` §7.2). It is also true for an own entry that overrides an inherited one,
     * which the model does not mark and `renameKey` refuses (§7.5).
     */
    fun keyEditable(node: Node, parent: Node?): Boolean = parent != null && isMap(parent) &&
        (node.kind == NodeKind.ENTRY && node.state == NodeState.SET_HERE && node.written != null || ModelRows.isPreset(node))

    /** The key literal of an entry, from its name `[<key literal>]` (`docs/specs/visual-editor-model.md` §3). */
    fun keyLiteral(node: Node): String = node.name.removeSurrounding("[", "]")

    /** Whether [map]'s key type is a set whose every member an entry takes already, which leaves no key to add. */
    fun keysExhausted(map: Node): Boolean {
        val key = (containerControl(map) as? Control.MapOf)?.key as? Control.Choice ?: return false
        return usedKeys(map).containsAll(key.values)
    }

    /**
     * The key literals of [map]'s entries, live or removed, each of which the planner refuses as a new or renamed key
     * (`docs/specs/visual-editor-edits.md` §7.3 and §7.5).
     */
    fun usedKeys(map: Node): Set<String> = map.children.map { keyLiteral(it).removePrefix("removed:") }.toSet()
    // endregion

    // region Pickers
    fun presetPickable(node: Node): Boolean = node.presets.isNotEmpty() || node.presetApplied != null || node.activatedByPreset != null || node.invokedPreset != null

    /**
     * The preset that [node]'s picker names, by its display name, and whether the picker is locked. It names the preset
     * that this document applies from [choices]. Else it names, locked, the preset that activates the extension
     * ([Node.activatedByPreset]), which nothing here can change, or the preset of [Node.invokedPreset].
     */
    fun shownPreset(node: Node, choices: List<PresetChoice> = node.presets): Pair<String, Boolean>? =
        appliedPresetName(node, choices)?.let { it to false } ?: (node.activatedByPreset ?: node.invokedPreset)?.let { (it.displayName ?: it.name) to true }

    /** The tooltip of a picker's current choice: its display name, its code name and its docs' first paragraph. */
    data class ChoiceDocs(val displayName: String?, val codeName: String, val summary: String)

    /** A preset's [ChoiceDocs]; null when it has no docs. */
    fun docsOf(preset: PresetChoice): ChoiceDocs? = preset.summary?.let { ChoiceDocs(preset.displayName, preset.name, it) }

    /** A branch's [ChoiceDocs]; null when it has no docs. */
    fun docsOf(branch: Control.Union.Branch): ChoiceDocs? = branch.summary?.let { ChoiceDocs(branch.displayName, branch.label, it) }

    /**
     * The docs that the branch picker of a union value shows on hover, by `docs/specs/visual-editor-ux.md` §5. They are
     * the docs of the preset that the picker names in place of a branch ([branchPreset]), else of the resolved branch.
     * Null when that choice has no docs.
     *
     * Deliberate: it is null when there is no choice yet, since the tooltip would only repeat the button.
     */
    fun selectedChoiceDocs(node: Node): ChoiceDocs? {
        node.presetApplied?.let { name -> return node.presets.firstOrNull { it.name == name }?.let(::docsOf) }
        node.invokedPreset?.let { return docsOf(it) }
        val union = node.type.control as? Control.Union ?: return null
        return union.branches.firstOrNull { it.label == node.branch }?.let(::docsOf)
    }

    /**
     * The docs that a preset picker shows on hover, those of the preset that it names ([shownPreset]), applied here or
     * locked. Null when it names none, or when that preset has no docs.
     */
    fun shownPresetDocs(node: Node, choices: List<PresetChoice> = node.presets): ChoiceDocs? {
        val applied = node.presetApplied
        val preset = if (applied != null) choices.firstOrNull { it.name == applied } else node.activatedByPreset ?: node.invokedPreset
        return preset?.let(::docsOf)
    }

    /**
     * The presets of [presets], the model's root presets ([xdl.editor.model.EditorModel.rootPresets]), whose head is
     * the current root [node]. They are the presets that the root's picker offers
     * (`docs/specs/visual-editor-ux.md` §5).
     */
    fun presetsOfRoot(node: Node, presets: List<PresetChoice>): List<PresetChoice> = presets.filter { it.head == node.name }

    /**
     * The preset that the branch picker of a union value names in place of the branch, by its display name, and
     * whether the picker shows it locked. It is the preset that this document applies, else, locked, the preset of
     * [Node.invokedPreset]. Null when the value names no preset.
     */
    fun branchPreset(node: Node): Pair<String, Boolean>? =
        appliedPresetName(node)?.let { it to false } ?: node.invokedPreset?.let { (it.displayName ?: it.name) to true }

    /**
     * The display name of the preset that [node] applies, from the [choices] offered at the node, else its name. The
     * root's choices are the model's ([xdl.editor.model.EditorModel.rootPresets]), not the node's.
     */
    fun appliedPresetName(node: Node, choices: List<PresetChoice> = node.presets): String? =
        node.presetApplied?.let { name -> choices.firstOrNull { it.name == name }?.displayName ?: name }
    // endregion

    // region Containers
    /**
     * The union control of the elements of a list of a union, or null for any other node. A client asks for the branch
     * before an add to such a list (`docs/specs/visual-editor-ux.md` §6).
     */
    fun elementUnion(container: Node): Control.Union? = (containerControl(container) as? Control.ListOf)?.element as? Control.Union

    /**
     * The control of [node]'s items, a list's or a map's control. For a union value in its list or map branch, it is
     * that branch's control ([Control.Union.Branch.control], `docs/specs/visual-editor-edits.md` §6.1). Null for any
     * other node.
     *
     * Deliberate: the container decisions of this module on a node read it, and not the declared control. A union in
     * its list branch is then a container wherever a list is (`docs/specs/visual-editor-ux.md` §5). The only exception
     * is the choice of add of a quotation slot ([ModelRows.isRuleSlot]).
     */
    fun containerControl(node: Node): Control? = when (val c = node.type.control) {
        is Control.ListOf, is Control.MapOf -> c
        is Control.Union -> c.branches.firstOrNull { it.label == node.branch }?.control
        else -> null
    }

    fun isContainer(node: Node): Boolean = containerControl(node) != null

    fun isContainer(control: Control): Boolean = control is Control.ListOf || control is Control.MapOf

    fun isMap(node: Node): Boolean = containerControl(node) is Control.MapOf
    // endregion

    // region Value controls
    /**
     * Whether a value control edits [node] with `set`: a scalar that is written, or can be written, in this document.
     */
    fun editable(node: Node): Boolean = isScalar(node.type.control) && when (node.kind) {
        NodeKind.PROPERTY -> node.state != NodeState.REMOVED
        else -> memberValueEditable(node)
    }

    /**
     * Whether the value of a list element or a map entry takes a control. An element's does when it is written in
     * this document. An entry's does also when it is inherited, since `set` writes it through `put`
     * (`docs/specs/visual-editor-edits.md` §7.2).
     */
    private fun memberValueEditable(node: Node): Boolean = when (node.kind) {
        NodeKind.ELEMENT -> node.writtenValue != null
        NodeKind.ENTRY -> node.writtenValue != null || node.state == NodeState.INHERITED
        else -> false
    }

    /** Whether a union value gets a branch picker, which sends `switchBranch`, where a scalar would get its control. */
    fun branchSwitchable(node: Node): Boolean = node.type.control is Control.Union && when (node.kind) {
        NodeKind.PROPERTY -> node.state != NodeState.REMOVED && node.state != NodeState.CONFLICT
        else -> memberValueEditable(node)
    }

    /** Whether [node] has a value in a scalar branch of its union, which a field beside the branch picker edits. */
    fun scalarBranch(node: Node): Boolean {
        val union = node.type.control as? Control.Union ?: return false
        return node.value != null && union.branches.firstOrNull { it.label == node.branch }?.shape == BranchShape.SCALAR
    }

    fun branchName(branch: Control.Union.Branch): String = branch.displayName ?: branch.label

    /**
     * The text control of a union value's current `String` or `Symbol` branch, so that its field holds no quotes and
     * no `:`.
     */
    fun branchTextControl(node: Node): Control.Text? = node.branch?.let(::primitiveBranchControl) as? Control.Text

    /** The control that a union's primitive branch [label] takes as a value of its own; null for any other branch. */
    fun primitiveBranchControl(label: String): Control? = when (label) {
        "String" -> Control.Text(symbol = false)
        "Symbol" -> Control.Text(symbol = true)
        "Int" -> Control.Number(integral = true)
        "Float" -> Control.Number(integral = false)
        "Bool" -> Control.Bool
        else -> null
    }

    /** What a union value's scalar-branch field shows: its text for a `String` or `Symbol` branch, else its literal. */
    fun branchFieldText(node: Node, value: String?): String =
        branchTextControl(node)?.let { fieldText(it, value) } ?: value.orEmpty()

    /** The literal that a union value's scalar-branch field commits for [input]. */
    fun branchLiteral(node: Node, input: String): String =
        branchTextControl(node)?.let { literal(it, input, node.value) } ?: input.trim()

    /** The name of the branch that a union value resolved to ([branchName]). */
    fun currentBranchName(node: Node): String? {
        val union = node.type.control as? Control.Union ?: return null
        return union.branches.firstOrNull { it.label == node.branch }?.let(::branchName)
    }

    /**
     * What a read-only union value says of its branch beside its value, as the picker does where the value is
     * editable. Null for a record-branch element, whose name column names the branch ([ModelRows.pickerInName]).
     */
    fun readOnlyBranchName(node: Node): String? = if (ModelRows.pickerInName(node)) null else currentBranchName(node)

    /**
     * Whether a record-branch element's name column holds the branch picker, and not the branch's name as text
     * ([ModelRows.pickerInName]).
     */
    fun pickerSwitchable(node: Node): Boolean = ModelRows.pickerInName(node) && branchSwitchable(node)

    /** Whether [node]'s control is a text field: a string, a symbol, a number, or a scalar union branch's literal. */
    fun hasField(node: Node): Boolean =
        (editable(node) && (node.type.control is Control.Text || node.type.control is Control.Number)) ||
            (branchSwitchable(node) && scalarBranch(node))

    fun isScalar(control: Control): Boolean =
        control is Control.Bool || control is Control.Number || control is Control.Text || control is Control.Choice
    // endregion

    // region Numbers
    /** Where a number's slider knob sits, at [value], else at the start of the range ([min]), else at 0. */
    fun sliderPosition(value: String?, min: Double?): Float = value?.toFloatOrNull() ?: min?.toFloat() ?: 0f

    /**
     * The range that a number's slider covers, with its bounds made inclusive, or null when the number has no slider.
     * The range is of whole numbers, since only an `Int` has a slider (`docs/specs/visual-editor-model.md` §5).
     */
    fun sliderRange(control: Control.Number): LongRange? {
        val min = control.min ?: return null
        val max = control.max ?: return null
        if (!control.slider) return null
        val lo = if (control.minInclusive) min else min + 1
        val hi = if (control.maxInclusive) max else max - 1
        return lo.toLong()..hi.toLong()
    }

    /**
     * The accepted range of a number, which its field shows when no slider shows it (`docs/specs/visual-editor-ux.md`
     * §5). It is `1–65535` for two inclusive bounds, `> 0` or `≤ 10` for one bound, and
     * `0 ≤ x < 100` for two bounds of which one is exclusive. Null with no finite bound, or with a slider.
     */
    fun rangeHint(control: Control.Number): String? {
        if (control.slider) return null
        val min = control.min?.takeIf { it.isFinite() }?.let(::number)
        val max = control.max?.takeIf { it.isFinite() }?.let(::number)
        val lower = if (control.minInclusive) "≤" else "<"
        val upper = if (control.maxInclusive) "≤" else "<"
        return when {
            min == null && max == null -> null
            max == null -> (if (control.minInclusive) "≥ " else "> ") + min
            min == null -> "$upper $max"
            control.minInclusive && control.maxInclusive ->
                // The en-dash is spaced beside a negative bound, whose minus sign would otherwise read as part of it.
                if (min.startsWith("-") || max.startsWith("-")) "$min – $max" else "$min–$max"
            else -> "$min $lower x $upper $max"
        }
    }

    /**
     * A bound as a plain decimal, with no `.0` on a whole number and no exponent.
     *
     * Deliberate: it reformats `Double.toString`, and does not return it as it is. On the JVM, `toString` writes
     * `1.0E-5` where JS writes `0.00001`, and this function gives `0.00001` on both. Its digits are the same on every
     * platform whose `toString` gives the shortest digits. Java 17's gives more for some values (JDK-4511638, fixed in
     * Java 19).
     */
    internal fun number(value: Double): String {
        if (value == floor(value) && abs(value) < 1e15) return value.toLong().toString()
        val raw = value.toString()
        val e = raw.indexOfFirst { it == 'e' || it == 'E' }
        if (e < 0) return raw
        val negative = raw.startsWith("-")
        val mantissa = raw.substring(if (negative) 1 else 0, e)
        val exponent = raw.substring(e + 1).removePrefix("+").toInt()
        val point = mantissa.indexOf('.').let { if (it < 0) mantissa.length else it }
        val digits = mantissa.replace(".", "")
        val at = point + exponent
        val plain = when {
            at <= 0 -> "0." + "0".repeat(-at) + digits
            at >= digits.length -> digits + "0".repeat(at - digits.length)
            else -> digits.substring(0, at) + "." + digits.substring(at)
        }
        val trimmed = if ('.' in plain) plain.trimEnd('0').trimEnd('.') else plain
        val lead = trimmed.trimStart('0').let { if (it.isEmpty() || it.startsWith(".")) "0$it" else it }
        return if (negative) "-$lead" else lead
    }
    // endregion

    // region Literals
    /**
     * The literal for [input], typed into a text field of [control]. A string that replaces a raw string [previous]
     * (`r"…"`) stays raw while it holds no `"` (`docs/specs/visual-editor-ux.md` §5).
     */
    fun literal(control: Control, input: String, previous: String? = null): String = when (control) {
        is Control.Text -> when {
            control.symbol -> ":" + input.removePrefix(":")
            previous != null && isRaw(previous) && '"' !in input -> "r\"$input\""
            else -> quote(input)
        }
        else -> input.trim()
    }

    /** Whether [literal] is a raw string, `r"…"`: its text as written, with no escapes. */
    fun isRaw(literal: String): Boolean = literal.length >= 3 && literal.startsWith("r\"") && literal.endsWith('"')

    /**
     * [literal] as a row shows a value that it does not edit, such as a member of a set
     * (`docs/specs/visual-editor-ux.md` §5). A string has no quotes there, and a symbol no `:`. A text field shows its
     * text by [fieldText].
     */
    fun choiceText(literal: String): String = when {
        literal.startsWith(":") -> literal.removePrefix(":")
        literal.startsWith("\"") -> unquote(literal)
        else -> literal
    }

    /** [value], [node]'s literal, as a read-only row shows it, by the rule of the node's control. */
    fun displayText(node: Node, value: String?): String? = when (val control = node.type.control) {
        is Control.Text -> value?.let { fieldText(control, it) }
        is Control.Choice -> value?.let(::choiceText)
        is Control.Union -> branchTextControl(node)?.let { t -> value?.let { fieldText(t, it) } } ?: value
        else -> value
    }

    /** What a text field shows for a node's literal [value]: a string unquoted, a symbol without its `:`. */
    fun fieldText(control: Control, value: String?): String = when {
        value == null -> ""
        control is Control.Text && control.symbol -> value.removePrefix(":")
        control is Control.Text -> unquote(value)
        else -> value
    }

    fun quote(text: String): String = buildString {
        append('"')
        text.forEach {
            when (it) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(it)
            }
        }
        append('"')
    }

    fun unquote(literal: String): String {
        if (isRaw(literal)) return literal.substring(2, literal.length - 1)
        if (literal.length < 2 || !literal.startsWith('"') || !literal.endsWith('"')) return literal
        val body = literal.substring(1, literal.length - 1)
        return buildString {
            var i = 0
            while (i < body.length) {
                val c = body[i]
                if (c == '\\' && i + 1 < body.length) {
                    append(when (val n = body[i + 1]) { 'n' -> '\n'; 'r' -> '\r'; 't' -> '\t'; else -> n })
                    i += 2
                } else {
                    append(c); i++
                }
            }
        }
    }
    // endregion
}
