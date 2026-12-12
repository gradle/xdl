package xdl.eval

// The projection of a container cell, which turns its fold by `foldList` or `foldMap` into a node of the effective tree
// (`docs/specs/composable-defaults-spec.md` §8). It reads no state of an evaluator, and reports no
// error. The property cascade of `EvaluatorImpl` extracts the descriptors, calls it, and reports the errors.
//
// The caller reports a poison that the composition found for a whole cell. A poison of one key or leaf is a node
// of the tree, a `PoisonedMapEntry` or an `EffectivePoison`. So is a structural poison that a nested fold finds here,
// a window inversion or a restrict collision (§5.4). A `reset` of config floors such a poison instead
// (`configResetDescriptor`). Each poison node that the tree holds is an error at its instance, at every depth (§6.4).
// The caller finds them by walking the node, and reads the `PoisonKind` of each for the closing advice of its error.
// An order conflict (`MapOrderConflict`), of the cell or of a nested map, is not a node. The caller reports such a
// conflict when the cell carries it.

/**
 * The view of this written contribution, by the node choice of `docs/specs/composable-defaults-spec.md` §8 for its
 * descriptor. It is a plain [EffectiveList] or [EffectiveMap] for a lone `seed`, else an [EffectiveComposedList] or
 * [EffectiveComposedMap]. It builds a new tree on each call. A display calls it, and the fold of a cell must not.
 *
 * Every element has the origin [CompositionOrigin.Config], as written in this document, like every other leaf shown
 * in the body of a rule.
 *
 * Deliberate: there is no origin parameter, so that no caller can show the body of one rule as a fold of several
 * contributors.
 *
 * Deliberate: the fallbacks are an empty container, and not an `error()`. They are not reached, since a structural
 * poison is between two descriptors. A display keeps running on an empty container.
 */
fun EffectiveContainerContribution.project(): EffectiveValue = when (val c = contribution) {
    is ContainerContribution.OfList ->
        buildListValue(listOf(c.descriptor), listOf(CompositionOrigin.Config), c.type, loc, endLoc)
            ?: EffectiveList(emptyList(), c.type, loc, endLoc)
    is ContainerContribution.OfMap ->
        buildMapValue(listOf(c.descriptor), listOf(CompositionOrigin.Config), emptyList(), emptyList(), c.type, loc, endLoc)
            ?: EffectiveMap(emptyList(), c.type, loc, endLoc)
}

/**
 * The [Reaches] of the fold of a top-level container property: the strictly-below mask of its cell,
 * [cellReachableBelow], with config's descriptor on top when [hasConfig]. Config's index is the size of the mask,
 * which has one row for each descriptor of the cell ([ListComposedCell.reachableBelow]). Config reaches every rule,
 * and no rule reaches config (`docs/specs/composable-defaults-spec.md` §2).
 *
 * The mask is null when there is no cell, and the fold has at most config's descriptor. It is also null when no fold of
 * the cell can consult the relation ([consultsReaches], [consultsReachesMap]). Each pair that the fold then tests
 * involves config, where the index order and config on top agree.
 */
internal fun containerReaches(cellReachableBelow: List<List<Int>>?, hasConfig: Boolean): Reaches {
    if (cellReachableBelow == null) return indexOrderReaches
    val cellSize = cellReachableBelow.size
    return { removerLevel, originLevel ->
        when {
            // This arm precedes the next, so that config does not reach itself
            // (`docs/specs/composable-defaults-spec.md` §5.1).
            originLevel == cellSize -> false
            hasConfig && removerLevel == cellSize -> true
            else -> cellReachableBelow[removerLevel].contains(originLevel)
        }
    }
}

// region Container node builders
private fun listFoldOpToCompositionOp(op: ListFoldOp): CompositionOp = when (op) {
    ListFoldOp.PREPEND -> CompositionOp.PREPEND
    ListFoldOp.SEED -> CompositionOp.SEED
    ListFoldOp.APPEND -> CompositionOp.APPEND
}

