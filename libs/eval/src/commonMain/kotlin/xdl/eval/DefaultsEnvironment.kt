package xdl.eval

import xdl.annotations.StableContract
import xdl.data.ast.NamedBlock

/**
 * The rules of one `[default]`-typed property of [documentName], in the order of its list value, as the extraction of
 * rules gives them (`docs/specs/defaults-as-typed-data.md` §4.2). The rules of one input share one [BodyEvaluator] for
 * their resolution, and one drain of its errors. Each error carries [documentName], so that a reader locates it in
 * the source map of its document.
 *
 * [DefaultsRuleResolver] works per rule, not per input.
 */
data class DefaultsInput(val documentName: String, val rules: List<NamedBlock>)

/**
 * The resolution of one defaults cell (`docs/specs/composable-defaults-spec.md` §7.2), as the composition builds it in
 * [PathNode.cells] and the evaluator projects it. Its cases:
 *
 * - [ResolvedDefault], a value to place;
 * - [PoisonedCell], a conflict (`docs/specs/composable-defaults-spec.md` §2);
 * - [ComposedCell], a folded container;
 * - [RecordPresenceCell], a nested record to descend into;
 * - [UnionCell], a union branch.
 */
sealed interface DefaultsCell

// region Scalar cells and poison
/**
 * The default of a scalar or refinement cell. The projection places [value] as it is, with a [Provenance.UserDefault],
 * or a [Provenance.Preset] when [preset] is set.
 */
data class ResolvedDefault(
    /**
     * The value, from one evaluation against the property's declared type, at the rule's resolution
     * (`docs/specs/defaults-as-typed-data.md` §0).
     */
    val value: EffectiveValue,
    val source: ScopeKey,
    val documentName: String,
    /** The offset at which the assignment that set the value starts, in [documentName]. */
    val loc: Int,
    /** The exclusive end of the assignment that set the value. */
    val endLoc: Int,
    /**
     * The label of the layer of the contribution, such as `"settings"`, which the caller of the composition passes.
     * The dump shows it in the label of the default (`docs/specs/composable-defaults-spec.md` §8). This module orders
     * no layers. The activation of a preset compares the label with the layer of the invoking document
     * (`docs/specs/presets-spec.md` §6.3).
     */
    val layer: String,
    /**
     * The name of the innermost preset whose layer placed this default, or null for an ambient rule
     * (`docs/specs/presets-spec.md` §7 and §14). The activation of a preset sets it when the preset's layer wins the
     * cell, only where it is null. With it, the projection builds a [Provenance.Preset] in place of a
     * [Provenance.UserDefault]. [documentName], [loc] and [layer] stay those of the definition site.
     */
    val preset: String? = null,
) : DefaultsCell

/**
 * A scalar, refinement or union cell whose contributions conflict with no winner
 * (`docs/specs/composable-defaults-spec.md` §2 and §12.6). The conflict is between incomparable contributors that
 * disagree, or between two rules of one contributor at one specificity. The poison is data. The cell does not fall back
 * to a lower layer or to the schema default (§2). For an invoked preset that sets the property, see [layer].
 *
 * The composition warns of the cell once, when it builds the environment. The evaluator reports a located error for
 * each configuration that reaches the cell without setting the property, also when the property is optional (§2).
 */
data class PoisonedCell(
    val property: String,
    /** The contributors that disagree, which the error and the warning name. */
    val contributors: List<PoisonContributor>,
    /**
     * Why the cell is poisoned, as the clause that the error and the warning write after the contributors, such as
     * `(defined at the same specificity)`. It is one text, so that the two messages word the conflict the same way.
     */
    val detail: String,
    /**
     * The label of the layer of the contributors, or null when it is not known. The contributors have one layer, since
     * the composition keeps only the highest layer before it looks for a conflict. When an activated preset sets the
     * property, the activation compares this label as it compares [ResolvedDefault.layer] (`docs/specs/presets-spec.md`
     * §6.3). A null label never outranks the preset's layer. An activated preset that sets the property replaces a
     * poisoned cell at any layer today, since the composition leaves this label null.
     */
    val layer: String? = null,
) : DefaultsCell

/**
 * One side of a conflict, as the messages write it. The composition builds it, and this module builds one for a nested
 * structural poison.
 */
