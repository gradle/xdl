package xdl.defaults

import xdl.annotations.StableContract
import xdl.eval.ActivationOrigin
import xdl.eval.ActivationPath
import xdl.eval.AppliedPreset
import xdl.eval.ComposedCell
import xdl.eval.ContainerOrigin
import xdl.eval.DefaultsCell
import xdl.eval.DefaultsEnvironment
import xdl.eval.ExtensibleScope
import xdl.eval.ListComposedCell
import xdl.eval.ListDescriptor
import xdl.eval.MapComposedCell
import xdl.eval.MapDescriptor
import xdl.eval.NoPresets
import xdl.eval.FoldIdentity
import xdl.eval.PoisonedCell
import xdl.eval.PresetResolution
import xdl.eval.PresetResolver
import xdl.eval.RecordPresenceCell
import xdl.eval.ResolvedDefault
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRoot
import xdl.eval.UnionCell
import xdl.eval.kindLabel

/**
 * The resolver of the presets of this resolution, which a caller of the evaluator passes to it so that a configuration
 * invokes them. It is public, so that a module that evaluates configurations builds the resolver off its
 * [DefaultsResolution].
 *
 * [invokingLayer] is the label of the layer of the document in which the invocations are written, such as `"settings"`
 * for the settings document (`docs/specs/presets-spec.md` §6.3). It is a label of [DefaultsResolution.layers]. With
 * another label, the preset's layer wins each cell that is not a container cell, whatever the ambient cell's layer. The
 * re-fold of a container cell then throws `IllegalStateException`.
 *
 * [invokingContributor] is the contributor of that document. The points of the container cells of an invoked preset
 * take it, so that they rank against the rules of that document by rank (§6.3).
 *
 * Building a resolver merges nothing. A resolver merges a name over the ambient environment at its first invocation,
 * and later invocations over that environment read that merge ([PresetActivation.mergedByName]).
 */
@StableContract
fun DefaultsResolution.presetResolver(
    invokingLayer: String,
    invokingContributor: ContributorId = ContributorId(invokingLayer),
): PresetResolver =
    presetResolverFor(presets, environment, layers, authority, invokingLayer, invokingContributor)

/**
 * The resolver of [DefaultsResolution.presetResolver], from the parts of a resolution. [PresetComposer.compose] calls
 * it with the table of the names composed so far.
 *
 * Deliberate: it takes the parts, and not a [DefaultsResolution], whose rule resolver the composition does not have.
 * The resolver reads no rule resolver, and a [DefaultsResolution] built there would take a placeholder.
 */
internal fun presetResolverFor(
    presets: PresetTable,
    environment: DefaultsEnvironment,
    layers: Layers,
    authority: AuthorityOrder,
    invokingLayer: String,
    invokingContributor: ContributorId?,
): PresetResolver {
    if (presets.isEmpty) return NoPresets
    return PresetActivation(presets, environment, layers, authority, invokingLayer, invokingContributor)
}

/**
 * The [PresetResolver] of one preset table, which [presetResolverFor] builds. It resolves a name to its [PresetLayer],
 * and merges the layer's cells over an environment at the layer of the invoking document, [invokingLayer]
 * (`docs/specs/presets-spec.md` §6.3).
 *
 * The evaluator calls it at each invocation in a configuration. The merge of a nested invocation is over the
 * environment of the outer one, which the evaluator passes as `current` ([PresetResolver.resolveValue]). The
 * composition of the table builds one with an empty [environment] for the references in the rules.
 */