/**
 * Config's descriptor of a nested value when it is a `reset`, else null. Config's descriptor is the last one when
 * the value is written in config. When the fold of [descriptors] is poisoned, a caller folds only config's `reset`,
 * which floors the rules below it. `projectListProperty` and `projectMapProperty` do the same for a cell that the
 * composition poisoned (`docs/specs/composable-defaults-spec.md` §6.4).
 *
 * A caller here also floors a poison that config's `reset` causes, which the top level reports. For example, a `reset`
 * of config above one `restrict` of a rule is an error at the top level. A caller here floors it in a nested value.
 *
 * TODO: Fall back to config's `reset` only for a poison that the rules show without config, as the top level does
 * (`docs/specs/composable-defaults-spec.md` §5.4 and §6.4). Today the outcome depends on the depth of the value.
 */
private fun configResetDescriptor(descriptors: List<ListDescriptor>, origins: List<CompositionOrigin>): ListDescriptor? {
    val last = descriptors.lastOrNull() ?: return null
    return last.takeIf { origins.lastOrNull() == CompositionOrigin.Config && it.seed == SeedOp.RESET }
}

/** The same as the list [configResetDescriptor], for a map. */
private fun configResetDescriptor(descriptors: List<MapDescriptor>, origins: List<CompositionOrigin>): MapDescriptor? {
    val last = descriptors.lastOrNull() ?: return null
    return last.takeIf { origins.lastOrNull() == CompositionOrigin.Config && it.seed == SeedOp.RESET }
}

/**
 * The node of the list cell [descriptors], lowest priority first, with one origin each in [origins]
 * (`docs/specs/composable-defaults-spec.md` §8). The node choice is the same at the top level and in a nested value.
 *
 * Null when the fold finds a structural poison, a window inversion or a restrict collision. At the top level, such a
 * poison comes from config's descriptor over a clean cell, since the composition reports a poison among the rules.
 */
internal fun buildListValue(
    descriptors: List<ListDescriptor>,
    origins: List<CompositionOrigin>,
    type: ResolvedList,
    hostLoc: Int,
    hostEndLoc: Int,
    reaches: Reaches = indexOrderReaches,
): EffectiveValue? {
    if (descriptors.size == 1 && isLoneSeed(descriptors[0])) {
        return EffectiveList(descriptors[0].seedElements, type, hostLoc, hostEndLoc)
    }
    val fold = foldList(descriptors, reaches)
    if (fold.poisoned) return null
    val elements = fold.elements.map {
        CompositionElement(it.value, ElementProvenance(origins[it.originIndex], listFoldOpToCompositionOp(it.op)))
    }
    val removed = fold.removed.map { RemovedElement(it.value, origins[it.removedByIndex], origins[it.addedByIndex]) }
    val windowClip = windowClipFor(fold.window, origins)
    return EffectiveComposedList(
        elements, removed, type, hostLoc, hostEndLoc, windowClip, sealedBy = sealedBy(descriptors.map { it.seed }, origins),
        unmatchedRemoves = unmatchedRemoves(fold.noopRemoves, origins),
    )
}

/**
 * The node of the map cell [descriptors], as [buildListValue] for a list. [poisons] are the poisons of single keys and
 * leaves that survive config (`docs/specs/composable-defaults-spec.md` §6.4), each at its path. The caller filters
 * them with `survivingLeafPoisons`. [prefix] is the path of this map, empty at the top level. A poison whose path ends
 * at a key stands in place of the entry, as a [PoisonedMapEntry]. A deeper poison is a node inside the value of the
 * entry, which the builders of that value place.
 */