data class PoisonContributor @StableContract constructor(
    /**
     * The label the messages write for the side. For a scalar cell and a leaf of a map value, it is the contributor and
     * the value it set, such as `com.example:plugin-a:1.0 = "from-a"`. For a whole container cell, it is only the
     * contributor. Between two rules of one contributor, it names the rule instead, such as `trait Component = true`.
     */
    @StableContract
    val label: String,
    /**
     * The document of the contributing assignment of a rule body, or of the key of a conflicting preset. It is null
     * when no source is known, as for a plugin that ships no source. [relatedLocations] makes the range a related
     * location of a diagnostic, and skips a contributor with no document.
     */
    val documentName: String? = null,
    /**
     * The start of the contributing assignment or preset key, in [documentName], or `-1` when [documentName] is null.
     */
    val loc: Int = -1,
    /** The exclusive end of the contributing assignment or preset key, or `-1` with [loc]. */
    val endLoc: Int = -1,
    /**
     * The value as configuration source, so that a consumer does not parse it out of [label]. It is null except for a
     * value that is one literal. That is a primitive scalar or union value, or the seed of a container contribution
     * that is a lone `seed` ([isLoneSeed]). An op record, such as `{ append [...] }`, is not one literal, and neither
     * is a record.
     */
    val valueLiteral: String? = null,
)
// endregion

// region Contribution origins
/**
 * The provenance of one contribution point of a [ComposedCell], as [ResolvedDefault] carries the provenance of a cell
 * of one value (`docs/specs/composable-defaults-spec.md` §5.1 and §8). Its index in the cell is that of its descriptor;
 * see [ListComposedCell].
 */
data class ContainerOrigin(
    val documentName: String,
    /** The offset at which the assignment of the point starts in the rule's body, in [documentName]. */
    val loc: Int,
    /** The exclusive end of the assignment of the point. */
    val endLoc: Int,
    /** The label of the layer of the point; see [ResolvedDefault.layer]. */
    val layer: String,
    /**
     * The label of the point, by the convention of [PoisonContributor.label]. No value depends on it, and it orders
     * only the presentation of points.
     */
    val label: String,
    /**
     * The specificity rank of the rule (`docs/specs/composable-defaults-spec.md` §2), plus a demotion for each level of
     * path distance between the rule's head and the cell (§7.2). The projection copies it into
     * [CompositionOrigin.Contribution.rank]. The dump does not write it (§8).
     */
    val rank: Int = 0,
    /**
     * The target scope of the rule, as it resolved. A cell of one lone `seed` rule projects as a plain list or map
     * (`docs/specs/composable-defaults-spec.md` §8). The projection builds its [Provenance.UserDefault] with this
     * scope, as for a scalar default.
     */
    val scope: ScopeKey,
    /**
     * The innermost preset of the point; see [ResolvedDefault.preset]. The dump names it after a composed element
     * (`docs/specs/presets-spec.md` §7).
     */
    val preset: String? = null,
    /**
     * The identity of the contributor of the rule. The activation of a preset folds an ambient container cell with the
     * cell of the preset's layer, and rebuilds each point from its origin. Authority orders two points of one layer
     * from two contributors, and reads this identity (`docs/specs/presets-spec.md` §6.3).
     */
    val contributor: String,
    /**
     * Where the point folded, when that differs from its [layer], [contributor] and [rank], or null when it does not,
     * as for an ambient rule. A point that the invocation of a preset placed folds as written at the invocation
     * (`docs/specs/presets-spec.md` §6.3). Its [layer], [contributor] and [rank] keep its definition site, which the
     * origin shows. A later fold of the cell, such as that of an inner invocation over an outer one, ranks the point
     * here.
     */
    val foldedAt: FoldIdentity? = null,
)

/** The layer, contributor and rank at which a point folded ([ContainerOrigin.foldedAt]). */
data class FoldIdentity(val layer: String, val contributor: String, val rank: Int)

/**
 * One rule that activated an extension at one rule path. Activation is presence, a union of mentions
 * (`docs/specs/composable-defaults-spec.md` §7). The composition keeps every rule that activated the extension, in
 * contribution order, and none wins. It is in the payload of the `extension` span of the effective view
 * (`docs/specs/effective-view.md` §4).
 */
data class ActivationOrigin(
    val documentName: String,
    /**
     * The offset at which the activation starts in the rule's body, such as the `dependencies { … }` assignment, in
     * [documentName].
     */
    val loc: Int,
    /** The exclusive end of the activation. */
    val endLoc: Int,
    /** The label of the layer, for display; see [ResolvedDefault.layer]. */
    val layer: String,
)
// endregion

// region Container poison
/**
 * The conflict of a container cell, or of one key of a map cell, as [PoisonedCell] is for a scalar cell. The warning,
 * the error and the dump of a resolution write its [contributors] and its [detail] the same way.
 */
data class ContainerPoison(
    val contributors: List<PoisonContributor>,
    val detail: String,
    /** The document of the warning, that of the second conflicting contribution, as for a [PoisonedCell]. */
    val anchorDocumentName: String,
    /** The offset at which the warning starts, in [anchorDocumentName]. */
    val anchorLoc: Int,
    /** The exclusive end of the range of the warning. */
    val anchorEndLoc: Int,
    /**
     * The [DiagnosticEscapes] tokens that [detail] names, so that a consumer reads them with no parse of the text.
     * They come with the text. They are empty for a structural conflict, a restrict collision or a window inversion,
     * whose text names no escape.
     */
    val escapes: List<String> = emptyList(),
)