private class PresetActivation(
    private val presets: PresetTable,
    /** The ambient environment. */
    private val environment: DefaultsEnvironment,
    /** The layers of the composition that built the table. */
    private val layers: Layers,
    /** The authority order of the composition that built the table. */
    private val authority: AuthorityOrder,
    private val invokingLayer: String,
    /**
     * The contributor of the invoking document, which the points of the container cells of an invoked preset take
     * ([activationPoint]). They then rank against the rules of that document by rank, and not by authority
     * (`docs/specs/presets-spec.md` §6.3). With null, each point keeps its contributor, for the resolver of the
     * composition of the table ([PresetComposer.compose]).
     */
    private val invokingContributor: ContributorId?,
) : PresetResolver {
    /**
     * The merge of each name over [environment], which the first invocation of the name over [environment] builds. It
     * holds no merge over another base, such as the view of an outer invocation, since its key is the name only. A
     * merge never changes after [mergedEnvironment] builds it. Two evaluations that race on `getOrPut` each build a
     * merge of the same cells, and neither reads a partial one.
     */
    private val mergedByName = threadSafeMapOf<String, DefaultsEnvironment>()

    // region Table lookup
    override fun topLevelNames(): List<String> = namesWhere { it is ResolvedRoot }

    override fun valueNames(): List<String> = namesWhere { it is ResolvedRecord }

    override fun activationNames(): List<String> = namesWhere { it is ResolvedExtension }

    private inline fun namesWhere(predicate: (ExtensibleScope) -> Boolean): List<String> =
        presets.entries().values
            .filterIsInstance<PresetLayer>()
            .filter { predicate(it.scope) }
            .map { it.name }

    override fun resolveTopLevel(name: String): PresetResolution? =
        resolvePositional(name, environment) { it is ResolvedRoot }

    override fun resolveValue(name: String, current: DefaultsEnvironment): PresetResolution? =
        resolvePositional(name, current) { it is ResolvedRecord }

    override fun resolveActivation(name: String, current: DefaultsEnvironment): PresetResolution? =
        resolvePositional(name, current) { it is ResolvedExtension }

    override fun resolveRuleHead(name: String): PresetResolution? =
        resolvePositional(name, environment) { true }

    override fun presetsIncludedBy(name: String): Set<String> {
        // The marks of the layer at its root are `name` and the bases that its head refines, which `markApplied` in
        // `PresetComposer.kt` puts there (`docs/specs/presets-spec.md` §17.3).
        val layer = presets[name] as? PresetLayer ?: return emptySet()
        val atRoot = layer.environment.appliedPresetsAt(ActivationPath.of(layer.scope))
        return if (atRoot.size <= 1) emptySet() else atRoot.keys - name
    }

    /**
     * The resolution of [name] at a position of the matrix of `docs/specs/presets-spec.md` §6.2, whose kinds of scope
     * [acceptsScope] accepts, with the layer merged over [current].
     */
    private inline fun resolvePositional(
        name: String,
        current: DefaultsEnvironment,
        acceptsScope: (ExtensibleScope) -> Boolean,
    ): PresetResolution? {
        val entry = presets[name] ?: return null
        return when (entry) {
            is PoisonedPreset -> PresetResolution.Poisoned(entry.contributors, entry.detail)
            is PresetLayer -> {
                val scope = entry.scope
                if (!acceptsScope(scope)) return PresetResolution.WrongKind(scope.kindLabel, scope.qname.last)
                PresetResolution.Found(scope, mergedFor(entry, current), name)
            }
        }
    }
    // endregion

    // region Environment merge
    private fun mergedFor(layer: PresetLayer, base: DefaultsEnvironment): DefaultsEnvironment =
        if (base === environment) mergedByName.getOrPut(layer.name) { mergedEnvironment(layer, base) }
        else mergedEnvironment(layer, base)

    /**
     * The environment of [base] with the cells of [layer] merged in, at each rule path that either side holds
     * (`docs/specs/composable-defaults-spec.md` §7.2). The work is one pass over those paths, with a probe of each
     * path's suffixes on each side. A path where the probe of [layer] finds no cells costs those probes only, since
     * [mergeProps] returns the cells of [base] there.
     */
    private fun mergedEnvironment(layer: PresetLayer, base: DefaultsEnvironment): DefaultsEnvironment {
        val ambient = base
        val layerEnv = layer.environment

        // A merged node holds every cell that reaches its path, since a body reads the cells of the farthest node that
        // reaches it. At each path, each side gives the cells of the longest suffix of the path at which it has cells.
        // They are complete for that side, since each side's nodes are closed over their suffixes (`PathNode.cells`).
        // `mergeCell` then merges the two cells of each leaf (`docs/specs/presets-spec.md` §6.3). Without this, a
        // layer node at `(SvcA, [outer:Outer, inner:Inner])` would hide each ambient cell of `(Outer, [inner:Inner])`
        // that is not written in the layer.
        //
        // Deliberate: the activation origins stay at their own path, and are not closed over the suffixes as the cells
        // are. A reader takes their union over the heads that reach a path. With closed origins, it would report the
        // rule of a shorter path twice.
        val cells = LinkedHashMap<ActivationPath, Map<String, DefaultsCell>>()
        val origins = LinkedHashMap<ActivationPath, List<ActivationOrigin>>()
        // The applied presets of both sides stay at their own path, as the activation origins do
        // (`docs/specs/presets-spec.md` §6.4). At one path, of two marks of one name, the merge keeps the one that
        // `AppliedPreset.preferredOver` keeps.
        val applied = LinkedHashMap<ActivationPath, Map<String, AppliedPreset>>()
        // The ambient marks take a depth one past the deepest mark of the layer, since the innermost invocation wins
        // (`docs/specs/presets-spec.md` §6.4). Every preset that this invocation applies then ranks above every preset
        // applied before it.
        //
        // Deliberate: the shift is one for the whole layer, and not one for each path. The evaluator compares the marks
        // of every path that reaches a position, such as the root of a record preset and the path of a bundle to it.
        val ambientShift = (layerEnv.appliedPresetsByPath().values.maxOfOrNull { m -> m.values.maxOf { it.depth } } ?: -1) + 1
        val keys = LinkedHashSet<ActivationPath>().apply { addAll(ambient.paths()); addAll(layerEnv.paths()) }
        for (key in keys) {
            val ambientCells = longestSuffixCells(ambient, key)
            val layerCells = longestSuffixCells(layerEnv, key)
            val merged = mergeProps(ambientCells, layerCells, layer.name)
            if (merged.isNotEmpty()) cells[key] = merged
            // The origins of both sides stay, those of the ambient environment first, since an activation is presence,
            // a union of mentions (`docs/specs/composable-defaults-spec.md` §7).
            val ambientOrigins = ambient.activationOriginsAt(key)
            val layerOrigins = layerEnv.activationOriginsAt(key)
            val mergedOrigins = when {
                layerOrigins.isEmpty() -> ambientOrigins
                ambientOrigins.isEmpty() -> layerOrigins
                else -> ambientOrigins + layerOrigins
            }
            if (mergedOrigins.isNotEmpty()) origins[key] = mergedOrigins
            val ambientApplied = ambient.appliedPresetsAt(key).let { m ->
                if (m.isEmpty() || ambientShift == 0) m else m.mapValues { (_, a) -> a.copy(depth = a.depth + ambientShift) }
            }
            val layerApplied = layerEnv.appliedPresetsAt(key).let { m ->
                if (m.isEmpty()) m else m.mapValues { (_, a) -> if (a.via == null) a.copy(via = layer.name) else a }
            }
            val mergedApplied = when {
                layerApplied.isEmpty() -> ambientApplied
                ambientApplied.isEmpty() -> layerApplied
                else -> LinkedHashMap(ambientApplied).apply {
                    for ((name, a) in layerApplied) {
                        val prior = this[name]
                        if (prior == null || a.preferredOver(prior)) put(name, a)
                    }
                }
            }
            if (mergedApplied.isNotEmpty()) applied[key] = mergedApplied
        }

        return DefaultsEnvironment.ofPaths(cells, errors = emptyList(), warnings = emptyList(), origins, applied)
    }

    /**
     * The cells of [env] at the longest of [key] and its suffixes at which it has cells, or none. The suffixes come
     * longest first ([ActivationPath.properSuffixes]).
     */
    private fun longestSuffixCells(env: DefaultsEnvironment, key: ActivationPath): Map<String, DefaultsCell> {
        env.nodeAt(key)?.let { if (it.cells.isNotEmpty()) return it.cells }
        for ((_, suffix) in key.properSuffixes()) {
            val cells = env.nodeAt(suffix)?.cells
            if (!cells.isNullOrEmpty()) return cells
        }
        return emptyMap()
    }

    private fun mergeProps(
        ambientProps: Map<String, DefaultsCell>,
        layerProps: Map<String, DefaultsCell>,
        presetName: String,
    ): Map<String, DefaultsCell> {
        if (layerProps.isEmpty()) return ambientProps
        val names = LinkedHashSet<String>().apply { addAll(ambientProps.keys); addAll(layerProps.keys) }
        val merged = LinkedHashMap<String, DefaultsCell>(names.size)
        for (name in names) {
            mergeCell(ambientProps[name], layerProps[name], presetName)?.let { merged[name] = it }
        }
        return merged
    }

    /**
     * The cell of one property at one path, from its ambient cell and its cell in the preset's layer
     * (`docs/specs/presets-spec.md` §6.3). With one side, it is that side, the layer's stamped with [presetName]
     * ([stampPreset]). A poisoned container cell of the layer stays, stamped, at every invocation. Another container
     * cell on both sides folds again over the points of both ([refoldList]). Otherwise the ambient cell stays when its
     * layer is strictly above the invoking layer. The layer's cell wins at an equal or a lower layer.
     *
     * Today the layer's cell replaces a [PoisonedCell] at any layer; see [PoisonedCell.layer], and the `TODO`s at
     * `unionPoison` and `resolveScalarCell` in [DefaultsEngine].
     */
    private fun mergeCell(ambient: DefaultsCell?, layer: DefaultsCell?, presetName: String): DefaultsCell? {
        if (ambient == null) return layer?.stampPreset(presetName)
        if (layer == null) return ambient
        // Deliberate: a poisoned container cell of the layer does not fold again with the ambient cell. Its points
        // would take the invoking contributor there, and the poison would no longer name the contributors of the preset
        // that disagree (`docs/specs/presets-spec.md` §6.3).
        if ((layer as? ListComposedCell)?.cellPoison != null || (layer as? MapComposedCell)?.cellPoison != null) {
            return layer.stampPreset(presetName)
        }
        if (ambient is ListComposedCell && layer is ListComposedCell) return refoldList(ambient, layer, presetName)
        if (ambient is MapComposedCell && layer is MapComposedCell) return refoldMap(ambient, layer, presetName)
        // Only a broken invariant makes a container cell meet a cell of another kind. A property has one declared type,
        // and both environments come from one registry.
        //
        // Deliberate: it throws, and does not keep the ambient cell, so that the broken invariant shows.
        if (ambient is ComposedCell || layer is ComposedCell) {
            error("mixed container cell kinds at one property (list vs. map) should be impossible by construction")
        }

        val ambientLayer = ambient.layerLabelOrNull() ?: return layer.stampPreset(presetName)
        return if (isAboveInvokingLayer(ambientLayer)) ambient else layer.stampPreset(presetName)
    }

    private fun isAboveInvokingLayer(ambientLayer: String): Boolean {
        val ambientPrecedence = layers.precedenceOrNull(LayerId(ambientLayer))
        val invokingPrecedence = layers.precedenceOrNull(LayerId(invokingLayer))
        // With a label that `layers` does not hold, the ambient cell does not stay, and the layer's cell wins as at an
        // equal layer.
        return ambientPrecedence != null && invokingPrecedence != null && ambientPrecedence > invokingPrecedence
    }

    private fun DefaultsCell.layerLabelOrNull(): String? = when (this) {
        is ResolvedDefault -> layer
        is PoisonedCell -> layer
        is RecordPresenceCell -> layer
        is UnionCell -> layer
        is ListComposedCell, is MapComposedCell -> null // `mergeCell` returns before it reads a container cell
    }
    // endregion

    // region Container re-fold
    /**
     * The list cell that both sides hold at a property, folded again over the points of both
     * (`docs/specs/presets-spec.md` §6.3). The ambient points keep the layer, contributor and rank at which they last
     * folded ([pointFrom]). The layer's points enter at the invoking layer, in the order of the layer's cell
     * ([activationPoint], [layerRanks]). The fold derives its poison from these points and keeps no poison of either
     * cell. A poison of `docs/specs/composable-defaults-spec.md` §5.4 and §6.4 is a fact about a set of points and
     * their order.
     *
     * [restoreLayerOrigins] then gives the element of each layer point the origin of its definition site, with
     * [presetName] where it has no preset, and the place where it folded ([ContainerOrigin.foldedAt]). The fold builds
     * the origin of a point from the layer and rank that ordered it. The invoking layer orders a point, and the
     * provenance does not show it (`docs/specs/presets-spec.md` §7). The restore finds a point by its descriptor, which
     * [ContainerCellComposer.resolveList] keeps as it is. When a layer point and an ambient point agree, the fold keeps
     * one of them, and the element takes the origin of the point kept. [restoreAmbientPresets] gives back the preset of
     * each ambient point.
     *
     * At the invoking layer, only authority orders a layer point and an ambient point of another contributor. A rank
     * orders only the points of one contributor (`docs/specs/composable-defaults-spec.md` §2). Two such points that
     * authority leaves unordered, with differing ops of one family such as two appends, poison as incomparable.
     */
    private fun refoldList(ambient: ListComposedCell, layer: ListComposedCell, presetName: String): ListComposedCell {
        // A poisoned ambient cell keeps the points of its poison (`ListComposedCell.poisonedOrigins`), which fold here
        // with the layer's. `ambientPointsNotIn` leaves out each point that the layer places again.
        val ambientOrigins = if (ambient.cellPoison != null) ambient.poisonedOrigins else ambient.origins
        val ambientDescriptors = if (ambient.cellPoison != null) ambient.poisonedDescriptors else ambient.descriptors
        val ambientPoints = ambientPointsNotIn(ambientOrigins, ambientDescriptors, layer.descriptors)
        val ranks = layerRanks(activationRank(ambientPoints), layer.origins.size, layer.reachableBelow)
        val layerPoints = layer.origins.indices.map { i -> activationPoint(layer.origins[i], layer.descriptors[i], ranks[i]) }
        val layerOriginByDescriptor = identityMap(layerPoints.indices.map { i -> layerPoints[i].descriptor to layer.origins[i] })
        val rankByDescriptor = identityMapOf<ListDescriptor, Int>(layerPoints.size).apply { layerPoints.forEachIndexed { i, p -> put(p.descriptor, ranks[i]) } }
        val cell = ContainerCellComposer.resolveList(ambientPoints + layerPoints, layers, authority)
        val restored = restoreLayerOrigins(cell.origins, cell.descriptors, layerOriginByDescriptor, presetName, rankByDescriptor)
        val poisonedRestored = restoreLayerOrigins(cell.poisonedOrigins, cell.poisonedDescriptors, layerOriginByDescriptor, presetName, rankByDescriptor)
        return cell.copy(
            origins = restoreAmbientPresets(restored, cell.descriptors, ambientOrigins, ambientDescriptors),
            poisonedOrigins = restoreAmbientPresets(poisonedRestored, cell.poisonedDescriptors, ambientOrigins, ambientDescriptors),
        )
    }

    /** The same for a map cell; see [refoldList]. */
    private fun refoldMap(ambient: MapComposedCell, layer: MapComposedCell, presetName: String): MapComposedCell {
        val ambientOrigins = if (ambient.cellPoison != null) ambient.poisonedOrigins else ambient.origins
        val ambientDescriptors = if (ambient.cellPoison != null) ambient.poisonedDescriptors else ambient.descriptors
        val ambientPoints = ambientPointsNotIn(ambientOrigins, ambientDescriptors, layer.descriptors)
        val ranks = layerRanks(activationRank(ambientPoints), layer.origins.size, layer.reachableBelow)
        val layerPoints = layer.origins.indices.map { i -> activationPoint(layer.origins[i], layer.descriptors[i], ranks[i]) }
        val layerOriginByDescriptor = identityMap(layerPoints.indices.map { i -> layerPoints[i].descriptor to layer.origins[i] })
        val rankByDescriptor = identityMapOf<MapDescriptor, Int>(layerPoints.size).apply { layerPoints.forEachIndexed { i, p -> put(p.descriptor, ranks[i]) } }
        val cell = ContainerCellComposer.resolveMap(ambientPoints + layerPoints, layers, authority)
        val restored = restoreLayerOrigins(cell.origins, cell.descriptors, layerOriginByDescriptor, presetName, rankByDescriptor)
        val poisonedRestored = restoreLayerOrigins(cell.poisonedOrigins, cell.poisonedDescriptors, layerOriginByDescriptor, presetName, rankByDescriptor)
        return cell.copy(
            origins = restoreAmbientPresets(restored, cell.descriptors, ambientOrigins, ambientDescriptors),
            poisonedOrigins = restoreAmbientPresets(poisonedRestored, cell.poisonedDescriptors, ambientOrigins, ambientDescriptors),
        )
    }

    /**
     * The points of the ambient side, without each point whose descriptor is one of [layerDescriptors]. Such a point is
     * an op of the layer that the ambient side holds already, which a second route brought
     * (`docs/specs/presets-spec.md` §6.4). The ambient side holds the layer when a bundle references the preset (§17.2,
     * §17.3 and §17.5), or when an enclosing invocation of the same name reaches this instance. The layer's copy of the
     * op stays, at the authority of the invoker, as a scalar cell does at a second invocation.
     *
     * Deliberate: this function drops the ambient copy before the fold, and does not leave the pair to the fold's own
     * dedup of an op (`oncePerOp` in `ContainerCellComposer.kt`). That dedup keeps the ambient copy when the fold order
     * leaves the two copies unordered.
     *
     * Deliberate: a point is matched by the identity of its descriptor, as in [restoreLayerOrigins], and not by its
     * value; see `oncePerOp` in `ContainerCellComposer.kt`.
     */
    private fun <D> ambientPointsNotIn(
        origins: List<ContainerOrigin>,
        descriptors: List<D>,
        layerDescriptors: List<D>,
    ): List<ContainerCellComposer.ContainerPoint<D>> {
        val layerSet = identityMapOf<D, Unit>(layerDescriptors.size).apply { layerDescriptors.forEach { put(it, Unit) } }
        val points = ArrayList<ContainerCellComposer.ContainerPoint<D>>(origins.size)
        for (i in origins.indices) {
            if (!layerSet.containsKey(descriptors[i])) points += pointFrom(origins[i], descriptors[i])
        }
        return points
    }

    /**
     * The point of [origin], an origin of the preset's layer, as written where the preset is invoked
     * (`docs/specs/presets-spec.md` §6.3). It is at the invoking layer, as [invokingContributor], at [rank], which
     * [layerRanks] gives. With no [invokingContributor], it keeps the contributor of [origin].
     *
     * TODO: Keep two points that the layer leaves unordered at two levels unordered here ([layerRanks],
     * `docs/specs/presets-spec.md` §6.3). Today their ranks order them, so a `remove` or a seal of the upper one reads
     * the lower one, which the layer's own fold did not.
     */
    private fun <D> activationPoint(origin: ContainerOrigin, descriptor: D, rank: Int): ContainerCellComposer.ContainerPoint<D> =
        pointAt(origin, descriptor, LayerId(invokingLayer), invokingContributor ?: ContributorId(origin.contributor), rank)

    private fun <D> restoreLayerOrigins(
        origins: List<ContainerOrigin>,
        descriptors: List<D>,
        layerOriginByDescriptor: Map<D, ContainerOrigin>,
        presetName: String,
        rankByDescriptor: Map<D, Int>,
    ): List<ContainerOrigin> = origins.indices.map { i ->
        val layerOrigin = layerOriginByDescriptor[descriptors[i]] ?: return@map origins[i]
        val named = layerOrigin.stampPreset(presetName)
        // The origin records where the point folded, so that a later fold of this cell ranks it there too
        // (`pointFrom`).
        val contributor = invokingContributor ?: return@map named
        named.copy(foldedAt = FoldIdentity(invokingLayer, contributor.id, rankByDescriptor.getValue(descriptors[i])))
    }

    /**
     * The rank where the preset is invoked of each of the [size] points of the layer's cell, in the order of its
     * points. It is [rank] less the level of the point in that cell ([ContainerCellComposer.levels]), with the
     * [reachableBelow] of the cell. The re-fold then keeps the order that the composition of the name gave the points
     * (`docs/specs/presets-spec.md` §6.3).
     */
    private fun layerRanks(rank: Int, size: Int, reachableBelow: List<List<Int>>?): IntArray {
        val level = ContainerCellComposer.levels(size, reachableBelow)
        return IntArray(size) { rank - level[it] }
    }

    /**
     * The rank where the preset is invoked of a point at level 0 of the layer's cell ([layerRanks]). It is at most
     * [DefaultsEntryResolver.RANK_PRESET_ACTIVATION], above every rule rank. It is also above every point that an
     * enclosing invocation placed for the same contributor at the same layer, since the innermost activation wins
     * (`docs/specs/presets-spec.md` §6.4). A lower rank is more specific, so the rank is then one less than the lowest
     * rank of those points.
     */
    private fun <D> activationRank(ambientPoints: List<ContainerCellComposer.ContainerPoint<D>>): Int {
        val contributor = invokingContributor ?: return DefaultsEntryResolver.RANK_PRESET_ACTIVATION
        val layer = LayerId(invokingLayer)
        var rank = DefaultsEntryResolver.RANK_PRESET_ACTIVATION
        for (p in ambientPoints) {
            if (p.layer == layer && p.contributor == contributor && p.rank <= rank) rank = p.rank - 1
        }
        return rank
    }

    /**
     * [origins] with the preset of each ambient point restored where the fold left it none. The fold builds every origin
     * from its point, which has no preset, so an element an enclosing bundle placed would lose the bundle's name when
     * an invocation folds the cell again, while the bundle's scalar leaves keep theirs (`docs/specs/presets-spec.md`
     * §7). A point is matched by its descriptor, as in [restoreLayerOrigins].
     */
    private fun <D> restoreAmbientPresets(
        origins: List<ContainerOrigin>,
        descriptors: List<D>,
        ambientOrigins: List<ContainerOrigin>,
        ambientDescriptors: List<D>,
    ): List<ContainerOrigin> {
        var byDescriptor: MutableMap<D, String>? = null
        for (i in ambientOrigins.indices) {
            val preset = ambientOrigins[i].preset ?: continue
            (byDescriptor ?: identityMapOf<D, String>(ambientOrigins.size).also { byDescriptor = it })[ambientDescriptors[i]] = preset
        }
        val names = byDescriptor ?: return origins
        return origins.indices.map { i ->
            val origin = origins[i]
            val preset = if (origin.preset == null) names[descriptors[i]] else null
            if (preset != null) origin.copy(preset = preset) else origin
        }
    }

    private fun <D> identityMap(pairs: List<Pair<D, ContainerOrigin>>): Map<D, ContainerOrigin> =
        identityMapOf<D, ContainerOrigin>(pairs.size).apply { pairs.forEach { (k, v) -> put(k, v) } }

    /**
     * The point of [origin] and [descriptor] as it last folded: at the layer, contributor and rank of [origin], or, for a
     * point an invocation placed, where it folded there ([ContainerOrigin.foldedAt]), keeping [origin] as the origin it
     * shows. Without that, an outer invocation's point would rank as a plain rule of its definition site when an inner
     * invocation folds the cell again (`docs/specs/presets-spec.md` §6.3 and §6.4).
     */
    private fun <D> pointFrom(origin: ContainerOrigin, descriptor: D): ContainerCellComposer.ContainerPoint<D> {
        val folded = origin.foldedAt
            ?: return pointAt(origin, descriptor, LayerId(origin.layer), ContributorId(origin.contributor), origin.rank)
        return pointAt(origin, descriptor, LayerId(folded.layer), ContributorId(folded.contributor), folded.rank, displayOrigin = origin)
    }

    private fun <D> pointAt(
        origin: ContainerOrigin,
        descriptor: D,
        layer: LayerId,
        contributor: ContributorId,
        rank: Int,
        displayOrigin: ContainerOrigin? = null,
    ): ContainerCellComposer.ContainerPoint<D> =
        ContainerCellComposer.ContainerPoint(
            layer = layer,
            contributor = contributor,
            rank = rank,
            displayOrigin = displayOrigin,
            descriptor = descriptor,
            documentName = origin.documentName,
            loc = origin.loc,
            endLoc = origin.endLoc,
            keyLabel = origin.label,
            scope = origin.scope,
        )
    // endregion
}

/**
 * This cell with [name] as its preset where it has none (`docs/specs/presets-spec.md` §7 and §14). The activation of a
 * preset stamps each cell that the preset's layer places, and the cell keeps the definition site of its value.
 *
 * A cell that has a preset came into the layer through a reference to another preset. It keeps that preset's name,
 * since the innermost preset names the cell (§14). The merge of a reference stamps the referenced layer's cells in the
 * same way while the table composes.
 *
 * A [PoisonedCell] has no preset, since its contributors name every side of the conflict. A poisoned cell that the
 * layer places gives the error of a poisoned cell, which names no preset.
 */
private fun DefaultsCell.stampPreset(name: String): DefaultsCell = when (this) {
    is ResolvedDefault -> if (preset == null) copy(preset = name) else this
    is ListComposedCell -> copy(origins = origins.map { it.stampPreset(name) })
    is MapComposedCell -> copy(origins = origins.map { it.stampPreset(name) })
    is RecordPresenceCell -> if (preset == null) copy(preset = name) else this
    is UnionCell -> if (preset == null) copy(preset = name) else this
    is PoisonedCell -> this
}

private fun ContainerOrigin.stampPreset(name: String): ContainerOrigin =
    if (preset == null) copy(preset = name) else this
