package xdl.eval

import xdl.annotations.StableContract
import xdl.data.ast.QualifiedName as ConfigQualifiedName
import xdl.text.renderDouble

/**
 * A node of the effective tree with a source range. A caller can search these nodes for the smallest one that encloses
 * a cursor. [loc] and [endLoc] are offsets in UTF-16 units into the `.xdl` document the node comes from, as
 * [xdl.text.Loc] is. They are `-1` for a node that no source spells, such as a value from a schema default.
 *
 * Deliberate: [EffectiveDefinition] is not a node, since it only wraps the top-level [EffectiveRecord], which has the
 * span of the body. A search starts at [EffectiveDefinition.record].
 */
sealed interface EffectiveNode {
    val loc: Int
    val endLoc: Int
}

/**
 * The effective definition of one configuration: the [root] its top-level body instantiates, and the [record] that
 * evaluation gives the body. Each property of the record carries the provenance of its value.
 */
data class EffectiveDefinition(
    /** The block name of [root], with no package when the head qualifies it. */
    val blockName: String,
    val root: ResolvedRoot,
    @StableContract
    val record: EffectiveRecord,
)

/**
 * A value of the effective tree. Its [type] is the type it resolved to. For example, the value of a union-typed
 * property has the type of its branch. Its cases:
 *
 * - a primitive ([EffectivePrimitive]);
 * - a list or a map, plain or composed ([EffectiveSequence], [EffectiveAssociation]);
 * - a record ([EffectiveRecord]);
 * - a poisoned leaf ([EffectivePoison]);
 * - a quoted rule ([EffectiveDefaultsEntry]);
 * - a container as it is written in the body of a rule ([EffectiveContainerContribution]).
 */
@StableContract
sealed interface EffectiveValue : EffectiveNode {
    val type: ResolvedType
}

// region Container read views
/**
 * A list value, plain ([EffectiveList]) or composed ([EffectiveComposedList]), which a consumer reads through one
 * interface. The interface gives the values of the fold result and who contributed each. A consumer that reads only the
 * result has one case to match. A consumer of the detail of a fold, such as the op of an element, the removed elements
 * or the seal window, matches [EffectiveComposedList].
 *
 * Deliberate: each implementation computes [values] and [origins] on each read, and stores them in no field and no
 * `by lazy`. The evaluator never reads them, and they cost it nothing. A read returns the list of the node, a view that
 * maps it by index, or a constant view. It allocates one object at most, and copies nothing.
 *
 * [values] and [origins] are aligned by index.
 */
@StableContract
sealed interface EffectiveSequence : EffectiveValue {
    /** The values of the elements, in fold order. A removed element is not among them. */
    val values: List<EffectiveValue>

    /**
     * The contributor of each of [values]. A plain [EffectiveList] records no origin for each element, and each of its
     * origins is [CompositionOrigin.Config], as [EffectiveContainerContribution.project] gives each element of one
     * descriptor. The flag `configOriginOnly` of [children] then keeps every element of a plain list.
     *
     * An origin is about an element, not about the property that holds the list. A walker that maps a node to a range
     * in the document skips a ghost ([EffectiveProperty.nameLoc]) as well (`docs/specs/effective-view.md` §8.2).
     */
    val origins: List<CompositionOrigin>
}

/**
 * A map value, plain ([EffectiveMap]) or composed ([EffectiveComposedMap]), which a consumer reads through one
 * interface, as for a list ([EffectiveSequence]). Each implementation computes its views on each read in the same way.
 *
 * [keys], [values] and [origins] are three views aligned by index, with one slot for each entry, in the order of the
 * node. They are not one list of entries, so that a read allocates nothing for each entry, not even a `Pair`.
 */
@StableContract
sealed interface EffectiveAssociation : EffectiveValue {
    /** The key of each entry, a [PoisonedMapEntry] included, whose key resolved and whose value did not. */
    val keys: List<EffectiveValue>

    /**
     * The value of each entry, or null for a [PoisonedMapEntry], whose value did not resolve
     * (`docs/specs/composable-defaults-spec.md` §6.4). The entry keeps its slot in [keys] and [origins], which an
     * absent entry does not have.
     */
    val values: List<EffectiveValue?>

    /**
     * The contributor of each entry's value, or null when the value has no single origin. That is a [CleanMapEntry]
     * whose value is a nested fold (`docs/specs/composable-defaults-spec.md` §6.5), or a [PoisonedMapEntry]. A consumer
     * that filters by origin descends into the value of a null one, and filters the nested level again. Each origin of
     * a plain [EffectiveMap] is [CompositionOrigin.Config], as for [EffectiveSequence.origins].
     */
    val origins: List<CompositionOrigin?>
}