/** An order edge of the cycle of a [MapOrderPoison], by which [contributor] orders [before] before [after]. */
data class MapOrderCycleStep(val contributor: PoisonContributor, val before: EffectiveValue, val after: EffectiveValue)

/**
 * A [MapOrderConflict] as a poison of the composition, whose cycle holds the contributors of its order edges
 * (`docs/specs/composable-defaults-spec.md` §6.4). [MapComposedCell.orderPoisons] holds it apart from the conflicts of
 * values, so that a reader of a cell that has both reports both. [renderMapOrderConflict] writes its message.
 */
data class MapOrderPoison(
    /** The steps of the cycle, which chain as the edges of [MapOrderConflict.cycle] do. */
    val cycle: List<MapOrderCycleStep>,
    /**
     * The document of the warning, that of the contribution of the cycle that comes last in canonical order
     * (`docs/specs/composable-defaults-spec.md` §12.11).
     */
    val anchorDocumentName: String,
    /** The offset at which the warning starts, in [anchorDocumentName]. */
    val anchorLoc: Int,
    /** The exclusive end of the range of the warning. */
    val anchorEndLoc: Int,
    /**
     * The path to the map of the conflict, empty for the entry order of the cell. For a nested map value, it holds the
     * keys that lead to that map (`docs/specs/map-ordering-spec.md` §3).
     */
    val path: List<PoisonPathStep> = emptyList(),
)

/**
 * The message of the order conflict [poison] at the map property [prop], in the form of the error of
 * `docs/specs/map-ordering-spec.md` §2. The warning of the composition and the error of the evaluator both
 * write it, so that the two read the same. Each caller adds its code and its range, and the error adds the resolution.
 *
 * Its last line says that the contributors are incomparable. It writes that line for every cycle, also for a cycle
 * through an edge of a contributor strictly above another (`resolveMapEntryOrder` in `ContainerFold.kt`).
 */
fun renderMapOrderConflict(prop: String, poison: MapOrderPoison): String {
    fun key(value: EffectiveValue): String = (value as? EffectivePrimitive)?.let { renderPrimitiveLiteral(it.value) } ?: value.toString()
    val summary = buildString {
        append(key(poison.cycle.first().before))
        for (step in poison.cycle) append(" → ").append(key(step.after))
    }
    val constraints = poison.cycle.joinToString("\n") { "  ${it.contributor.label} requires ${key(it.before)} before ${key(it.after)}" }
    val where = "map '$prop'" + renderPoisonPath(poison.path)
    return "$where has no defined entry order: $summary forms a cycle:\n$constraints\n" +
        "the contributors are incomparable (same layer, no dependency edge between them)"
}

/**
 * One step of the path of a [LeafPoison] into a `[K: V]` value: a map [Key] or a record [Leaf]
 * (`docs/specs/composable-defaults-spec.md` §6.4). The poison of a whole value, such as the value of a key of a
 * `[K: Int]` map, has a single step, `[Key(k)]`. A leaf of a `[K: Record]` value has `[Key(k), Leaf(name)]`, and a
 * deeper value has more steps. A reader compares a path by [poisonPathKey], not by `==`, since a [Key] holds the key
 * with its range.
 */
sealed interface PoisonPathStep {
    data class Key(val key: EffectiveValue) : PoisonPathStep

    data class Leaf(val name: String) : PoisonPathStep
}

/** The comparison key of a poison path, without the ranges of its keys, so that two mentions of one key are equal. */
fun List<PoisonPathStep>.poisonPathKey(): List<Any> = map { step ->
    when (step) {
        is PoisonPathStep.Key -> valueKey(step.key)
        is PoisonPathStep.Leaf -> step.name
    }
}

/**
 * The suffix that names the conflicting leaf in a message, such as ` key "k" leaf 'name'`. The warning of the
 * composition and the error of the evaluator both write it, so that the two read the same.
 */
fun renderPoisonPath(path: List<PoisonPathStep>): String = path.joinToString("") { step ->
    when (step) {
        is PoisonPathStep.Key -> " key ${(step.key as? EffectivePrimitive)?.let { renderPrimitiveLiteral(it.value) } ?: step.key}"
        is PoisonPathStep.Leaf -> " leaf '${step.name}'"
    }
}

/**
 * The conflict at one leaf of a `[K: V]` cell, which [path] locates (`docs/specs/composable-defaults-spec.md` §6.4).
 * The other keys and leaves of the cell still compose; see [MapComposedCell]. The poison of a key's whole value is a
 * [LeafPoison] whose path is one [PoisonPathStep.Key].
 */
data class LeafPoison(val path: List<PoisonPathStep>, val poison: ContainerPoison)
// endregion