internal fun buildMapValue(
    descriptors: List<MapDescriptor>,
    origins: List<CompositionOrigin>,
    poisons: List<LeafPoison>,
    prefix: List<PoisonPathStep>,
    type: ResolvedMap,
    hostLoc: Int,
    hostEndLoc: Int,
    reaches: Reaches = indexOrderReaches,
): EffectiveValue? {
    if (descriptors.size == 1 && isLoneSeed(descriptors[0])) {
        return EffectiveMap(plainMapEntries(descriptors[0], type, origins[0]), type, hostLoc, hostEndLoc)
    }
    val fold = foldMap(descriptors, reaches)
    if (fold.poisoned) return null
    val entries = fold.entries.map { entry ->
        val entryPath = prefix + PoisonPathStep.Key(entry.key)
        val poison = poisonAt(poisons, entryPath)
        if (poison != null) {
            PoisonedMapEntry(entry.key, poison.poison.contributors, poison.poison.detail, escapes = poison.poison.escapes)
        } else {
            buildCleanMapEntry(entry, origins, type, poisons, entryPath, reaches)
        }
    }
    val removed = fold.removed.map { RemovedEntry(it.key, origins[it.removedByIndex], origins[it.addedByIndex]) }
    val windowClip = windowClipFor(fold.window, origins)
    return EffectiveComposedMap(
        entries, removed, type, hostLoc, hostEndLoc, windowClip, sealedBy = sealedBy(descriptors.map { it.seed }, origins),
        unmatchedRemoves = unmatchedRemoves(fold.noopRemoves, origins),
    )
}

/**
 * The [UnmatchedRemove]s of [noops], with the origins of their removers in [origins]. A `remove` that the configuration
 * writes is left out, since the configuration's own text shows it.
 */
private fun unmatchedRemoves(noops: List<NoopRemove>, origins: List<CompositionOrigin>): List<UnmatchedRemove> {
    if (noops.isEmpty()) return emptyList()
    return noops.mapNotNull { noop ->
        val origin = origins[noop.removerIndex]
        if (origin == CompositionOrigin.Config) null else UnmatchedRemove(noop.target, origin)
    }
}

/**
 * The [EffectiveComposedList.sealedBy] of the fold of [seeds], whose origins are [origins], both lowest priority
 * first.
 */
private fun sealedBy(seeds: List<SeedOp?>, origins: List<CompositionOrigin>): CompositionOrigin? =
    seeds.indices.firstOrNull { seeds[it] == SeedOp.RESTRICT && origins[it] != CompositionOrigin.Config }?.let { origins[it] }

/** The [WindowClip] of [window], with the origin of each seal it credits, or null when no seal excluded anything. */
private fun windowClipFor(window: FoldWindow, origins: List<CompositionOrigin>): WindowClip? {
    val floorOrigin = if (window.floorIndex >= 0) origins[window.floorIndex] else null
    val lockOrigin = if (window.lockIndex >= 0) origins[window.lockIndex] else null
    if (floorOrigin == null && lockOrigin == null) return null
    return WindowClip(floorOrigin, unobservedBelow = window.flooredCount, lockOrigin, unobservedAbove = window.clippedCount)
}

private fun poisonAt(poisons: List<LeafPoison>, path: List<PoisonPathStep>): LeafPoison? {
    if (poisons.isEmpty()) return null
    val target = path.poisonPathKey()
    return poisons.firstOrNull { it.path.poisonPathKey() == target }
}

/**
 * The entry of a key with no poison of [poisons] at its path, by the case of its folded value. [poisons] and [prefix]
 * are as in [buildMapValue], for the poisons inside the value. A nested fold with a structural poison gives a
 * [PoisonedMapEntry] ([nestedContainerPoison]), unless config's descriptor of the value is a `reset`
 * ([configResetDescriptor]).
 */
