package xdl.editor.model

/**
 * One operation of the visual editor on a node of an [EditorModel] (`docs/specs/visual-editor-edits.md` §1). Its
 * answer is an [EditPlan]. A client sends it in the wire form of [EditOpJson]. The operations are in §2, §6.2, §7.2,
 * §8.1, §8.3b and §9.1.
 */
data class EditOp(
    val kind: EditOpKind,
    /**
     * The [Node.id] of the node that the operation acts on. `switchRoot` acts on the document and does not read it,
     * and a client sends it as [Node.ROOT_ID].
     */
    val node: String,
    /**
     * The value, as `.xdl` text, that `set` writes, that `addElement` or `addEntry` gives the new item, or that
     * `switchBranch` gives the new branch.
     */
    val literal: String? = null,
    /**
     * The [Control.Union.Branch.label] of the branch that `switchBranch` switches to, or of the new item's branch for
     * `addElement` or `addEntry`.
     */
    val branch: String? = null,
    /** The [RootChoice.spelling] that `switchRoot` switches to. */
    val root: String? = null,
    /** The key, as `.xdl` text, that `addEntry` or `addPreset` adds, or the new key of `renameKey`. */
    val key: String? = null,
    /**
     * The end of the list at which `addElement` or `addRule` adds the item: [EditOpJson.AT_START], or
     * [EditOpJson.AT_END], the default.
     */
    val at: String? = null,
    /**
     * The target index of `moveElement`, `moveRule` or `moveOp`, or the index of the item after which `addElement`,
     * `addRule` or `addOp` adds the new item.
     */
    val index: Int? = null,
    /**
     * The head that `addRule`, `addPreset` and `setHead` write: a [HeadChoice.spelling], or the spellings of traits
     * joined with ` & ` (`docs/specs/visual-editor-edits.md` §8.1).
     */
    val head: String? = null,
    /** The name of the preset that `applyPreset` applies (`docs/specs/visual-editor-edits.md` §9.1). */
    val preset: String? = null,
    /**
     * The name of the op that `addOp` adds to a container of a rule body, such as `append`
     * (`docs/specs/visual-editor-edits.md` §8.3b).
     */
    val opName: String? = null,
    /**
     * The client's line width in columns, past which the planner rewrites a one-line block or container with an item
     * on each line (`docs/specs/visual-editor-edits.md` §3). When it is null, the width is the default of §3.
     */
    val lineWidth: Int? = null,
)

/** The kind of an [EditOp], with [wire], its name in the `op` field of the wire form. */
enum class EditOpKind(val wire: String) {
    SET("set"),
    OVERRIDE("override"),
    RESET("reset"),
    ADD("add"),
    ACTIVATE("activate"),
    DEACTIVATE("deactivate"),
    SWITCH_BRANCH("switchBranch"),
    SWITCH_ROOT("switchRoot"),
    ADD_ELEMENT("addElement"),
    ADD_ENTRY("addEntry"),
    REMOVE_ELEMENT("removeElement"),
    RESTORE_ELEMENT("restoreElement"),
    MOVE_ELEMENT("moveElement"),
    OWN("own"),
    RENAME_KEY("renameKey"),
    ADD_RULE("addRule"),
    REMOVE_RULE("removeRule"),
    MOVE_RULE("moveRule"),
    ADD_PRESET("addPreset"),
    REMOVE_PRESET("removePreset"),
    SET_HEAD("setHead"),
    APPLY_PRESET("applyPreset"),
    CLEAR_PRESET("clearPreset"),
    ADD_OP("addOp"),
    REMOVE_OP("removeOp"),
    MOVE_OP("moveOp"),
    ;

    companion object {
        fun ofWire(wire: String): EditOpKind? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * An edit of a plan: [newText] in place of the text that the plan edits from the UTF-16 offset [start] to before the
 * offset [end].
 */
data class TextEdit(val start: Int, val end: Int, val newText: String)

/**
 * The answer to an [EditOp]: the edits that carry it out, or a refusal with its reason
 * (`docs/specs/visual-editor-edits.md` §1).
 */
sealed interface EditPlan {
    /**
     * The edits of a planned operation, with the names of what they drop and add, for a client to show before it
     * applies the edits. Which plans have [dropped] and [added] is in `docs/specs/visual-editor-edits.md` §1 and
     * §6.2.
     */
    data class Planned(
        val label: String,
        /** The edits, which do not overlap. */
        val edits: List<TextEdit>,
        /** The [Node.id] of the node to select in the model of the edited text. */
        val select: String?,
        /**
         * The assignments and the extensions that the edits delete, in written order. For `switchBranch`, it also
         * names by its text a written scalar, list or map that a record, a list or a map replaces.
         */
        val dropped: List<String>? = null,
        /**
         * The properties that the edits leave for the user to fill in. For `switchBranch`, these are the required
         * properties with no default that it does not carry over, in declaration order. For `switchRoot`, and for
         * `applyPreset` on the root, these are the root's properties that are missing in the model of the result.
         */
        val added: List<String>? = null,
        /**
         * The properties of [dropped] that the new root or branch declares with a type that the written value does
         * not fit. Null when there is none.
         */
        val retyped: List<String>? = null,
        /** The display names of [added], in the same order. For a property with no display name, it holds the name. */
        val addedLabels: List<String>? = null,
    ) : EditPlan

    data class Refused(val reason: String) : EditPlan
}