// region Composed cells
/**
 * A `[T]` or `[K: V]` cell, whose contributions the container algebra folds, and which no contribution replaces as a
 * whole (`docs/specs/composable-defaults-spec.md` §5 and §6). The composition computes every field, and this module
 * holds the type and the pure fold that the composition calls (§2).
 */
sealed interface ComposedCell : DefaultsCell

/** See `docs/specs/composable-defaults-spec.md` §5.1. */
data class ListComposedCell(
    /**
     * The origins of the contribution points of the cell, in fold order, from the lowest priority to the highest. The
     * `originIndex` of an element indexes it and [descriptors] (`docs/specs/composable-defaults-spec.md` §5.1). It is
     * empty when [cellPoison] is set.
     */
    val origins: List<ContainerOrigin>,
    /**
     * The descriptors of the contribution points, in the order of [origins]. It is empty when [cellPoison] is set.
     *
     * The cell holds them beside [fold], so that a reader of the op of each point does not resolve the cell again. The
     * projection folds them again, with the descriptor of the configuration.
     */
    val descriptors: List<ListDescriptor>,
    /**
     * The result of [foldList] over [descriptors]. It is [ListFoldResult.POISONED] or
     * [ListFoldResult.RESTRICT_COLLISION] when [cellPoison] is set.
     */
    val fold: ListFoldResult,
    /**
     * The poison of the cell, or null. It is one of (`docs/specs/composable-defaults-spec.md` §5.4):
     *
     * - a conflict of seeds or of seals;
     * - a conflict on a sticky plane;
     * - a structural poison that [foldList] finds.
     */
    val cellPoison: ContainerPoison?,
    /**
     * The partial order of the points of the cell. `reachableBelow[i]` holds every index strictly below `i`. The order
     * is by layer, then authority, then the plane of the point (`docs/specs/presets-spec.md` §17.2), then rank within
     * one contributor (`docs/specs/composable-defaults-spec.md` §12.7). An index before `i` in the linearized fold
     * order is not always below `i` here. Its indices are those of [descriptors]. The pairs above and the incomparable
     * pairs follow from it.
     *
     * A `remove` drops only elements of the points below it (§12.7), and a seal excludes only the points it reaches
     * (§12.13). These two read the order. It is null, and the fold reads index order, when [consultsReaches] (for a
     * map, [consultsReachesMap]) is false. It is null too for a cell with no partial order, such as a poisoned cell.
     *
     * Its name and its gate follow these two readers, but it holds every pair of the strict order.
     */
    val reachableBelow: List<List<Int>>? = null,
    /**
     * The origins of the points from which the composition derived [cellPoison], or none when the cell has no poison.
     * [origins] and [descriptors] are empty when [cellPoison] is set. The activation of a preset folds these points
     * again with its own, so that the poison stays where the preset is invoked (`docs/specs/presets-spec.md` §6.3).
     */
    val poisonedOrigins: List<ContainerOrigin> = emptyList(),
    /** The descriptors of the points of [poisonedOrigins], one for each origin. */
    val poisonedDescriptors: List<ListDescriptor> = emptyList(),
) : ComposedCell

/** A `[K: V]` cell, with the fields of [ListComposedCell] for a map. */
data class MapComposedCell(
    val origins: List<ContainerOrigin>,
    val descriptors: List<MapDescriptor>,
    /**
     * The result of [foldMap] over [descriptors], as [ListComposedCell.fold] is for a list. It holds every key.
     *
     * Deliberate: it keeps a key whose value has a conflict, rather than dropping it, since the value's other leaves
     * still compose (`docs/specs/composable-defaults-spec.md` §6.4).
     */
    val fold: MapFoldResult,
    val cellPoison: ContainerPoison?,
    /**
     * The conflicts at the leaves of the cell (`docs/specs/composable-defaults-spec.md` §6.4). A [LeafPoison]
     * locates the leaf of its key's value in [fold]. The projection and the renderers mark that leaf as poisoned.
     */
    val leafPoisons: List<LeafPoison> = emptyList(),
    /**
     * The partial order of the points of the cell; see [ListComposedCell.reachableBelow]. The merge of the entry
     * orders reads it too (`docs/specs/map-ordering-spec.md` §1).
     */
    val reachableBelow: List<List<Int>>? = null,
    /**
     * The order conflicts ([MapOrderPoison]) of the cell and of its nested map values, at most one for each map.
     * The conflict of the cell has an empty [MapOrderPoison.path]. The fold of a map with a conflict keeps its entries,
     * in a fallback order ([MapFoldResult.orderConflict]). A configuration can resolve each conflict
     * (`docs/specs/map-ordering-spec.md` §3). Today the composition collects no conflict of a map in a record leaf of a
     * map value. Nor does it collect one below a nested map that has a conflict.
     */
    val orderPoisons: List<MapOrderPoison> = emptyList(),
    /** The same as [ListComposedCell.poisonedOrigins], for a map. */
    val poisonedOrigins: List<ContainerOrigin> = emptyList(),
    val poisonedDescriptors: List<MapDescriptor> = emptyList(),
) : ComposedCell
// endregion