/**
 * A read view of [source], which maps each element by [select] when a caller reads it; see [EffectiveSequence].
 *
 * Deliberate: it is not a copy, so that a view costs one object, whatever the size of [source].
 */
internal class MappedValueView<S, T>(
    private val source: List<S>,
    private val select: (S) -> T,
) : AbstractList<T>() {
    override val size: Int get() = source.size
    override fun get(index: Int): T = select(source[index])
}

/** A read view of [size] slots, each [value]: the origins of a plain container ([EffectiveSequence.origins]). */
internal class ConstantValueView<T>(override val size: Int, private val value: T) : AbstractList<T>() {
    override fun get(index: Int): T {
        if (index < 0 || index >= size) throw IndexOutOfBoundsException("index: $index, size: $size")
        return value
    }
}
// endregion

// region Plain values
@StableContract
data class EffectivePrimitive(
    val value: PrimitiveValue,
    /** A primitive type, or a refinement of one. */
    override val type: ResolvedType,
    override val loc: Int,
    override val endLoc: Int,
) : EffectiveValue

/** The payload of an [EffectivePrimitive], with one case for each primitive type. */
@StableContract
sealed interface PrimitiveValue {
    @StableContract
    data class Bool(val v: Boolean) : PrimitiveValue

    @StableContract
    data class Int(val v: Long) : PrimitiveValue

    @StableContract
    data class Float(val v: Double) : PrimitiveValue

    /** A `String`, with its escapes decoded. */
    @StableContract
    data class Str(val v: String) : PrimitiveValue

    /** A `Symbol`, the text after its `:`. */
    @StableContract
    data class Sym(val v: String) : PrimitiveValue
}

/**
 * A list value with no composition: one literal, or a lone `seed` written in a rule or in the configuration
 * (`docs/specs/composable-defaults-spec.md` §8). A list that a fold composed is an [EffectiveComposedList].
 */
data class EffectiveList(
    val elements: List<EffectiveValue>,
    override val type: ResolvedType,
    override val loc: Int,
    override val endLoc: Int,
) : EffectiveSequence {
    override val values: List<EffectiveValue> get() = elements
    override val origins: List<CompositionOrigin>
        get() = ConstantValueView(elements.size, CompositionOrigin.Config)
}

/**
 * A map value with no composition: one literal, or a lone `seed` written in a rule or in the configuration
 * (`docs/specs/composable-defaults-spec.md` §8). A map that a fold composed is an [EffectiveComposedMap].
 */
@StableContract
data class EffectiveMap(
    val entries: List<EffectiveMapEntry>,
    override val type: ResolvedType,
    override val loc: Int,
    override val endLoc: Int,
) : EffectiveAssociation {
    override val keys: List<EffectiveValue> get() = MappedValueView(entries) { it.key }
    override val values: List<EffectiveValue?> get() = MappedValueView(entries) { it.value }
    override val origins: List<CompositionOrigin?>
        get() = ConstantValueView(entries.size, CompositionOrigin.Config)
}

data class EffectiveMapEntry(
    @StableContract
    val key: EffectiveValue,
    @StableContract
    val value: EffectiveValue,
    override val loc: Int,
    override val endLoc: Int,
) : EffectiveNode
// endregion

// region Composed containers and poisons
/**
 * A container value that a fold composed (`docs/specs/composable-defaults-spec.md` §8). Its cell has more than one
 * contribution point, or one op record that is more than a lone `seed`. Its views, [EffectiveSequence.values] and
 * [EffectiveAssociation.values], give the values after the fold. [loc] and [endLoc] are the range of the value written
 * in the configuration for its property (`docs/specs/effective-view.md` §8.1). For a value nested in a map entry, they
 * are the range of the entry's key. A container leaf of a merged record has none today (§8.1); see the `TODO` at
 * `buildRecordLeafProperty` in `ContainerProjection.kt`.
 *
 * This interface declares the fields of the window and of the configuration's `remove`. They mean the same for a list
 * and a map, and a consumer reads them with one case. The elements, the entries and the removed items have different
 * types for a list and a map, and stay on [EffectiveComposedList] and [EffectiveComposedMap].
 */
sealed interface EffectiveComposition : EffectiveValue {
    /** The points the seals of the fold excluded, or null when they excluded none; see [WindowClip]. */
    val windowClip: WindowClip?