private fun buildCleanMapEntry(
    entry: MapFoldEntry,
    origins: List<CompositionOrigin>,
    type: ResolvedMap,
    poisons: List<LeafPoison>,
    prefix: List<PoisonPathStep>,
    reaches: Reaches,
): MapCompositionEntry {
    val valueType = type.value
    return when (val v = entry.value) {
        is MapValueFold.ScalarValue -> scalarCleanEntry(entry.key, v.value, v.originIndex, v.mentions, origins)
        is MapValueFold.ListValue -> {
            val nestedOrigins = v.originIndices.map { origins[it] }
            val nestedReaches = projectReaches(reaches, v.originIndices, consultsReaches(v.descriptors))
            val listType = valueType as ResolvedList
            val built = buildListValue(v.descriptors, nestedOrigins, listType, entry.key.loc, entry.key.endLoc, nestedReaches)
                ?: configResetDescriptor(v.descriptors, nestedOrigins)?.let {
                    buildListValue(listOf(it), listOf(CompositionOrigin.Config), listType, entry.key.loc, entry.key.endLoc)
                }
                ?: return nestedContainerPoison(entry.key, v.fold.restrictCollision, v.descriptors.map { it.seed }, nestedOrigins)
            val provenance = if (built is EffectiveComposition) null else ElementProvenance(nestedOrigins[0], CompositionOp.SEED)
            CleanMapEntry(entry.key, built, provenance)
        }
        is MapValueFold.MapValue -> {
            val nestedOrigins = v.originIndices.map { origins[it] }
            val nestedReaches = projectReaches(reaches, v.originIndices, consultsReachesMap(v.descriptors))
            val mapType = valueType as ResolvedMap
            val built = buildMapValue(v.descriptors, nestedOrigins, poisons, prefix, mapType, entry.key.loc, entry.key.endLoc, nestedReaches)
                ?: configResetDescriptor(v.descriptors, nestedOrigins)?.let {
                    buildMapValue(listOf(it), listOf(CompositionOrigin.Config), emptyList(), emptyList(), mapType, entry.key.loc, entry.key.endLoc)
                }
                ?: return nestedContainerPoison(entry.key, v.fold.restrictCollision, v.descriptors.map { it.seed }, nestedOrigins)
            val provenance = if (built is EffectiveComposition) null else ElementProvenance(nestedOrigins[0], CompositionOp.SEED)
            CleanMapEntry(entry.key, built, provenance)
        }
        is MapValueFold.RecordMerge -> {
            // A merged record is a plain `EffectiveRecord`, each leaf with its own provenance (`recordLeafProvenance`).
            CleanMapEntry(entry.key, buildRecordMerge(v, origins, entry.key, poisons, prefix, reaches), ElementProvenance(origins[v.originIndex], CompositionOp.PUT))
        }
    }
}
// endregion

// region Nested structural poisons
/**
 * The entry of [key] whose nested list or map value has a structural poison in its fold
 * (`docs/specs/composable-defaults-spec.md` §5.4 and §6.4). It can be a poison that the composition did not find.
 * Config's descriptor joins the fold of the value at the top, and can collide there with a clean rule. A poison that
 * the composition found can also be live here, although `survivingLeafPoisons` dropped it. That function drops the
 * poison of a container leaf when config touches the key, whether or not config resolves the poison.
 *
 * The caller's walk of the tree reports the entry as an error. The error has the place and the closing advice of
 * `containerWindowInversionError` and `containerRestrictCollisionError` in `EvaluatorImpl`. It has its own code, and
 * names the contributors and the key. A nested poison is an error as a top-level one is (§6.4).
 *
 * The entry names its contributors ([nestedPoisonParts]), as every other poison node of the tree does.
 */
private fun nestedContainerPoison(
    key: EffectiveValue,
    restrictCollision: Boolean,
    seals: List<SeedOp?>,
    origins: List<CompositionOrigin>,
): PoisonedMapEntry {
    val (contributors, detail, kind) = nestedPoisonParts(restrictCollision, seals, origins)
    return PoisonedMapEntry(key, contributors, detail, kind)
}