// region Presence and union cells
/**
 * The presence of a record-typed property with a nested body written in a rule, such as `r` in `T { r { … } }`
 * (`docs/specs/composable-defaults-spec.md` §7). The evaluator descends into the record and merges the leaves that
 * reach it, also when the property is not written in the configuration. The leaves are cells one step deeper, at
 * `(T, [r:R])` (§7.2). This cell holds only the presence, and the provenance of the winning mention for the property's
 * line of the dump, such as `(settings default for root t)`.
 *
 * Presence is a union of mentions and never poisons; only a leaf does. The evaluator does not descend into a
 * self-referential record type that is not written in the configuration (§7.2).
 */
data class RecordPresenceCell(
    val source: ScopeKey,
    val documentName: String,
    /** The offset at which the winning mention, the assignment of the nested body, starts in [documentName]. */
    val loc: Int,
    /** The exclusive end of the winning mention. */
    val endLoc: Int,
    /** The label of the layer of the winning mention; see [ResolvedDefault.layer]. */
    val layer: String,
    /** The innermost preset of the winning mention; see [ResolvedDefault.preset]. */
    val preset: String? = null,
) : DefaultsCell

/**
 * The default of a union-typed property: the [branch] that wins across contributors
 * (`docs/specs/composable-defaults-spec.md` §7). A record branch is written in a rule as `u R { … }`, or `u { … }`
 * when the keys of the body match only one branch. Its leaves are one step deeper, at the step `u:R` (§7.2). An
 * anonymous body whose keys match several branches is an error at the rule. A scalar or refinement branch, such as `u
 * 5`, places its [scalarValue].
 *
 * Contributions on one branch merge. Between two branches, the higher one wins when the two are comparable. When they
 * are incomparable, the cell is a [PoisonedCell], since the branch is the value they disagree on.
 */
data class UnionCell(
    val branch: ResolvedType,
    /**
     * The value of a scalar, refinement, list or map [branch], or null for a record branch, whose leaves have their own
     * cells. The composition resolves it by the agreement rule of a scalar cell.
     */
    val scalarValue: EffectiveValue?,
    /** The scope key of the rule of the winning contribution. */
    val source: ScopeKey,
    /** The document of the rule of the winning contribution. */
    val documentName: String,
    /** The offset at which the winning contribution, the assignment of the property, starts in [documentName]. */
    val loc: Int,
    /** The exclusive end of the winning contribution. */
    val endLoc: Int,
    /** The label of the layer of the winning contribution; see [ResolvedDefault.layer]. */
    val layer: String,
    /** The innermost preset of the winning contribution; see [ResolvedDefault.preset]. */
    val preset: String? = null,
) : DefaultsCell
// endregion

// region Rule-path trie
/**
 * One node of the rule-path trie of a [DefaultsEnvironment], the resolved form of one `(head, path)` position
 * (`docs/specs/composable-defaults-spec.md` §7.2). The head is the scope of the trie's root, and the path is the [step]
 * of each node from that root down to this one.
 */
class PathNode internal constructor(
    /** The step into this node, or null at a root, the body of the head. */
    val step: Step?,
    /**
     * The cells of this body, by property. The composition closes them over every path that reaches the body from a
     * nearer head, each with a demotion by its distance ([ActivationPath.properSuffixes]). A reader takes the cells of
     * the node of the farthest head that reaches the body, by reference, and merges nothing.
     *
     * [DefaultsEnvironment] takes the cells as given. A node that it adds on the way to a deeper path has no cells.
     */
    val cells: Map<String, DefaultsCell>,
    /**
     * The rules that activated the extension whose body this node is, or none when no rule activated it. Activation is
     * a union of mentions (`docs/specs/composable-defaults-spec.md` §7). A node can have origins and no cells, for an
     * activation with an empty body. It can have cells and no origins, for the type-scoped defaults of an extension,
     * which do not activate it.
     */
    val activationOrigins: List<ActivationOrigin>,
    /**
     * The nodes one step deeper.
     *
     * Deliberate: a list, not a map keyed by [Step], so that [child] allocates no key. The evaluator calls [child] for
     * each of its cursors at each body it enters, and for each applicable extension.
     */
    val children: List<PathNode>,
    /**
     * The presets applied at the path of this node, by name ([AppliedPreset]). It is a fact of the position and not of
     * a leaf, since a preset counts as applied also where its cells add nothing. The evaluator reads it to compose an
     * invocation of a preset applied there already, and to warn when a configuration names the position less
     * specifically (`docs/specs/presets-spec.md` §6.4). As [activationOrigins], it is at its own path and not closed
     * over the suffixes, and a reader takes its union over the heads that reach a position.
     */
    val appliedPresets: Map<String, AppliedPreset> = emptyMap(),
) {
    /** The child whose step has [name] and [scope], or null; see [children]. */
    fun child(name: String, scope: ExtensibleScope): PathNode? {
        for (i in children.indices) {
            val c = children[i]
            val s = c.step ?: continue
            if (s.name == name && s.scope == scope) return c
        }
        return null
    }
}