    /**
     * Whether the op record of the configuration names a `remove`. The removed items whose `removedBy` is
     * [CompositionOrigin.Config] are the elements it dropped (`docs/specs/composable-defaults-spec.md` §14).
     */
    val configWroteRemove: Boolean

    /**
     * The start of the last `remove` assignment of the configuration's op record, or `-1` when [configWroteRemove] is
     * false. A list op record can write `remove` more than once, and the removes add up (`parseListOpRecord` in
     * `EvaluatorImpl`). The evaluator records it from the op record it projects, so that a consumer finds the `remove`
     * with no second walk of the document.
     */
    val configRemoveLoc: Int

    /**
     * The exclusive end of the last `remove` assignment of the configuration's op record, or `-1` with
     * [configRemoveLoc].
     */
    val configRemoveEndLoc: Int
}

/**
 * An element of an [EffectiveComposedList] after the fold, with the [provenance] of the point that placed it
 * (`docs/specs/composable-defaults-spec.md` §8).
 */
data class CompositionElement @StableContract constructor(
    val value: EffectiveValue,
    val provenance: ElementProvenance,
)

/**
 * A value that a `remove` of a defaults rule or a preset names, and that no point below the `remove` adds, so that the
 * `remove` drops nothing at this position (`docs/specs/composable-defaults-spec.md` §8). For a map, [value] is the key.
 * A preset's `remove` drops what it meets where the preset is invoked, and drops nothing elsewhere, with no diagnostic
 * (`docs/specs/presets-spec.md` §6.4). The effective definition records it so that tooling can show it.
 */
data class UnmatchedRemove(
    val value: EffectiveValue,
    val removedBy: CompositionOrigin,
)

/** An element that a `remove` dropped from a fold (`docs/specs/composable-defaults-spec.md` §5.1). */
data class RemovedElement @StableContract constructor(
    val value: EffectiveValue,
    val removedBy: CompositionOrigin,
    val addedBy: CompositionOrigin,
)

@StableContract
data class EffectiveComposedList(
    val elements: List<CompositionElement>,
    val removed: List<RemovedElement>,
    override val type: ResolvedType,
    override val loc: Int,
    override val endLoc: Int,
    override val windowClip: WindowClip? = null,
    /**
     * The origin of the lowest-priority `restrict` among the contributions below this document, or null when none of
     * them restricts. A rule of a lower layer is such a contribution. That `restrict` seals the container against what
     * this document adds, also when it clips nothing. [windowClip] reports it only when it clips something. With
     * this field, a reader can show the seal before the document adds an element.
     */
    val sealedBy: CompositionOrigin? = null,
    override val configWroteRemove: Boolean = false,
    override val configRemoveLoc: Int = -1,
    override val configRemoveEndLoc: Int = -1,
    /** The `remove`s of the rules and presets below this document that drop nothing here, in fold order. */
    val unmatchedRemoves: List<UnmatchedRemove> = emptyList(),
) : EffectiveComposition, EffectiveSequence {
    override val values: List<EffectiveValue> get() = MappedValueView(elements) { it.value }
    override val origins: List<CompositionOrigin> get() = MappedValueView(elements) { it.provenance.origin }
}

/**
 * One key of an [EffectiveComposedMap], in the key order of the fold (`docs/specs/composable-defaults-spec.md` §6.1): a
 * [CleanMapEntry] or a [PoisonedMapEntry].
 */
@StableContract
sealed interface MapCompositionEntry {
    val key: EffectiveValue
}

/** An entry of an [EffectiveComposedMap] whose value resolved. */
@StableContract
data class CleanMapEntry(
    override val key: EffectiveValue,
    /**
     * The value of the entry. It can be a nested fold, as for a key of a `[K: [T]]` map whose list composed
     * (`docs/specs/composable-defaults-spec.md` §6.5). Then it has no single origin, and the dump writes the nested
     * fold in place of the origins of the entry (§8).
     */
    val value: EffectiveValue,
    /** The winning contribution, the contribution of highest priority, or null when [value] is a nested fold. */
    val provenance: ElementProvenance?,
    /**
     * Every other mention whose value differs from the winner's, in fold order
     * (`docs/specs/composable-defaults-spec.md` §8). A mention is in at most one of this list and [agrees]. It is empty
     * when [value] is a nested fold, and for a merged `[K: Record]` value, whose leaves carry their own provenance.
     */
    val overrides: List<CompositionOrigin> = emptyList(),
    /**
     * Every other mention whose value is equal to the winner's by V-EQ (`docs/specs/composable-defaults-spec.md` §5.2),
     * in fold order (§8). It is empty when [value] is a nested fold, and for a merged `[K: Record]` value.
     */
    val agrees: List<CompositionOrigin> = emptyList(),
) : MapCompositionEntry