/**
 * The contributors, the detail and the kind of a structural poison in a nested fold, for [nestedContainerPoison] and
 * [nestedLeafPoisonProperty] alike. Config is never a contributor, since it is not a default. A `reset` of config
 * never reaches this function ([configResetDescriptor]), but an ordinary `restrict` of config can.
 *
 * TODO: Name only the two seals in conflict. Today it names every descriptor of a rule with a seed-setting op, a
 * plain `seed` and a seal outside the conflicting pair included. The error then names a contributor that only seeds
 * the value. The composition names only the two seals of the same conflict
 * (`docs/specs/composable-defaults-spec.md` §12.11).
 */
private fun nestedPoisonParts(
    restrictCollision: Boolean,
    seals: List<SeedOp?>,
    origins: List<CompositionOrigin>,
): Triple<List<PoisonContributor>, String, PoisonKind> {
    val contributors = seals.indices
        .filter { seals[it] != null && origins[it] != CompositionOrigin.Config }
        .map { origins[it] }
        .sortedWith(::compareContributorOrigin)
        // Each contributor keeps the source range of its origin, so that the error gives a related location for it,
        // as for a poison of the composition.
        .map { PoisonContributor(nestedPoisonOriginLabel(it), contributorDocumentName(it), contributorLoc(it), contributorEndLoc(it)) }
        .distinct()
    return if (restrictCollision) {
        Triple(contributors, NESTED_RESTRICT_COLLISION_DETAIL, PoisonKind.StructuralRestrictCollision)
    } else {
        Triple(contributors, NESTED_WINDOW_INVERSION_DETAIL, PoisonKind.StructuralWindowInversion)
    }
}

/**
 * The canonical order of the contributors of a nested poison (`docs/specs/composable-defaults-spec.md` §12.11).
 * [nestedPoisonOriginLabel] stands for the id of the contributor, which a [CompositionOrigin] does not carry.
 *
 * Deliberate: it compares the label, and does not leave the label out (§12.11).
 */
private fun compareContributorOrigin(a: CompositionOrigin, b: CompositionOrigin): Int =
    compareValuesBy(a, b, { nestedPoisonOriginLabel(it) }, { contributorDocumentName(it) }, { contributorLoc(it) })

private fun contributorDocumentName(origin: CompositionOrigin): String = when (origin) {
    CompositionOrigin.Config -> ""
    is CompositionOrigin.Contribution -> origin.documentName
}

private fun contributorLoc(origin: CompositionOrigin): Int = when (origin) {
    CompositionOrigin.Config -> -1
    is CompositionOrigin.Contribution -> origin.loc
}

private fun contributorEndLoc(origin: CompositionOrigin): Int = when (origin) {
    CompositionOrigin.Config -> -1
    is CompositionOrigin.Contribution -> origin.endLoc
}

private fun nestedPoisonOriginLabel(origin: CompositionOrigin): String = when (origin) {
    CompositionOrigin.Config -> "config"
    is CompositionOrigin.Contribution -> origin.documentName
}

private const val NESTED_WINDOW_INVERSION_DETAIL = "a reset sits above a restrict in this key's own value"

/**
 * The detail of a nested restrict collision. Its wording is the opening and the advice of the detail of a restrict
 * collision of a whole cell, for the value of one key.
 */
private const val NESTED_RESTRICT_COLLISION_DETAIL =
    "a restrict sits above another restrict with a different value in this key's own value — drop " +
        "one of the two restricts, or make their values agree"
// endregion

// region Merged record values
/**
 * The [EffectiveRecord] of the merged record value [v] (`docs/specs/composable-defaults-spec.md` §6 and §7). A
 * surviving poison at the path of a leaf, [prefix] and then the name of the leaf, becomes an [EffectivePoison] leaf.
 */