/**
 * User defaults, resolved and frozen: a trie of [PathNode]s, with a root for each head
 * (`docs/specs/composable-defaults-spec.md` §7.2). The trie keys each cell by the rule path at which it is written in a
 * rule. The composition builds it from the rules of the contributors, against a frozen [SchemaRegistry], and the
 * evaluator projects it.
 *
 * The evaluator places a default between the schema default and the configuration's value. It walks the trie beside its
 * descent, with a node for each ancestor head that reaches the body. The node of the farthest such head has every cell
 * that reaches the body ([PathNode.cells]).
 *
 * The resolution of the heads of the rules comes before the build of the environment
 * (`docs/specs/defaults-as-typed-data.md` §3.1). A head that matches several declarations has an error in [errors], and
 * resolves to none of them.
 *
 * [activationOriginsByPath] holds the paths at which a rule activated an extension, each with the [ActivationOrigin] of
 * every rule that did. A key is the path of the activation's body, whose last step is the block name and the
 * extension. It is apart from [cellsByPath], since an activation has no value, and a rule can activate a body with no
 * cells.
 *
 * It is immutable, as [SchemaRegistry] is. The evaluations of several configurations read one environment in parallel.
 *
 * Deliberate: the constructor computes every derived field, and none is lazy. The readers of an environment coordinate
 * only through the publication of final fields.
 */