/**
 * How a poison of the effective tree arose (`docs/specs/composable-defaults-spec.md` §6.4). The error the evaluator
 * reports at the poison ends with the advice of the error for the same conflict in a cell. The evaluator selects that
 * end by this kind and not by the detail text. The dump does not write it.
 *
 * - [Precomputed]: the composition found the conflict, such as an incomparable pair. Setting the value resolves it,
 *   and the error ends as `containerPoisonError`'s does.
 * - [StructuralWindowInversion]: a `reset` above a `restrict` in the fold of this value. The error ends as
 *   `containerWindowInversionError`'s does.
 * - [StructuralRestrictCollision]: two ordered `restrict`s with different values. The error ends with the two
 *   resolutions that `containerRestrictCollisionError` names.
 *
 * A `reset` written in the configuration at the value resolves a poison of either structural kind. The projection
 * then folds only that `reset` (`configResetDescriptor` in `ContainerProjection.kt`). Whether it may is
 * open (`docs/specs/composable-defaults-spec.md` §5.4). Any other value written there in the configuration resolves
 * neither.
 */
@StableContract
enum class PoisonKind { Precomputed, StructuralWindowInversion, StructuralRestrictCollision }

/**
 * An entry of an [EffectiveComposedMap] whose value did not resolve, while the other keys compose
 * (`docs/specs/composable-defaults-spec.md` §6.4). The cause is a conflict of `put`s at the key, or a seal
 * conflict in the key's nested value ([kind]). The evaluator reports a located error where a configuration reaches it
 * (§6.4).
 */
@StableContract
data class PoisonedMapEntry(
    override val key: EffectiveValue,
    val contributors: List<PoisonContributor>,
    val detail: String,
    val kind: PoisonKind = PoisonKind.Precomputed,
    /**
     * The [DiagnosticEscapes] tokens that [detail] names, those of the [ContainerPoison.escapes] the entry projects.
     * They are empty for a structural poison, which names none.
     */
    val escapes: List<String> = emptyList(),
) : MapCompositionEntry

/** A key that a `remove` dropped from a fold, as [RemovedElement] is for a list. */
data class RemovedEntry @StableContract constructor(
    val key: EffectiveValue,
    val removedBy: CompositionOrigin,
    val addedBy: CompositionOrigin,
)

@StableContract
data class EffectiveComposedMap(
    val entries: List<MapCompositionEntry>,
    val removed: List<RemovedEntry>,
    override val type: ResolvedType,
    override val loc: Int,
    override val endLoc: Int,
    override val windowClip: WindowClip? = null,
    /** The origin of the `restrict` below this document that seals the map; see [EffectiveComposedList.sealedBy]. */
    val sealedBy: CompositionOrigin? = null,
    override val configWroteRemove: Boolean = false,
    override val configRemoveLoc: Int = -1,
    override val configRemoveEndLoc: Int = -1,
    /** The `remove`s of keys that drop nothing here; see [EffectiveComposedList.unmatchedRemoves]. */
    val unmatchedRemoves: List<UnmatchedRemove> = emptyList(),
) : EffectiveComposition, EffectiveAssociation {
    override val keys: List<EffectiveValue> get() = MappedValueView(entries) { it.key }
    override val values: List<EffectiveValue?>
        get() = MappedValueView(entries) { (it as? CleanMapEntry)?.value }
    override val origins: List<CompositionOrigin?>
        get() = MappedValueView(entries) { (it as? CleanMapEntry)?.provenance?.origin }
}

/**
 * The number of points that the seals of a fold excluded, below and above, with the origin of each seal
 * (`docs/specs/composable-defaults-spec.md` §12.13). It is the window of a [ListFoldResult] or a [MapFoldResult], with
 * origins in place of indices. With it, a reader can show the window from the projected tree, with no second fold.
 *
 * Deliberate: it is the window of the fold at projection ([buildListValue], [buildMapValue]), and not the window of the
 * defaults cell. The fold at projection includes the descriptor of the configuration. A `reset` or a `restrict` of the
 * configuration excludes points only in that fold. The builders that record the window also fold every nested value,
 * so they record it at every depth.
 */