private fun buildRecordMerge(
    v: MapValueFold.RecordMerge,
    origins: List<CompositionOrigin>,
    key: EffectiveValue,
    poisons: List<LeafPoison>,
    prefix: List<PoisonPathStep>,
    reaches: Reaches,
): EffectiveRecord {
    val recordType = v.type as ResolvedRecord
    val byName = recordType.properties.associateBy { it.name }
    val props = v.leaves.map { (name, fold) ->
        val leafType = byName.getValue(name).type
        val leafPath = prefix + PoisonPathStep.Leaf(name)
        val poison = poisonAt(poisons, leafPath)
        if (poison != null) {
            val leaf = EffectivePoison(poison.poison.contributors, poison.poison.detail, leafType, -1, -1, escapes = poison.poison.escapes)
            EffectiveProperty(name, leafType, leaf, Provenance.Composed, -1, -1)
        } else {
            buildRecordLeafProperty(name, leafType, fold, origins, poisons, leafPath, reaches)
        }
    }
    val (loc, endLoc) = recordMergeHostRange(props, key)
    return EffectiveRecord(props, emptyList(), recordType, -1, -1, loc, endLoc)
}

/** The range of a merged record ([buildRecordMerge]), as `docs/specs/effective-view.md` §8.1 gives it. */
private fun recordMergeHostRange(props: List<EffectiveProperty>, key: EffectiveValue): Pair<Int, Int> {
    val real = props.filter { it.loc != -1 }
    if (real.isEmpty()) return key.loc to key.endLoc
    return real.minOf { it.loc } to real.maxOf { it.endLoc }
}

/**
 * The property of one leaf of a merged record, by the case of its folded value [fold]. [buildRecordMerge] handles a
 * poison of the whole leaf, and [poisons] and [prefix] are for the poisons inside the leaf. A container leaf whose
 * fold has a structural poison becomes an [EffectivePoison] ([nestedLeafPoisonProperty]), unless config's descriptor
 * of the leaf is a `reset` ([configResetDescriptor]). The caller's walk reports the poison as an error, as for a
 * nested map value ([nestedContainerPoison]).
 *
 * Deliberate: such a leaf is a poison node, and not an empty container, since an empty container reads as a value
 * that resolved.
 *
 * TODO: Give a range in this document to the property of a container leaf or of a record leaf written in config. The
 * fold must then carry the ranges of [MapValueContribution]. Today such a property has the name range `-1, -1`, and
 * only a scalar leaf written in config has one ([mergedLeafNameRange]).
 */
private fun buildRecordLeafProperty(
    name: String,
    leafType: ResolvedType,
    fold: MapValueFold,
    origins: List<CompositionOrigin>,
    poisons: List<LeafPoison>,
    prefix: List<PoisonPathStep>,
    reaches: Reaches,
): EffectiveProperty =
    when (fold) {
        is MapValueFold.ScalarValue -> {
            val origin = origins[fold.originIndex]
            val (nameLoc, nameEndLoc) = mergedLeafNameRange(origin, fold.value)
            EffectiveProperty(name, leafType, fold.value, recordLeafProvenance(origin), nameLoc, nameEndLoc)
        }
        is MapValueFold.ListValue -> {
            val nestedOrigins = fold.originIndices.map { origins[it] }
            val nestedReaches = projectReaches(reaches, fold.originIndices, consultsReaches(fold.descriptors))
            val listType = leafType as ResolvedList
            val built = buildListValue(fold.descriptors, nestedOrigins, listType, -1, -1, nestedReaches)
                ?: configResetDescriptor(fold.descriptors, nestedOrigins)?.let {
                    buildListValue(listOf(it), listOf(CompositionOrigin.Config), listType, -1, -1)
                }
                ?: return nestedLeafPoisonProperty(name, leafType, fold.fold.restrictCollision, fold.descriptors.map { it.seed }, nestedOrigins)
            EffectiveProperty(name, leafType, built, if (built is EffectiveComposition) Provenance.Composed else recordLeafProvenance(nestedOrigins[0]), -1, -1)
        }
        is MapValueFold.MapValue -> {
            val nestedOrigins = fold.originIndices.map { origins[it] }
            val nestedReaches = projectReaches(reaches, fold.originIndices, consultsReachesMap(fold.descriptors))
            val mapType = leafType as ResolvedMap
            val built = buildMapValue(fold.descriptors, nestedOrigins, poisons, prefix, mapType, -1, -1, nestedReaches)
                ?: configResetDescriptor(fold.descriptors, nestedOrigins)?.let {
                    buildMapValue(listOf(it), listOf(CompositionOrigin.Config), emptyList(), emptyList(), mapType, -1, -1)
                }
                ?: return nestedLeafPoisonProperty(name, leafType, fold.fold.restrictCollision, fold.descriptors.map { it.seed }, nestedOrigins)
            EffectiveProperty(name, leafType, built, if (built is EffectiveComposition) Provenance.Composed else recordLeafProvenance(nestedOrigins[0]), -1, -1)
        }
        is MapValueFold.RecordMerge -> EffectiveProperty(name, leafType, buildRecordMerge(fold, origins, syntheticKey(leafType), poisons, prefix, reaches), recordLeafProvenance(origins[fold.originIndex]), -1, -1)
    }