class DefaultsEnvironment internal constructor(
    cellsByPath: Map<ActivationPath, Map<String, DefaultsCell>>,
    /**
     * The C-DEFAULT errors of the build (`docs/specs/defaults-as-typed-data.md` §0), such as an unknown or ambiguous
     * rule head or an unknown property. They stand whatever configuration the evaluator evaluates. A conflict is not
     * among them. It is a poisoned cell in the trie, with an entry in [warnings], and an error only where a
     * configuration reaches it.
     */
    @StableContract
    val errors: List<EvalError>,
    /**
     * The warnings of the build. They include a warning for each poisoned cell, whether or not a configuration reaches
     * the cell (`docs/specs/composable-defaults-spec.md` §2). They are data, which the caller of the composition
     * reports.
     */
    @StableContract
    val warnings: List<RegistryWarning> = emptyList(),
    activationOriginsByPath: Map<ActivationPath, List<ActivationOrigin>> = emptyMap(),
    /** The applied presets of each path; see [PathNode.appliedPresets]. */
    appliedPresetsByPath: Map<ActivationPath, Map<String, AppliedPreset>> = emptyMap(),
) {
    /** The root of each head, from which the evaluator walks. */
    private val rootNodes: Map<ExtensibleScope, PathNode>

    /** Every node by its path, which [paths] and [nodes] enumerate. */
    private val nodesByPath: Map<ActivationPath, PathNode>

    /** The type-scoped cells of each head that has any, which [entries] and [forScope] return. */
    private val rootCells: Map<ExtensibleScope, Map<String, DefaultsCell>>

    init {
        // This block makes a node for every prefix of every key, since a reader walks the trie one step at a time.
        val roots = LinkedHashMap<ExtensibleScope, MutableNode>()
        fun nodeFor(path: ActivationPath): MutableNode {
            var node = roots.getOrPut(path.head) { MutableNode(null) }
            for (step in path.steps) node = node.children.getOrPut(step) { MutableNode(step) }
            return node
        }
        for ((path, cells) in cellsByPath) nodeFor(path).cells = cells
        for ((path, origins) in activationOriginsByPath) nodeFor(path).origins = origins
        for ((path, applied) in appliedPresetsByPath) if (applied.isNotEmpty()) nodeFor(path).applied = applied

        val flat = LinkedHashMap<ActivationPath, PathNode>()
        val frozenRoots = LinkedHashMap<ExtensibleScope, PathNode>()
        val cellsOnly = LinkedHashMap<ExtensibleScope, Map<String, DefaultsCell>>()
        for ((head, mutable) in roots) {
            val frozen = mutable.freeze(ActivationPath.of(head), flat)
            frozenRoots[head] = frozen
            if (frozen.cells.isNotEmpty()) cellsOnly[head] = frozen.cells
        }
        rootNodes = frozenRoots
        nodesByPath = flat
        rootCells = cellsOnly
    }

    private class MutableNode(val step: Step?) {
        var cells: Map<String, DefaultsCell> = emptyMap()
        var origins: List<ActivationOrigin> = emptyList()
        var applied: Map<String, AppliedPreset> = emptyMap()
        val children = LinkedHashMap<Step, MutableNode>()

        fun freeze(path: ActivationPath, flat: MutableMap<ActivationPath, PathNode>): PathNode {
            val frozenChildren: List<PathNode> = if (children.isEmpty()) {
                emptyList()
            } else {
                val out = ArrayList<PathNode>(children.size)
                for ((childStep, child) in children) out += child.freeze(path + childStep, flat)
                out
            }
            val node = PathNode(step, cells, origins, frozenChildren, applied)
            flat[path] = node
            return node
        }
    }

    /**
     * The cells at the type-scoped path of [scope], which the rules with the head [scope] wrote. It is the read of a
     * caller with no position. A cell at a deeper key belongs to a position, which [cellsReaching] reads.
     */
    fun forScope(scope: ExtensibleScope): Map<String, DefaultsCell> = rootCells[scope] ?: emptyMap()

    /**
     * The root node of the head [scope], or null when the trie keys nothing under it. The evaluator starts a cursor at
     * it when it enters a body of [scope].
     */
    fun root(scope: ExtensibleScope): PathNode? = rootNodes[scope]

    fun nodeAt(path: ActivationPath): PathNode? = nodesByPath[path]

    /**
     * The cells of the node at [path], or none. When [path] runs from the farthest head that reaches a body to that
     * body, they are every cell that reaches it ([PathNode.cells]).
     */
    fun cellsAt(path: ActivationPath): Map<String, DefaultsCell> = nodesByPath[path]?.cells ?: emptyMap()

    /**
     * Every cell that reaches a body whose chain is [head] followed by [steps]
     * (`docs/specs/composable-defaults-spec.md` §7.2). The candidate heads are [head] and the scope of each step, from
     * [head] to the scope of the body, each with the steps after it. The first candidate that has a node gives the
     * answer, its cells by reference, which are complete ([PathNode.cells]). The result is empty when no candidate has
     * a node.
     *
     * It is the read of a caller that has a position but not the descent, and caches nothing (§7.2). Its work is at
     * most `steps.size²` child probes. The evaluator does not call it.
     *
     * [cellsAt] answers another question, the cells of the node at one path. It is empty at a path with no node, also
     * when a head above the path reaches there.
     */
    fun cellsReaching(head: ExtensibleScope, steps: List<Step>): Map<String, DefaultsCell> {
        for (k in 0..steps.size) {
            val ancestor = if (k == 0) head else steps[k - 1].scope
            nodeFrom(ancestor, steps, k)?.let { return it.cells }
        }
        return emptyMap()
    }

    fun cellsReaching(path: ActivationPath): Map<String, DefaultsCell> = cellsReaching(path.head, path.steps)

    /**
     * The node that the steps from index [from] on reach from the root of [ancestor]. It is null when a node on the way
     * is missing, that is, when [ancestor] does not reach the body.
     */
    private fun nodeFrom(ancestor: ExtensibleScope, steps: List<Step>, from: Int): PathNode? {
        var node = rootNodes[ancestor] ?: return null
        for (i in from until steps.size) node = node.child(steps[i].name, steps[i].scope) ?: return null
        return node
    }

    /** The presets applied at [path] and at no other path ([PathNode.appliedPresets]). */
    fun appliedPresetsAt(path: ActivationPath): Map<String, AppliedPreset> = nodesByPath[path]?.appliedPresets ?: emptyMap()

    /**
     * Every position at which a preset is applied, with the presets applied there. A caller that folds or re-roots an
     * environment carries them along, as it carries the activation origins.
     */
    fun appliedPresetsByPath(): Map<ActivationPath, Map<String, AppliedPreset>> {
        val out = LinkedHashMap<ActivationPath, Map<String, AppliedPreset>>()
        for ((path, node) in nodesByPath) if (node.appliedPresets.isNotEmpty()) out[path] = node.appliedPresets
        return out
    }

    /**
     * This environment with its applied presets replaced by [applied], its cells, origins and diagnostics kept.
     */
    fun withAppliedPresets(applied: Map<ActivationPath, Map<String, AppliedPreset>>): DefaultsEnvironment {
        val cells = LinkedHashMap<ActivationPath, Map<String, DefaultsCell>>(nodesByPath.size)
        val origins = LinkedHashMap<ActivationPath, List<ActivationOrigin>>()
        for ((path, node) in nodesByPath) {
            if (node.cells.isNotEmpty()) cells[path] = node.cells
            if (node.activationOrigins.isNotEmpty()) origins[path] = node.activationOrigins
        }
        return DefaultsEnvironment(cells, errors, warnings, origins, applied)
    }

    /**
     * The rules that activated the extension whose body is at [path], in contribution order, or none when no rule
     * activated it there.
     */
    fun activationOriginsAt(path: ActivationPath): List<ActivationOrigin> =
        nodesByPath[path]?.activationOrigins ?: emptyList()

    /**
     * The path of every node, the roots and the nodes on the way to a deeper path included. It is for a caller that
     * merges two environments, as an activated preset does (`docs/specs/presets-spec.md` §6.3). The set holds every
     * prefix of each of its paths.
     */
    fun paths(): Set<ActivationPath> = nodesByPath.keys

    /** Every node by its path; see [paths]. */
    fun nodes(): Map<ActivationPath, PathNode> = nodesByPath

    /**
     * This environment with [extraErrors] and [extraWarnings] after its own, or this environment when both are empty.
     * It is for diagnostics that a caller computes after the cells, such as those of the preset table
     * (`docs/specs/presets-spec.md` §5.1).
     */
    fun withExtraDiagnostics(extraErrors: List<EvalError>, extraWarnings: List<RegistryWarning>): DefaultsEnvironment {
        if (extraErrors.isEmpty() && extraWarnings.isEmpty()) return this
        val cells = LinkedHashMap<ActivationPath, Map<String, DefaultsCell>>(nodesByPath.size)
        val origins = LinkedHashMap<ActivationPath, List<ActivationOrigin>>()
        for ((path, node) in nodesByPath) {
            if (node.cells.isNotEmpty()) cells[path] = node.cells
            if (node.activationOrigins.isNotEmpty()) origins[path] = node.activationOrigins
        }
        return DefaultsEnvironment(cells, errors + extraErrors, warnings + extraWarnings, origins, appliedPresetsByPath())
    }

    /**
     * Whether the environment has no node. The test counts nodes, not cells, since a rule that only activates an
     * extension adds a node with no cell. When it is true, the evaluator looks up no defaults.
     */
    val isEmpty: Boolean get() = nodesByPath.isEmpty()

    /**
     * The type-scoped cells of each head, by property, which a caller can read with no configuration. A cell at a
     * longer path belongs to a position, which [nodes] gives.
     */
    fun entries(): Map<ExtensibleScope, Map<String, DefaultsCell>> = rootCells

    companion object {
        @StableContract
        val EMPTY = DefaultsEnvironment(emptyMap(), emptyList(), emptyList(), emptyMap())

        /**
         * An environment with type-scoped paths only, from the cells of each head in [byScope], which [forScope] reads
         * back. For any path, see [ofPaths].
         */
        fun of(
            byScope: Map<ExtensibleScope, Map<String, DefaultsCell>>,
            errors: List<EvalError>,
            warnings: List<RegistryWarning> = emptyList(),
        ): DefaultsEnvironment =
            DefaultsEnvironment(byScope.mapKeys { (scope, _) -> ActivationPath.of(scope) }, errors, warnings, emptyMap())

        /**
         * The environment of [cells], by rule path, and of the bodies in which a rule activated an extension,
         * [activationOrigins]. It is the factory for other modules, since the constructor is internal to this module.
         */
        fun ofPaths(
            cells: Map<ActivationPath, Map<String, DefaultsCell>>,
            errors: List<EvalError>,
            warnings: List<RegistryWarning> = emptyList(),
            activationOrigins: Map<ActivationPath, List<ActivationOrigin>> = emptyMap(),
            appliedPresets: Map<ActivationPath, Map<String, AppliedPreset>> = emptyMap(),
        ): DefaultsEnvironment = DefaultsEnvironment(cells, errors, warnings, activationOrigins, appliedPresets)
    }
}

/**
 * One preset applied at a position ([PathNode.appliedPresets]). [by] is the preset that applied it there, or null at
 * the root of the preset itself.
 *
 * [depth] ranks the presets applied at one position, and the lower depth ranks above. Within one contributor's preset,
 * it counts the refining heads that the preset came through (`docs/specs/presets-spec.md` §17.3). An invocation gives
 * every preset applied before it a depth past those of its own, since the innermost activation wins (§6.4).
 *
 * [via] is the preset whose invocation brought the mark, or null inside a composed preset. The warning
 * [DiagnosticCodes.W_PRESET_RESPECIFIED] reads it, to say whether an inner invocation or a refinement put one preset
 * above another.
 */
data class AppliedPreset(val by: String?, val depth: Int = 0, val via: String? = null) {
    /**
     * Whether this mark is kept over [other], when two routes mark one preset at one position. The mark of the lower
     * depth is kept, and at one depth the mark that names its applier.
     */
    fun preferredOver(other: AppliedPreset): Boolean =
        depth < other.depth || (depth == other.depth && by != null && other.by == null)
}

// endregion