@StableContract
data class WindowClip(
    /**
     * The origin of the `reset` that the fold credits with the floor, or null when no `reset` floored a point. With two
     * incomparable floors it names one of them, and [unobservedBelow] counts the points of both
     * ([FoldWindow.floorIndex]).
     */
    val floorOrigin: CompositionOrigin?,
    /**
     * The number of points that a `reset` floored, each strictly below it in the partial order of the cell
     * (`docs/specs/composable-defaults-spec.md` §12.13).
     */
    val unobservedBelow: Int,
    /** The origin of the `restrict` that the fold credits with the lock, or null when no `restrict` clipped a point. */
    val lockOrigin: CompositionOrigin?,
    /** The number of points that a `restrict` clipped, each strictly above it. */
    val unobservedAbove: Int,
)

/**
 * A leaf of a merged `[K: Record]` value whose value did not resolve (`docs/specs/composable-defaults-spec.md` §6.4).
 * Two incomparable contributions to it disagree, or a nested fold of the leaf poisoned ([kind]). It is a value in an
 * [EffectiveRecord] whose other leaves resolved. A poisoned key of a map is a [PoisonedMapEntry] instead.
 *
 * A reader of the tree finds the conflict in its [contributors] and its [detail], as in every other poison. The
 * evaluator reports a located error when the projection reaches it. [children] gives it none, also when [type] is a
 * container or a record type.
 */
@StableContract
data class EffectivePoison(
    val contributors: List<PoisonContributor>,
    val detail: String,
    override val type: ResolvedType,
    override val loc: Int,
    override val endLoc: Int,
    val kind: PoisonKind = PoisonKind.Precomputed,
    /** The [DiagnosticEscapes] tokens that [detail] names; see [PoisonedMapEntry.escapes]. */
    val escapes: List<String> = emptyList(),
) : EffectiveValue
// endregion

// region Written container contributions
/**
 * A container as it is written in the body of a rule, an op record or a literal, as a descriptor of a fold. It is an
 * input of a fold and not its result. For example, `{ put [groovy: "4.0"] }` is a [MapDescriptor] with no seed and one
 * `put`. Each case pairs a descriptor with a type of its kind, so that the two cannot disagree.
 */
@StableContract
sealed interface ContainerContribution {
    /** The declared type that the evaluator extracted the descriptor against. */
    val type: ResolvedType

    @StableContract
    data class OfList(val descriptor: ListDescriptor, override val type: ResolvedList) : ContainerContribution

    data class OfMap(val descriptor: MapDescriptor, override val type: ResolvedMap) : ContainerContribution
}

/**
 * The value of a container-typed property in a rule's body, as written there: a descriptor and not a
 * value (`docs/specs/composable-defaults-spec.md` §8). It has no elements, since what the container holds depends on
 * what it composes with. A consumer of a value reads the view that [project] builds (§8), not the descriptor.
 *
 * It is only the value of an [EffectiveProperty] in the body of an [EffectiveDefaultsEntry], at any depth. The
 * resolution of a rule builds each level of the body the same way. It is never in an [EffectiveComposition]. A
 * container in a map value of a rule is not one, but a [MapValueContribution.NestedList] or a
 * [MapValueContribution.NestedMap] of the enclosing descriptor.
 *
 * Deliberate: the node does not store the view of [project]. The tree then stays immutable, and the fold, which never
 * projects, does no work for it.
 */
@StableContract
data class EffectiveContainerContribution(
    val contribution: ContainerContribution,
    /**
     * The start of the property's value. [project] gives its node the same range, so that a cursor finds this node and
     * its view at one range.
     */
    override val loc: Int,
    /** The exclusive end of the property's value. */
    override val endLoc: Int,
) : EffectiveValue {
    override val type: ResolvedType get() = contribution.type
}
// endregion

// region Records and properties
/**
 * A record value, with its properties and the extensions activated in it. It is the body of the top-level root, a
 * record at a value position, or the body of an activated extension ([EffectiveExtension.record]).
 */