/** The property of a record leaf whose fold has a structural poison, as [nestedContainerPoison] for a map value. */
private fun nestedLeafPoisonProperty(
    name: String,
    leafType: ResolvedType,
    restrictCollision: Boolean,
    seals: List<SeedOp?>,
    origins: List<CompositionOrigin>,
): EffectiveProperty {
    val (contributors, detail, kind) = nestedPoisonParts(restrictCollision, seals, origins)
    return EffectiveProperty(name, leafType, EffectivePoison(contributors, detail, leafType, -1, -1, kind), Provenance.Composed, -1, -1)
}

/** A key for the [buildRecordMerge] of a record leaf, which has no key. */
private fun syntheticKey(type: ResolvedType): EffectiveValue = EffectiveList(emptyList(), type, -1, -1)

/**
 * The name range of a merged scalar leaf whose winner is [origin]: the range of [value] when the winner is config,
 * else `-1, -1` (`docs/specs/effective-view.md` §8.1).
 *
 * Deliberate: the leaf of a rule keeps `-1, -1`, and not the range of its value (§8.1).
 */
private fun mergedLeafNameRange(origin: CompositionOrigin, value: EffectiveValue): Pair<Int, Int> =
    if (origin == CompositionOrigin.Config) value.loc to value.endLoc else -1 to -1

/**
 * The provenance of a record leaf that [origin] placed: [Provenance.Config] for config, and for a rule a
 * [Provenance.UserDefault], with the label of `docs/specs/composable-defaults-spec.md` §8. A rule origin with no scope,
 * a synthesized one, gives [Provenance.Composed].
 *
 * TODO: Give a [Provenance.Preset] for an origin that carries a preset, as `docs/specs/presets-spec.md` §7 requires.
 * Today the record leaves of a preset render as a default, `(<layer> default for <scope>)`. The property header, the
 * map entry and a scalar property outside the record, from the same preset, name the preset.
 */
private fun recordLeafProvenance(origin: CompositionOrigin): Provenance = when (origin) {
    CompositionOrigin.Config -> Provenance.Config
    is CompositionOrigin.Contribution ->
        origin.scope?.let { Provenance.UserDefault(it, origin.documentName, origin.loc, origin.endLoc, origin.layer) }
            ?: Provenance.Composed
}
// endregion

/**
 * The entry of a scalar value, with its `overrides` and `; also` origins (`docs/specs/composable-defaults-spec.md`
 * §8).
 */
