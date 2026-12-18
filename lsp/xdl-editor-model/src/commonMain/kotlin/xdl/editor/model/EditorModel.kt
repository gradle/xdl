package xdl.editor.model

import xdl.annotations.StableContract

// region The model and its choices
/**
 * The visual editor's model of one `.xdl` document, a tree of [Node]s that a client renders
 * (`docs/specs/visual-editor-model.md` §3). It also holds the roots and the root presets that the document can take.
 */
data class EditorModel(
    val state: ModelState,
    @StableContract
    val root: Node?,
    /**
     * The SHA-256 of the text that the model was built from, which a client gives back to `xdl.planEdit`
     * (`docs/specs/visual-editor-edits.md` §1). The server sets it (`docs/specs/visual-editor-model.md` §3).
     */
    val textSha: String? = null,
    /** The roots that `switchRoot` can switch to (`docs/specs/visual-editor-edits.md` §6.1). */
    val roots: List<RootChoice> = emptyList(),
    /** The root-headed presets that a picker offers at the root (`docs/specs/visual-editor-model.md` §9). */
    val rootPresets: List<PresetChoice> = emptyList(),
)

/** One preset that a picker offers at a node or at the root (`docs/specs/visual-editor-model.md` §9). */
data class PresetChoice(
    val name: String,
    val displayName: String? = null,
    val summary: String? = null,
    /** The target of the preset, of kind [headKind], as it is written in a configuration. */
    val head: String,
    val headKind: PresetHeadKind,
)

/**
 * What a preset's head names, which gives the position where a configuration invokes the preset
 * (`docs/specs/presets-spec.md` §6.2).
 */
enum class PresetHeadKind { ROOT, EXTENSION, RECORD }

/** One root that `switchRoot` can switch to (`docs/specs/visual-editor-edits.md` §6.1). */
data class RootChoice(
    /** The block name of the root (`docs/specs/visual-editor-edits.md` §6.1). */
    val rootName: String,
    /** The head that resolves the root at the top level, which [EditOp.root] takes. */
    val spelling: String,
    val displayName: String? = null,
    val summary: String? = null,
)

/** The state of an [EditorModel], which says whether the model has a root. */
enum class ModelState {
    /** The state of a model whose document has an effective definition, and whose [EditorModel.root] is set. */
    CURRENT,

    /**
     * The state of a model whose document has no effective definition, as when it is empty
     * (`docs/specs/visual-editor-model.md` §3). Its [EditorModel.root] is null.
     */
    NO_DEFINITION,
}
// endregion

// region Nodes
/**
 * One node of an [EditorModel], which a client shows as a row of the tree (`docs/specs/visual-editor-model.md` §3).
 * An [EditOp] names the node by its [id].
 */