@StableContract
data class EffectiveRecord(
    /**
     * The properties of the record, in the order of their declaration: those of its body first, then those of each
     * trait, in the order of its `with` clause. The dump writes them in this order.
     */
    val properties: List<EffectiveProperty>,
    val activeExtensions: List<EffectiveExtension>,
    override val type: ResolvedType,
    /**
     * The start of the segment of the head that names the record. It is the block name of a top-level body, such as
     * `javaLib`, or the name of a typed record, such as `Pizza`. For a qualified head, such as `a.javaLib` or
     * `a.Pizza`, it is the last segment, since the qualifier names a package (`docs/specs/defaults-as-typed-data.md`
     * §3.1). For a head that invokes a preset, it is the preset's name. A walker that maps a node to the document reads
     * this segment as the occurrence of the declaration.
     *
     * It is `-1` for an anonymous block, the body of an extension activation included. It is `-1` too for a record that
     * `ContainerProjection` projects as a map value. Otherwise a typed record, qualified or not, never has `-1`, the
     * mark of a ghost ([EffectiveProperty.nameLoc]), which a walker skips. The evaluator reads the head with
     * `NamedBlock.soleName`, not with `simpleName`, which is null for a qualified head.
     */
    val nameLoc: Int,
    /** The exclusive end of the segment of the head that names the record, or `-1` with [nameLoc]. */
    val nameEndLoc: Int,
    /**
     * The start of the span of the record. The span holds its head for a named block, and only its braces for an
     * anonymous one. A record that is the value of a composed map spans the scalar leaves written in the configuration,
     * or its key when there are none. A record that only defaults made present spans the enclosing block.
     */
    override val loc: Int,
    /** The exclusive end of the span of the record. */
    override val endLoc: Int,
) : EffectiveValue

/** A property of a record or of a rule body. */
data class EffectiveProperty(
    @StableContract
    val name: String,
    val type: ResolvedType,
    @StableContract
    val value: EffectiveValue,
    val provenance: Provenance,
    /**
     * The start of the property's name, or for a scalar leaf of a merged `[K: Record]` value, the start of its value.
     * It is `-1` for a ghost, a property with no name in the document (`docs/specs/effective-view.md` §8.2). A leaf of
     * a `[K: Record]` value that one rule's literal supplied with no merge keeps its name range, in that rule's
     * document.
     */
    val nameLoc: Int,
    /** The exclusive end of the property's name, or of the value of such a leaf, or `-1` with [nameLoc]. */
    val nameEndLoc: Int,
) : EffectiveNode {
    override val loc: Int get() = nameLoc
    override val endLoc: Int get() = value.endLoc
}
// endregion

// region Provenance
/**
 * Where an effective value came from: the schema, a rule of the defaults, the configuration, a fold of a container, or
 * an activated preset. The value of the configuration wins over a default of a rule, which wins over the default of the
 * schema.
 */
sealed interface Provenance {
    data object SchemaDefault : Provenance

    /**
     * A rule of the defaults. The dump writes it as `<layer> default for <scope>`
     * (`docs/specs/composable-defaults-spec.md` §8).
     */
    data class UserDefault(
        val source: ScopeKey,
        val documentName: String,
        /** The offset at which the assignment that set the value starts, in [documentName]. */
        val loc: Int,
        /** The exclusive end of the assignment that set the value. */
        val endLoc: Int,
        /** The label of the layer of the winning contribution, for display; see [ResolvedDefault.layer]. */
        val layer: String,
    ) : Provenance

    data object Config : Provenance

    /**
     * The provenance of a property whose value is an [EffectiveComposition] (`docs/specs/composable-defaults-spec.md`
     * §8). It marks only the property, which the dump writes as `(composed)`. Each element carries its own
     * [ElementProvenance].
     */
    data object Composed : Provenance

    /**
     * A value from the layer of an activated preset (`docs/specs/presets-spec.md` §7). Every field but [name] is that
     * of the definition site, as for a [UserDefault]. Navigation then goes to the preset's entry and not to the
     * invocation. The layer of the invoking document orders the composition only, and no label shows it. The dump
     * writes it as `<layer> preset '<name>' for <scope>`.
     */
    data class Preset(
        /** The name of the innermost preset (`docs/specs/presets-spec.md` §14). */
        val name: String,
        val source: ScopeKey,
        val documentName: String,
        val loc: Int,
        val endLoc: Int,
        val layer: String,
    ) : Provenance
}

/**
 * The origin of one element or entry of an [EffectiveComposition] (`docs/specs/composable-defaults-spec.md` §8): the
 * configuration ([Config]) or a rule ([Contribution]). The spec reserves an origin for a schema default, which has no
 * case, since a container has no schema default (§3).
 */
@StableContract
sealed interface CompositionOrigin {
    /**
     * The configuration, whose point has the highest priority (`docs/specs/composable-defaults-spec.md` §2). Each
     * element of the view that [EffectiveContainerContribution.project] builds of a rule's text has it too.
     */
    data object Config : CompositionOrigin