private fun scalarCleanEntry(
    key: EffectiveValue,
    winnerValue: EffectiveValue,
    winnerIndex: Int,
    mentions: List<ScalarMention>,
    origins: List<CompositionOrigin>,
): CleanMapEntry {
    val winnerMention = mentions.first { it.originIndex == winnerIndex }
    val op = if (winnerMention.fromSeed) CompositionOp.SEED else CompositionOp.PUT
    val others = mentions.filter { it.originIndex != winnerIndex }
    val (agreeing, differing) = others.partition { valueEquals(it.value, winnerValue) }
    val overrides = differing.map { origins[it.originIndex] }
    val agrees = agreeing.map { origins[it.originIndex] }
    return CleanMapEntry(key, winnerValue, ElementProvenance(origins[winnerIndex], op), overrides, agrees)
}

// region Plain map values
/**
 * The entries of a plain [EffectiveMap], from the seed of the lone-`seed` [descriptor] of a cell. A nested container
 * value still takes its own node choice (`docs/specs/composable-defaults-spec.md` §8). For example, a bare
 * `deps [groovy: { append [...] }]` is a plain map whose `groovy` entry is an [EffectiveComposedList]. [origin] is the
 * origin of [descriptor], which the elements of such a nested value take.
 */
private fun plainMapEntries(descriptor: MapDescriptor, type: ResolvedMap, origin: CompositionOrigin): List<EffectiveMapEntry> =
    descriptor.seedEntries.map { (k, v) ->
        // The entry spans its key and its value (`docs/specs/effective-view.md` §8.1).
        EffectiveMapEntry(k, plainContributionValue(v, type.value, origin), k.loc, entryEnd(k, v))
    }

/** The end of a written map entry: the end of its value, or of [key] for a synthesized value, whose end is `-1`. */
private fun entryEnd(key: EffectiveValue, value: MapValueContribution): Int =
    maxOf(key.endLoc, value.endLoc)

private fun plainContributionValue(c: MapValueContribution, valueType: ResolvedType, origin: CompositionOrigin): EffectiveValue =
    when (c) {
        is MapValueContribution.Scalar -> c.value
        // This arm projects a union value with its branch as the type, which the casts below require. The type of a
        // value of a union type is its resolved branch (`docs/specs/union-branches.md` §4).
        is MapValueContribution.UnionValue -> plainContributionValue(c.inner, c.branch, origin)
        // A nested container spans its own written range (`docs/specs/effective-view.md` §8.1).
        is MapValueContribution.NestedList ->
            buildListValue(listOf(c.descriptor), listOf(origin), valueType as ResolvedList, c.loc, c.endLoc)
                ?: EffectiveList(emptyList(), valueType, c.loc, c.endLoc)
        is MapValueContribution.NestedMap ->
            buildMapValue(listOf(c.descriptor), listOf(origin), emptyList(), emptyList(), valueType as ResolvedMap, c.loc, c.endLoc)
                ?: EffectiveMap(emptyList(), valueType, c.loc, c.endLoc)
        is MapValueContribution.NestedRecord -> plainRecordValue(c, valueType as ResolvedRecord, origin)
    }

/**
 * The plain [EffectiveRecord] of the record [c] of a lone-`seed` map. Each leaf has the provenance of [origin]
 * ([recordLeafProvenance]), and the name range of its text in the document of [origin] ([EffectiveProperty.nameLoc]).
 * A synthesized leaf has the range `-1`.
 */
private fun plainRecordValue(c: MapValueContribution.NestedRecord, recordType: ResolvedRecord, origin: CompositionOrigin): EffectiveRecord {
    val byName = recordType.properties.associateBy { it.name }
    val props = c.leaves.map { leaf ->
        val leafType = byName.getValue(leaf.name).type
        EffectiveProperty(
            leaf.name, leafType, plainContributionValue(leaf.contribution, leafType, origin),
            recordLeafProvenance(origin), leaf.nameLoc, leaf.nameEndLoc,
        )
    }
    return EffectiveRecord(props, emptyList(), recordType, -1, -1, c.loc, c.endLoc)
}
// endregion