data class Node(
    /**
     * The node's path, [ROOT_ID] for the root, in the forms of `docs/specs/visual-editor-model.md` §3, §8.2 and
     * §8.3. §3 also says when a refresh keeps it.
     */
    @StableContract
    val id: String,
    val kind: NodeKind,
    @StableContract
    val name: String,
    val displayName: String? = null,
    /** The `///` docs of the node, as Markdown, by the rule of `docs/specs/visual-editor-model.md` §3. */
    val docs: String? = null,
    /** The first paragraph of [docs] on one line, by the rule of `docs/specs/visual-editor-model.md` §3. */
    val summary: String? = null,
    val state: NodeState,
    @StableContract
    val type: TypeInfo,
    val value: String? = null,
    /**
     * For a node of a union type that has a value, the label of the branch that the value resolved to
     * (`docs/specs/visual-editor-edits.md` §6.1).
     */
    val branch: String? = null,
    val source: Source? = null,
    /**
     * The range at which the node is written in this document, such as a property's assignment from its name to its
     * value (`docs/specs/visual-editor-model.md` §3). Null when the node is not written in this document.
     */
    val written: Range? = null,
    val writtenValue: Range? = null,
    /**
     * The location of the schema declaration that the node's name refers to, by the rule of
     * `docs/specs/visual-editor-model.md` §3.
     */
    val declaredAt: Location? = null,
    /**
     * The errors that this node holds, by the rule of `docs/specs/visual-editor-model.md` §3, which names the nodes
     * that hold none.
     */
    val diagnostics: List<String> = emptyList(),
    /**
     * The W-class warnings that this node holds, by the rule of `docs/specs/visual-editor-model.md` §11, which puts
     * each warning on one node only.
     */
    val warnings: List<String> = emptyList(),
    @StableContract
    val children: List<Node> = emptyList(),
    /**
     * For a live list element, its [Plane], which bounds where `moveElement` can move it
     * (`docs/specs/visual-editor-edits.md` §7.1).
     */
    val plane: Plane? = null,
    /**
     * Whether `removeElement` applies to the node, or `removeOp` when the node is an op
     * (`docs/specs/visual-editor-edits.md` §7.1, §8.3a and §8.3b).
     */
    val removable: Boolean = false,
    /**
     * Whether `restoreElement` applies to the node, a `REMOVED` element or entry
     * (`docs/specs/visual-editor-edits.md` §7.1).
     */
    val restorable: Boolean = false,
    /**
     * For a composed list or map that a lower layer's `restrict` seals, the source of that `restrict`
     * (`docs/specs/visual-editor-model.md` §6).
     */
    val restriction: Source? = null,
    /**
     * Whether the declared type is a quotation slot, `[default]` or `[String: default]`
     * (`docs/specs/visual-editor-model.md` §8.1).
     */
    val ruleSlot: Boolean = false,
    /**
     * On a quotation slot, the candidates of the head picker for a rule in it
     * (`docs/specs/visual-editor-model.md` §8.1).
     */
    val heads: List<HeadChoice> = emptyList(),
    /**
     * On an [OPS][ContainerShape.OPS] container, the ops that `addOp` can add to it
     * (`docs/specs/visual-editor-model.md` §8.3). Empty on every other node.
     */
    val ops: List<String> = emptyList(),
    /**
     * The [ContainerShape] of the node, by the rule of `docs/specs/visual-editor-model.md` §6, which names the nodes
     * that have one.
     */
    val container: ContainerShape? = null,
    /** On a `RULE` node, its head and what the head resolves to (`docs/specs/visual-editor-model.md` §8.2). */
    val rule: RuleInfo? = null,
    /**
     * The presets that a picker offers at this node (`docs/specs/visual-editor-model.md` §9, and §8.3 in a rule
     * body).
     */
    val presets: List<PresetChoice> = emptyList(),
    /**
     * The preset that the node's written head invokes, as in `res fast {}` or `fast {}`
     * (`docs/specs/visual-editor-model.md` §9).
     */
    val presetApplied: String? = null,
    /**
     * On an extension that a default or a preset's bundle activates, the source of that activation, by the rule of
     * `docs/specs/visual-editor-model.md` §6.
     */
    val activatedBy: Source? = null,
    /**
     * The preset that [activatedBy] names, as a picker shows it, when a preset made the activation
     * (`docs/specs/visual-editor-model.md` §6).
     */
    val activatedByPreset: PresetChoice? = null,
    /**
     * The preset that the node's value invokes where [presetApplied] does not name it, as a picker shows it, by the
     * rule of `docs/specs/visual-editor-model.md` §9, which names the nodes that have one.
     */
    val invokedPreset: PresetChoice? = null,
) {
    companion object {
        const val ROOT_ID = ""
    }
}

/**
 * One head that a rule in a quotation slot can take, as the head picker offers it
 * (`docs/specs/visual-editor-model.md` §8.1).
 */
data class HeadChoice(
    val kind: HeadKind,
    /** The head that resolves to [qname] and to no other declaration, as [EditOp.head] takes it. */
    val spelling: String,
    val qname: String,
    val displayName: String? = null,
    val summary: String? = null,
)

/**
 * What a rule head names (`docs/specs/visual-editor-model.md` §8.1 and §8.2). Only a [RuleTarget] has the kind
 * `TRAITS`, an intersection, and only a [HeadChoice] the kind `PRESET`.
 */
enum class HeadKind { ROOT, EXTENSION, RECORD, TRAIT, TRAITS, PRESET }

/**
 * A rule's head and what it resolves to (`docs/specs/visual-editor-model.md` §8.2). It has either a [target] or the
 * [problem] that keeps the head from resolving.
 */
data class RuleInfo(
    val head: String,
    val headRange: Range,
    /** The name of the rule, when the rule is a preset. */
    val preset: String? = null,
    val headDisplayName: String? = null,
    val target: RuleTarget? = null,
    val problem: String? = null,
)

/**
 * What a rule head resolves to: the [kind] and the [qname] of a scope (`docs/specs/visual-editor-model.md` §8.2).
 * [via] is the preset that a refined preset head names.
 */
data class RuleTarget(val kind: HeadKind, val qname: String, val via: String? = null)

/**
 * The plane of a list's fold that holds an element: the prepends, the seed or the appends
 * (`docs/specs/composable-defaults-spec.md` §5.1). A bare literal places an element in the seed, and so do the ops
 * `seed`, `reset` and `restrict` (`CompositionOp` in `:xdl-eval`).
 */