    /**
     * A contribution point of a rule. The dump writes it after an element as `(<documentName>, <layer>)`
     * (`docs/specs/composable-defaults-spec.md` §8).
     */
    @StableContract
    data class Contribution(
        val documentName: String,
        /** The label of the layer of the point. */
        val layer: String,
        val rank: Int,
        /**
         * The target scope of the rule. The projection builds the [Provenance.UserDefault] of a leaf of a merged
         * `[K: Record]` value from it, [loc] and [endLoc], with the label of `docs/specs/composable-defaults-spec.md`
         * §8. For an origin with no scope, see `recordLeafProvenance` in `ContainerProjection.kt`.
         */
        val scope: ScopeKey? = null,
        /** The offset at which the assignment of the point starts, in [documentName]; see [scope]. */
        val loc: Int = -1,
        /** The exclusive end of the assignment of the point. */
        val endLoc: Int = -1,
        /**
         * The innermost preset of the point, which the dump writes after a composed element; see
         * [ResolvedDefault.preset].
         */
        val preset: String? = null,
    ) : CompositionOrigin
}

/**
 * The op that placed an element or an entry of an [EffectiveComposition] (`docs/specs/composable-defaults-spec.md`
 * §5.1). A `reset` or a `restrict` sets the seed, and the seed's elements are [SEED], since only these four ops place
 * an element.
 */
@StableContract
enum class CompositionOp { SEED, PREPEND, APPEND, PUT }

/** The provenance of an element or an entry of an [EffectiveComposition]. */
data class ElementProvenance @StableContract constructor(val origin: CompositionOrigin, val op: CompositionOp)
// endregion

// region Activated extensions and rules
/** An extension that the configuration or a rule activates in a body. */
data class EffectiveExtension(
    val blockName: String,
    @StableContract
    val record: EffectiveRecord,
    /**
     * The start of the block name of the activation, such as `dependencies`, or of the preset's name for an activation
     * by a preset. It is `-1` when only defaults activated the extension, and its [activationOrigins] name the rules.
     */
    val nameLoc: Int,
    /** The exclusive end of that name, or `-1` with [nameLoc]. */
    val nameEndLoc: Int,
    /**
     * Every rule that activated the extension at this position, from the [PathNode.activationOrigins] of every path
     * that reaches the instance (`docs/specs/composable-defaults-spec.md` §7.2). Activation is a union of mentions
     * (§7), so it can list several rules. It is empty when only the configuration activated the extension. The dump
     * does not write it; the effective view does (`docs/specs/effective-view.md` §3.2).
     *
     * TODO: List the rules that also activate the extension when the configuration activates it by invoking a preset
     * headed by the extension. Today the list is empty then.
     */
    val activationOrigins: List<ActivationOrigin> = emptyList(),
) : EffectiveNode {
    override val loc: Int get() = nameLoc
    override val endLoc: Int get() = record.endLoc
}

/**
 * One quoted rule, resolved (`docs/specs/defaults-as-typed-data.md` §3.2): an element of a `[default]`-typed
 * [EffectiveList], or the value of an entry of a `[String: default]`-typed [EffectiveMap]. It is in the tree of its
 * host document, as any value is. It places no value itself. The evaluator places the defaults of its rule where they
 * apply, as ghosts (`docs/specs/effective-view.md` §8.2). A reader of the values of the configuration skips it by its
 * class.
 *
 * The dump writes both [head] and [scope], so that its reader can check that they agree.
 */