enum class Plane { PREPEND, SEED, APPEND }

/**
 * What a [Node] stands for (`docs/specs/visual-editor-model.md` §3). `RULE` is a defaults rule or a preset in a
 * quotation slot (§8.2). `OP` is a container op written in a rule body, or one that a preset contributes to that body
 * (§8.3).
 */
enum class NodeKind { ROOT, PROPERTY, EXTENSION, ELEMENT, ENTRY, RULE, OP }

/**
 * What a list or map node holds: a [VALUE] instance or an [OPS] contribution of a rule body
 * (`docs/specs/visual-editor-model.md` §6).
 */
enum class ContainerShape { VALUE, OPS }

/** The state of a [Node] (`docs/specs/visual-editor-model.md` §4). */
enum class NodeState { SET_HERE, INHERITED, INVALID, NOT_SET, MISSING, CONFLICT, AVAILABLE, ACTIVE, REMOVED }
// endregion

// region Types and controls
/**
 * The declared type of a [Node]: its [label], as `renderTypeName` in `:xdl-eval` writes it, and the [control] of its
 * value (`docs/specs/visual-editor-model.md` §3). [optional] is true for a property declared as `x: T?`. The label has
 * no `?`, which [declared] adds.
 */
data class TypeInfo(val label: String, @StableContract val control: Control, val optional: Boolean = false) {
    val declared: String get() = if (optional) "$label?" else label
}

/** How a client edits a value (`docs/specs/visual-editor-model.md` §5). */
@StableContract
sealed interface Control {
    data object Bool : Control
    data class Number(
        val integral: Boolean,
        val min: Double? = null,
        val max: Double? = null,
        val minInclusive: Boolean = true,
        val maxInclusive: Boolean = true,
        val slider: Boolean = false,
    ) : Control
    @StableContract
    data class Text(
        val symbol: Boolean,
        val pattern: String? = null,
        val minLength: Int? = null,
        val maxLength: Int? = null,
        /**
         * On the text control of a symbol whose value names a JVM class, the classes that a client may offer there
         * (`docs/specs/visual-editor-model.md` §5.1).
         */
        val classRef: ClassRef? = null,
    ) : Control
    data class Choice(val values: List<String>) : Control
    /**
     * The control of a union: one [Branch] for each resolved branch, in resolved order
     * (`docs/specs/visual-editor-edits.md` §6.1).
     */
    data class Union(val branches: List<Branch>) : Control {
        /** One branch of a union (`docs/specs/visual-editor-edits.md` §6.1). */
        data class Branch(
            /** The label of the branch, which [Node.branch] reports and [EditOp.branch] takes. */
            val label: String,
            val displayName: String? = null,
            val summary: String? = null,
            val shape: BranchShape,
            /** For a `LIST` or `MAP` branch, the [ListOf] or [MapOf] control of the branch's value. */
            val control: Control? = null,
        )
    }
    data object Record : Control
    @StableContract
    data class ListOf(val element: Control) : Control
    data class MapOf(val key: Control, val value: Control) : Control
    data object Extension : Control
}

/**
 * The JVM classes that a symbol may name, the `classRef` of `docs/specs/visual-editor-model.md` §5.1, whose `nested`
 * is [nestedAllowed].
 */
data class ClassRef @StableContract constructor(val supertype: String? = null, val nestedAllowed: Boolean = true)

/** The shape of a union branch's value, and of the node after `switchBranch` to the branch. */
enum class BranchShape { RECORD, SCALAR, LIST, MAP }
// endregion

// region Sources, locations and ranges
/**
 * Where a node's value comes from: its [kind], with the [layer], the [preset] and the location [at] of the
 * contribution where they apply (`docs/specs/visual-editor-model.md` §6).
 */
data class Source(
    val kind: SourceKind,
    val layer: String? = null,
    val preset: String? = null,
    val at: Location? = null,
)

/**
 * What contributes a value (`docs/specs/visual-editor-model.md` §6). `CONFIG` is the document of the model, and
 * `COMPOSED` a composition of several contributions.
 */
enum class SourceKind { CONFIG, SCHEMA_DEFAULT, USER_DEFAULT, PRESET, COMPOSED }

data class Location(val document: String, val range: Range)

/**
 * A range of UTF-16 offsets into a document, from [start] to before [end] (`docs/specs/visual-editor-model.md` §3).
 */
data class Range(val start: Int, val end: Int)
// endregion