@StableContract
data class EffectiveDefaultsEntry(
    /**
     * The scope that [head] resolved to. The two spellings of a root or an extension, such as `javaLib` and
     * `JavaLibrary`, resolve to one [ScopeKey].
     */
    val scope: ScopeKey,
    /**
     * The scope of the evaluation of the body's [properties], for a caller that reads the tree with no registry. It is
     * the rule's scope for a root, an extension or a record. For a trait, it is a carrier of the trait, into which the
     * registry merges the trait's properties. It is null when no scope carries the trait, or all the traits of the
     * intersection.
     */
    val ownerScope: ExtensibleScope?,
    /**
     * The head as written, one [ConfigQualifiedName] for each component of `A & B`, qualified or not. The dump joins it
     * with ` & `.
     *
     * Deliberate: it is a list of names and not a string, so that a caller has the range of each component.
     */
    val head: List<ConfigQualifiedName>,
    val properties: List<EffectiveProperty>,
    override val loc: Int,
    override val endLoc: Int,
    /**
     * The text of the rule's `///` doc comment, as [xdl.data.ast.DocComment.text] holds it, or null when there is none
     * (`docs/specs/xdl-doc-comments.md` §3, `docs/specs/presets-spec.md` §13). For an element of a `[default]` list,
     * the doc is on the rule's [xdl.data.ast.NamedBlock]. For an entry of a `[String: default]` map, the doc is on the
     * map entry. The evaluator copies the doc of the map entry here after the rule resolves (`attachEntryDoc` in
     * `EvaluatorImpl`).
     *
     * The doc takes no part in composition. Two contributions that differ only in their docs agree
     * (`docs/specs/presets-spec.md` §13).
     */
    val doc: String? = null,
) : EffectiveValue {
    override val type: ResolvedType get() = ResolvedDefaultRule

    /** The start of the head as written. [head] is never empty (`NamedBlock` in `:xdl-data`). */
    val headLoc: Int get() = head.first().loc
    val headEndLoc: Int get() = head.last().endLoc
}
// endregion

// region Literal and label rendering
/**
 * The literal of [value] as it is written in the configuration language. It is public so that every module that writes
 * a literal writes it the same way. [renderDouble] writes a float, in plain decimal, which the lexer reads back as a
 * float literal.
 */
fun renderPrimitiveLiteral(value: PrimitiveValue): String = when (value) {
    is PrimitiveValue.Bool -> if (value.v) "true" else "false"
    is PrimitiveValue.Int -> value.v.toString()
    is PrimitiveValue.Float -> renderDouble(value.v)
    is PrimitiveValue.Str -> renderQuotedString(value.v)
    is PrimitiveValue.Sym -> ":" + value.v
}

/**
 * The label of [scope] in a message or a dump. It is public so that every module that labels a scope writes it the
 * same way. It qualifies a member of an intersection only where another member has its simple name
 * (`docs/specs/root-block-names.md` §7).
 */
fun renderScopeLabel(scope: ScopeKey): String = when (scope) {
    is ScopeKey.Root -> "root ${scope.blockName}"
    is ScopeKey.Extension -> "extension ${scope.blockName}"
    is ScopeKey.Trait -> "trait ${renderTraitIntersection(scope.members)}"
    is ScopeKey.Record -> "record ${scope.qname.last}"
}

/** The members of a trait intersection, in the order in which they are written in the head ([TraitMembers]). */
private fun renderTraitIntersection(members: TraitMembers): String {
    val bySimpleName = HashMap<String, Int>(members.size)
    for (qname in members.qnames) bySimpleName[qname.last] = (bySimpleName[qname.last] ?: 0) + 1
    return members.qnames.joinToString(" & ") { if (bySimpleName[it.last]!! > 1) it.toString() else it.last }
}

/**
 * The literal of a schema's [literal], with the escapes and the `:` of [renderPrimitiveLiteral]. It is public so that
 * the messages of this module and of other modules write a literal the same way.
 */
fun renderResolvedLiteral(literal: ResolvedLiteral): String = when (literal) {
    is ResolvedBoolLiteral -> literal.value.toString()
    is ResolvedIntLiteral -> literal.value.toString()
    is ResolvedFloatLiteral -> renderDouble(literal.value)
    is ResolvedStringLiteral -> renderQuotedString(literal.value)
    is ResolvedSymbolLiteral -> ":" + literal.value
}

/**
 * The body of [literal], with no quotes around a string and no `:` before a symbol. It is for a place that writes those
 * itself, such as a choice of a snippet (`${1|…|}`). The did-you-mean of a set membership in `RefinementChecker`
 * matches on it too.
 */
fun renderResolvedLiteralBody(literal: ResolvedLiteral): String = when (literal) {
    is ResolvedBoolLiteral -> literal.value.toString()
    is ResolvedIntLiteral -> literal.value.toString()
    is ResolvedFloatLiteral -> renderDouble(literal.value)
    is ResolvedStringLiteral -> literal.value
    is ResolvedSymbolLiteral -> literal.value
}

private fun renderQuotedString(s: String): String {
    val out = StringBuilder(s.length + 2)
    out.append('"')
    for (c in s) {
        when (c) {
            '\\' -> out.append("\\\\")
            '"' -> out.append("\\\"")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            else -> out.append(c)
        }
    }
    out.append('"')
    return out.toString()
}
// endregion
