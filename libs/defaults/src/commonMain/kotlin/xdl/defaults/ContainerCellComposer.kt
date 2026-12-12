package xdl.defaults

import xdl.eval.ContainerOrigin
import xdl.eval.ContainerPoison
import xdl.eval.DiagnosticEscapes
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveValue
import xdl.eval.LeafPoison
import xdl.eval.ListComposedCell
import xdl.eval.ListDescriptor
import xdl.eval.ListFoldResult
import xdl.eval.MapComposedCell
import xdl.eval.MapFoldEntry
import xdl.eval.MapValueFold
import xdl.eval.MapDescriptor
import xdl.eval.MapFoldResult
import xdl.eval.MapOrderConflict
import xdl.eval.MapOrderCycleStep
import xdl.eval.MapOrderPoison
import xdl.eval.MapImage
import xdl.eval.MapValueContribution
import xdl.eval.PoisonContributor
import xdl.eval.PoisonPathStep
import xdl.eval.poisonPathKey
import xdl.eval.ScopeKey
import xdl.eval.SeedOp
import xdl.eval.configSourceLiteral
import xdl.eval.isLoneSeed
import xdl.eval.consultsReaches
import xdl.eval.consultsReachesMap
import xdl.eval.imagesEqual
import xdl.eval.mapEntriesEqual
import xdl.eval.mapEntriesMatch
import xdl.eval.mapImageFor
import xdl.eval.sameElements
import xdl.eval.sameFullDescriptor
import xdl.eval.foldList
import xdl.eval.foldMap
import xdl.eval.Reaches
import xdl.eval.SealVerdict
import xdl.eval.SealWindow
import xdl.eval.reachesOf
import xdl.eval.sealWindowOf
import xdl.eval.renderPrimitiveLiteral
import xdl.eval.renderTypeName
import xdl.eval.valueEquals
import xdl.eval.valueKey

/**
 * The composition of a container cell (`docs/specs/composable-defaults-spec.md` §5 and §6). It computes
 * comparability, poison and order among the contribution points of a `[T]` or `[K: V]` cell, each a
 * [ContainerPoint]. It builds a [ListComposedCell] or a [MapComposedCell]. The fold of the ordered descriptors is
 * [foldList] or [foldMap] in `:xdl-eval` (§2).
 *
 * A container cell folds every point of every layer (§2). No layer hides a lower one, and no rule of a contributor
 * hides a less specific one, as they do in a scalar cell. Apart from the dedup of the copies of one op ([oncePerOp])
 * and of agreeing points ([dedupeAgreeing]), a point leaves the fold only when a `reset` floors it or a `restrict`
 * clips it, through the seal window of the fold (§12.13).
 */
internal object ContainerCellComposer {

    /**
     * A contribution point of a container cell (`docs/specs/composable-defaults-spec.md` §2), which [DefaultsEngine]
     * builds from each candidate of the cell, its `Cand`. Most of its fields become the [ContainerOrigin] that the
     * composed cell carries for it ([containerOrigins]), [keyLabel] its [ContainerOrigin.label].
     */
    class ContainerPoint<D>(
        val layer: LayerId,
        val contributor: ContributorId,
        /**
         * The rank that orders the point among the points of its contributor, lower for the more specific
         * (`docs/specs/composable-defaults-spec.md` §2). It is the specificity rank of the rule with the demotion of
         * its path distance ([ContainerOrigin.rank]), or the rank that the activation of a preset gives its points, at
         * most [DefaultsEntryResolver.RANK_PRESET_ACTIVATION] (`activationRank` in `PresetActivation.kt`).
         */
        val rank: Int,
        val descriptor: D,
        val documentName: String,
        val loc: Int,
        val endLoc: Int,
        val keyLabel: String,
        val scope: ScopeKey,
        val plane: Plane = Plane.Written,
        /**
         * The origin that the cell shows for this point, in place of the origin that [containerOrigins] builds from
         * its fields, or null. It is set for an inherited point, and for a point that the invocation of a preset placed
         * ([ContainerOrigin.foldedAt]), and only for those. An inherited point takes the layer and the contributor of
         * the referencing rule, and shows its definition site (`docs/specs/presets-spec.md` §17.2). It names the
         * referenced preset, so that the cell keeps the name of the innermost preset.
         */
        val displayOrigin: ContainerOrigin? = null,
        /**
         * The composed cell of a referenced layer from which this point is inherited, a [ListComposedCell] or a
         * [MapComposedCell], or null for a point that is not inherited from one. [compareSingle] compares it by
         * identity.
         */
        val inheritedFrom: Any? = null,
        /**
         * The level of the point in [inheritedFrom] ([levels]), which orders two points of that cell ([compareSingle]).
         */
        val inheritedLevel: Int = 0,
        /**
         * The agreeing points that [dedupeAgreeing] collapses to this survivor, the survivor included, or null for a
         * point that stands for itself only. [compare] relates the whole group, so the choice of the survivor changes
         * no relation (`docs/specs/composable-defaults-spec.md` §12.7).
         *
         * Deliberate: the group is a field of the survivor, and the scans do not walk the points before the dedup.
         * [compare] and [compareBackers] are then the only readers of a group. §12.7 allows either shape.
         */
        val backers: List<ContainerPoint<D>>? = null,
    ) {
        val backerGroup: List<ContainerPoint<D>> get() = backers ?: listOf(this)
    }

    // region Comparability
    /** The relation of one point to another in the fold order of a cell ([compare]). */
    private enum class Rel { ABOVE, BELOW, INCOMPARABLE }

    /**
     * The relation of [a] to [b] in the fold order of the cell (`docs/specs/composable-defaults-spec.md` §2). The
     * fronts, the linearization ([topologicalOrder]) and the scans of a cell relate its points with it, directly or
     * through a [RelMatrix]. Each of them then relates the group of a survivor of [dedupeAgreeing] as a whole
     * ([compareBackers]).
     */
    private fun <D> compare(a: ContainerPoint<D>, b: ContainerPoint<D>, layers: Layers, authority: AuthorityOrder): Rel =
        if (a.backers == null && b.backers == null) compareSingle(a, b, layers, authority) else compareBackers(a, b, layers, authority)

    /**
     * The relation of [a] to [b] when either stands for a group ([ContainerPoint.backers]). [a] is below [b] when every
     * point of its group is below some point of the group of [b] ([allDominatedByAny]), and not the converse.
     *
     * Deliberate: one point of the other group is enough to place a point below it
     * (`docs/specs/composable-defaults-spec.md` §12.7). The test does not require every pair of the two groups to agree
     * on a direction.
     */
    private fun <D> compareBackers(a: ContainerPoint<D>, b: ContainerPoint<D>, layers: Layers, authority: AuthorityOrder): Rel {
        val aBelowB = allDominatedByAny(a.backerGroup, b.backerGroup, layers, authority)
        val bBelowA = allDominatedByAny(b.backerGroup, a.backerGroup, layers, authority)
        return when {
            aBelowB && !bBelowA -> Rel.BELOW
            bBelowA && !aBelowB -> Rel.ABOVE
            // Neither group is below the other. Both cannot be, since that would make a cycle in the fold order
            // (`docs/specs/composable-defaults-spec.md` §12.7).
            else -> Rel.INCOMPARABLE
        }
    }

    private fun <D> allDominatedByAny(xs: List<ContainerPoint<D>>, ys: List<ContainerPoint<D>>, layers: Layers, authority: AuthorityOrder): Boolean =
        xs.all { x -> ys.any { y -> compareSingle(x, y, layers, authority) == Rel.BELOW } }

    /**
     * The relation of [a] to [b] by the fold order of `docs/specs/composable-defaults-spec.md` §2. Where layer and
     * authority leave the two unordered, the plane orders them ([Plane], `docs/specs/presets-spec.md` §17.2). Within
     * one contributor, the plane orders them before rank ([Plane.above]). Between contributors, a written point is
     * above an inherited one, and two inherited points are unordered ([Plane.writtenAbove]).
     *
     * Two points of one inherited cell with one contributor, one plane and one rank are ordered by their level in that
     * cell ([ContainerPoint.inheritedLevel]). The new fold then keeps the order of the cell
     * (`docs/specs/presets-spec.md` §6.3).
     */
    private fun <D> compareSingle(a: ContainerPoint<D>, b: ContainerPoint<D>, layers: Layers, authority: AuthorityOrder): Rel {
        val pa = layers.precedence(a.layer)
        val pb = layers.precedence(b.layer)
        if (pa != pb) return if (pa > pb) Rel.ABOVE else Rel.BELOW
        if (a.contributor == b.contributor) {
            if (a.plane != b.plane) return planeRel(a, b)
            if (a.rank == b.rank) {
                if (a.inheritedFrom == null || a.inheritedFrom !== b.inheritedFrom || a.inheritedLevel == b.inheritedLevel) return Rel.INCOMPARABLE
                return if (a.inheritedLevel > b.inheritedLevel) Rel.ABOVE else Rel.BELOW
            }
            return if (a.rank < b.rank) Rel.ABOVE else Rel.BELOW
        }
        return when (authority.compare(a.contributor, b.contributor)) {
            Authority.ABOVE -> Rel.ABOVE
            Authority.BELOW -> Rel.BELOW
            Authority.INCOMPARABLE -> if (a.plane.writtenAbove(b.plane)) Rel.ABOVE else if (b.plane.writtenAbove(a.plane)) Rel.BELOW else Rel.INCOMPARABLE
        }
    }

    /**
     * The level of each of the [size] points of a composed cell, in the order of its points. It is the length of the
     * longest chain of the cell's points strictly below the point, by the [reachableBelow] of the cell
     * ([ListComposedCell.reachableBelow]), or the place of the point in the fold order when that is null
     * (`docs/specs/presets-spec.md` §6.3).
     */
    fun levels(size: Int, reachableBelow: List<List<Int>>?): IntArray {
        val level = IntArray(size)
        for (i in 0 until size) {
            level[i] = if (reachableBelow == null) i else reachableBelow[i].maxOfOrNull { level[it] + 1 } ?: 0
        }
        return level
    }

    /** The relation of [a] to [b], two points on different planes: written above referenced above refined ([Plane]). */
    private fun <D> planeRel(a: ContainerPoint<D>, b: ContainerPoint<D>): Rel =
        if (a.plane.above(b.plane)) Rel.ABOVE else Rel.BELOW
    // endregion

    // region Canonical order
    /**
     * The key by which [topologicalOrder] picks the next point among those that the fold order leaves free, a tiebreak
     * and never a resolution (`docs/specs/composable-defaults-spec.md` §2). Among them, a `reset` takes the lowest
     * place and a `restrict` the highest ([seedRank]), and the identity of the point orders the rest.
     */
    private fun <D> canonicalKey(p: ContainerPoint<D>, seedRank: (D) -> Int): List<Comparable<*>> =
        listOf(seedRank(p.descriptor), p.contributor.id, p.documentName, p.loc)

    /**
     * The canonical identity of a point (`docs/specs/composable-defaults-spec.md` §12.7 and §12.11). The groups of
     * [dedupeAgreeing] and their survivors depend through it on the set of points, and not on the order of the caller.
     * So does the order of the sides of a poison ([canonicallyAfter]). `compareContributorOrigin` in
     * `ContainerProjection.kt` keeps its shape for the poison of a nested fold (§12.11).
     *
     * Deliberate: it has no [seedRank], unlike [canonicalKey]. Only the linearization ([topologicalOrder]) reads that
     * rank, and [dedupeAgreeing] runs before it.
     */
    private fun <D> identityKey(p: ContainerPoint<D>): List<Comparable<*>> =
        listOf(p.contributor.id, p.keyLabel, p.documentName, p.loc)

    private object ComparableListComparator : Comparator<List<Comparable<*>>> {
        @Suppress("UNCHECKED_CAST") // a key comes from one function, so the items at an index share a type
        override fun compare(a: List<Comparable<*>>, b: List<Comparable<*>>): Int {
            for (i in a.indices) {
                val c = (a[i] as Comparable<Any>).compareTo(b[i])
                if (c != 0) return c
            }
            return 0
        }
    }

    private fun seedRank(seed: SeedOp?): Int = when (seed) {
        SeedOp.RESET -> 0
        null, SeedOp.SEED -> 1
        SeedOp.RESTRICT -> 2
    }
    // endregion

    // region Fold order
    /**
     * The relation of every two points of a cell, which [topologicalOrder] computes once, indexed by the place of each
     * point in [ordered]. The scans after the linearization ([topologicalOrder]) read it, and call no [compare]. The
     * scans of the seed axis ([findSeedConflict]) run before the linearization, and call [compare].
     *
     * [table] keeps the order of the points before the linearization, so that no second table is built. [perm] maps a
     * place in [ordered] to its index there.
     */
    private class RelMatrix<D>(val ordered: List<ContainerPoint<D>>, private val n: Int, private val table: Array<Rel>, private val perm: IntArray) {
        fun rel(i: Int, j: Int): Rel = table[perm[i] * n + perm[j]]
    }

    /**
     * The linearization of the fold order over [points], lowest priority first, with the relation of every two points
     * ([RelMatrix]). It runs Kahn's algorithm, and places at each step the point with the least [key] among those
     * whose predecessors are placed. [key] orders only the points that the fold order leaves free.
     *
     * Deliberate: the table is a flat array of `n * n` relations, and not an array of rows. On the contributor counts
     * of `CompositionBenchmark` in `:benchmark`, the flat array was faster (measurement not recorded).
     */
    private fun <D> topologicalOrder(
        points: List<ContainerPoint<D>>,
        layers: Layers,
        authority: AuthorityOrder,
        key: (ContainerPoint<D>) -> List<Comparable<*>>,
    ): RelMatrix<D> {
        val n = points.size
        val table = Array(n * n) { idx ->
            val i = idx / n
            val j = idx % n
            if (i == j) Rel.INCOMPARABLE else compare(points[i], points[j], layers, authority)
        }

        // The number of points below each point, which must precede it.
        val indegree = IntArray(n)
        for (i in 0 until n) for (j in 0 until n) if (i != j && table[i * n + j] == Rel.BELOW) indegree[j]++

        val placed = BooleanArray(n)
        val perm = IntArray(n) // the index in `points` of the point at each place
        for (step in 0 until n) {
            var best = -1
            var bestKey: List<Comparable<*>>? = null
            for (i in 0 until n) {
                if (placed[i] || indegree[i] != 0) continue
                val k = key(points[i])
                if (bestKey == null || ComparableListComparator.compare(k, bestKey) < 0) {
                    best = i
                    bestKey = k
                }
            }
            placed[best] = true
            perm[step] = best
            for (j in 0 until n) if (!placed[j] && table[best * n + j] == Rel.BELOW) indegree[j]--
        }

        val ordered = perm.map { points[it] }
        return RelMatrix(ordered, n, table, perm)
    }

    /**
     * The seal window of the fold of [ordered], by the [sealWindowOf] that [foldList] and [foldMap] call
     * (`docs/specs/composable-defaults-spec.md` §5.1 and §6.1). The scans of the prepends and appends of a list and of
     * the keys of a map read it. A point that a seal excludes then takes part in no conflict (§5.4).
     * [windowInversionPoison] names the seals in conflict from it.
     *
     * The scans test each index with [SealWindow.includes] (§12.13). After [findSeedConflict], the only placement of
     * seals left for its verdict is a comparable `reset` above a `restrict`.
     */
    private fun <T> sealWindow(ordered: List<T>, seed: (T) -> SeedOp?, agree: (T, T) -> Boolean, reaches: Reaches): SealWindow =
        sealWindowOf(ordered.size, { seed(ordered[it]) }, { a, b -> agree(ordered[a], ordered[b]) }, reaches)

    /**
     * The strictly-below mask of the cell ([ListComposedCell.reachableBelow]): for each place in [RelMatrix.ordered],
     * the places of the points below it in the fold order (`docs/specs/composable-defaults-spec.md` §12.7). The
     * composition builds it once for each cell, and not at each evaluation.
     */
    private fun <D> computeReachableBelow(relMatrix: RelMatrix<D>): List<List<Int>> {
        val ordered = relMatrix.ordered
        return ordered.indices.map { i ->
            val below = ArrayList<Int>(ordered.size)
            for (j in ordered.indices) {
                if (j != i && relMatrix.rel(j, i) == Rel.BELOW) below += j
            }
            below.toList()
        }
    }

    /** The origins of [ordered], as a composed cell carries them; see [ContainerPoint.displayOrigin]. */
    private fun <D> containerOrigins(ordered: List<ContainerPoint<D>>): List<ContainerOrigin> =
        ordered.map {
            it.displayOrigin
                ?: ContainerOrigin(it.documentName, it.loc, it.endLoc, it.layer.label, it.keyLabel, it.rank, it.scope, contributor = it.contributor.id)
        }
    // endregion

    // region Dedup of agreeing points
    /**
     * [points], with one point for each descriptor (`docs/specs/presets-spec.md` §6.4). Two points with one descriptor
     * object are one written op that two routes bring, and not two contributions that agree. For example, a refinement
     * whose base and body both reference one preset brings the ops of that preset twice, on two planes. Of the copies
     * of an op, it keeps the copy that ranks highest, so that the op folds where its highest route places it. It
     * returns [points] itself when no descriptor repeats.
     *
     * Deliberate: a point is matched by the identity of its descriptor, and not by its value. No fold, merge or
     * inheritance copies a descriptor, and two written ops have two descriptors, which can be equal.
     */
    private fun <D> oncePerOp(points: List<ContainerPoint<D>>, layers: Layers, authority: AuthorityOrder): List<ContainerPoint<D>> {
        if (points.size < 2) return points
        val firstIndex = identityMapOf<D, Int>(points.size)
        var repeats = false
        for (i in points.indices) if (firstIndex.put(points[i].descriptor, i) != null) repeats = true
        if (!repeats) return points
        val best = identityMapOf<D, ContainerPoint<D>>(points.size)
        for (p in points) {
            val prior = best[p.descriptor]
            if (prior == null || compareSingle(p, prior, layers, authority) == Rel.ABOVE) best[p.descriptor] = p
        }
        val out = ArrayList<ContainerPoint<D>>(best.size)
        for (p in points) if (best[p.descriptor] === p) out += p
        return out
    }

    /**
     * [points], with each group of agreeing points that the fold order leaves incomparable collapsed to one survivor
     * (`docs/specs/composable-defaults-spec.md` §12.2). One instance of an agreeing value stands (§5.4 and §6.4).
     * The survivor carries its group as [ContainerPoint.backers]. This function never collapses points that the fold
     * order relates, since they compose in that order.
     *
     * A point joins a group only when it agrees with the group and is incomparable to every member. Each group is then
     * a clique (§12.10). The pass that forms the groups runs in [identityKey] order. The groups and their survivors
     * then depend on the set of points, and not on the order of the caller (§12.7). The result keeps the order of the
     * caller, each group at the place of its first member in [points].
     *
     * It reports no redundant point, which [DefaultsEngine] reports over the points before the dedup (§12.6).
     */
    private fun <D> dedupeAgreeing(
        points: List<ContainerPoint<D>>,
        layers: Layers,
        authority: AuthorityOrder,
        agrees: (D, D) -> Boolean,
    ): List<ContainerPoint<D>> {
        val canonical = points.sortedWith { a, b -> ComparableListComparator.compare(identityKey(a), identityKey(b)) }
        val survivors = ArrayList<ContainerPoint<D>>() // one per group
        val backersOf = ArrayList<MutableList<ContainerPoint<D>>>() // the group of each survivor
        val groupIndexOf = HashMap<ContainerPoint<D>, Int>(points.size) // by identity, the index of each point's group
        var anyGrouped = false
        outer@ for (p in canonical) {
            for (idx in survivors.indices) {
                val survivor = survivors[idx]
                val group = backersOf[idx]
                // Agreement is transitive, so the survivor stands for the payload of the group. Incomparability is
                // not, so the test compares `p` with every member (`docs/specs/composable-defaults-spec.md` §12.10).
                if (agrees(survivor.descriptor, p.descriptor) && group.all { compareSingle(it, p, layers, authority) == Rel.INCOMPARABLE }) {
                    group += p
                    groupIndexOf[p] = idx
                    anyGrouped = true
                    continue@outer
                }
            }
            groupIndexOf[p] = survivors.size
            survivors += p
            backersOf += mutableListOf(p)
        }
        if (!anyGrouped) return points
        val emittedGroups = HashSet<Int>(survivors.size)
        val result = ArrayList<ContainerPoint<D>>(survivors.size)
        for (p in points) {
            val idx = groupIndexOf.getValue(p)
            if (emittedGroups.add(idx)) {
                val backers = backersOf[idx]
                result += if (backers.size == 1) survivors[idx] else withBackers(survivors[idx], backers)
            }
        }
        return result
    }

    /** A copy of [survivor] that stands for [backers], its group with the survivor included. */
    private fun <D> withBackers(survivor: ContainerPoint<D>, backers: List<ContainerPoint<D>>): ContainerPoint<D> =
        ContainerPoint(
            survivor.layer, survivor.contributor, survivor.rank, survivor.descriptor,
            survivor.documentName, survivor.loc, survivor.endLoc, survivor.keyLabel, survivor.scope,
            survivor.plane, survivor.displayOrigin, survivor.inheritedFrom, survivor.inheritedLevel,
            backers = backers,
        )
    // endregion

    // region Conflict predicates
    /**
     * Whether the map payloads [a] and [b] have the same keys, and no conflict at any key ([conflictKind]). It tests a
     * conflict, and not agreement. Two compound values that write different leaves do not conflict, and are not equal
     * ([mapSeedPayloadsAgree]).
     */
    private fun sameMapEntries(
        a: List<Pair<EffectiveValue, MapValueContribution>>,
        b: List<Pair<EffectiveValue, MapValueContribution>>,
    ): Boolean = mapEntriesMatch(a, b) { va, vb -> conflictKind(va, vb) == null }

    /**
     * The kind of a conflict at a leaf: [SEED] between seed-setting ops, [STICKY] between prepends or appends, [PLAIN]
     * between two scalars or two branches. [detailFor] names the opposite plane only for [STICKY], and nothing reads
     * the difference between [SEED] and [PLAIN].
     */
    private enum class ConflictKind { SEED, STICKY, PLAIN }

    /**
     * Whether two list descriptors that both set the seed disagree on its payload, whatever their seed-setting ops
     * (`docs/specs/composable-defaults-spec.md` §12.13).
     */
    private fun listSeedConflicts(a: ListDescriptor, b: ListDescriptor): Boolean =
        a.seed != null && b.seed != null && !sameElements(a.seedElements, b.seedElements)

    private fun listStickyConflicts(a: ListDescriptor, b: ListDescriptor): Boolean {
        if (a.prepend.isNotEmpty() && b.prepend.isNotEmpty() && !sameElements(a.prepend, b.prepend)) return true
        if (a.append.isNotEmpty() && b.append.isNotEmpty() && !sameElements(a.append, b.append)) return true
        return false
    }

    private fun listConflictKind(a: ListDescriptor, b: ListDescriptor): ConflictKind? = when {
        listSeedConflicts(a, b) -> ConflictKind.SEED
        listStickyConflicts(a, b) -> ConflictKind.STICKY
        else -> null
    }

    /**
     * Whether two map descriptors that both set the seed conflict on its payload ([sameMapEntries]). A map has no
     * prepends or appends. The keys of the `put`s compose when disjoint, and [conflictKind] tests a key that both maps
     * write apart (`docs/specs/composable-defaults-spec.md` §6.4).
     */
    private fun mapSeedConflicts(a: MapDescriptor, b: MapDescriptor): Boolean =
        a.seed != null && b.seed != null && !sameMapEntries(a.seedEntries, b.seedEntries)

    /**
     * Whether two map seeds agree, by equality ([mapEntriesEqual]). The cell ([resolveMap]) and a nested map leaf
     * ([scanLeaf]) both call it.
     *
     * Deliberate: the test is equality, and not the absence of conflict ([sameMapEntries]). A seed replaces the whole
     * map, and [foldMap] takes the seed of only the highest seed-setter of its window. Two seeds with the same keys
     * whose compound values do not conflict still write two different maps. Agreement would drop one of them, by the
     * pick of the linearization ([topologicalOrder]).
     *
     * Deliberate: one function serves both levels, and not a copy at each, so that the two cannot read agreement
     * differently.
     */
    private fun mapSeedPayloadsAgree(a: MapDescriptor, b: MapDescriptor): Boolean =
        mapEntriesEqual(a.seedEntries, b.seedEntries)
    // endregion

    // region Conflicts at the leaves of a map value
    /**
     * The kind of the first conflict between the map values [a] and [b], or null when they do not conflict
     * (`docs/specs/composable-defaults-spec.md` §6.4). A record conflicts at a leaf that both write, and a nested map
     * at a key that both write. Two nested maps whose seeds conflict ([mapSeedConflicts]) conflict as a whole. A scalar
     * or a list conflicts as a whole, since a list element has no identity (§6). A change of union branch is a conflict
     * of the whole value (§7).
     */
    private fun conflictKind(a: MapValueContribution, b: MapValueContribution): ConflictKind? = when {
        a is MapValueContribution.Scalar && b is MapValueContribution.Scalar ->
            if (!valueEquals(a.value, b.value)) ConflictKind.PLAIN else null
        a is MapValueContribution.UnionValue && b is MapValueContribution.UnionValue ->
            if (a.branch != b.branch) ConflictKind.PLAIN else conflictKind(a.inner, b.inner)
        a is MapValueContribution.NestedList && b is MapValueContribution.NestedList ->
            listConflictKind(a.descriptor, b.descriptor)
        a is MapValueContribution.NestedMap && b is MapValueContribution.NestedMap ->
            if (mapSeedConflicts(a.descriptor, b.descriptor)) {
                ConflictKind.SEED
            } else {
                val imageA = descriptorImage(a.descriptor)
                val imageB = descriptorImage(b.descriptor)
                sharedMapKeys(a.descriptor, b.descriptor).firstNotNullOfOrNull { key ->
                    conflictKind(imageA.getValue(valueKey(key)).second, imageB.getValue(valueKey(key)).second)
                }
            }
        a is MapValueContribution.NestedRecord && b is MapValueContribution.NestedRecord -> {
            val bByName = b.leaves.associate { it.name to it.contribution }
            a.leaves.firstNotNullOfOrNull { (name, va) -> bByName[name]?.let { vb -> conflictKind(va, vb) } }
        }
        else -> null // not reached, since the mentions of a key share the case of the value type
    }

    /**
     * A mention of one leaf, by the point in the window that writes it. [index] is the place of that point in
     * [RelMatrix.ordered], and [value] the value it writes at the leaf.
     */
    private class LeafMention(val index: Int, val value: MapValueContribution)

    /**
     * Adds to [out] the poisons at [prefix] and below it, from the [mentions] of the value at [prefix]
     * (`docs/specs/composable-defaults-spec.md` §6.4). A path takes one poison, the first found ([seen]). Each kind of
     * value escapes by its own algebra (§6.4). The kinds of value:
     *
     * - A scalar takes the replace algebra. A mention below another mention of the leaf takes no part
     *   ([maximalFrontBy]), so a higher mention or an authority edge dissolves the conflict.
     * - A list checks its seals as a cell does ([leafSeedConflict]), then scans its mentions in its seal window
     *   ([leafWindow]). The mentions are not reduced to a front, since a higher `append` does not replace a lower one.
     * - A nested map checks its seals the same way, then scans each key of its window apart, so disjoint keys compose.
     * - A record scans each leaf apart, so a sibling of a resolved leaf can still poison.
     * - A union takes the branch of its front, then scans the mentions of that branch and of each record branch; see
     *   the comment of its arm.
     */
    private fun scanLeaf(
        relMatrix: RelMatrix<MapDescriptor>,
        mentions: List<LeafMention>,
        prefix: List<PoisonPathStep>,
        seen: MutableSet<List<Any>>,
        out: MutableList<LeafPoison>,
    ) {
        if (mentions.size < 2) return
        when (mentions.first().value) {
            is MapValueContribution.NestedRecord -> {
                val byName = LinkedHashMap<String, MutableList<LeafMention>>()
                for (m in mentions) {
                    val rec = m.value as? MapValueContribution.NestedRecord ?: continue
                    for (leaf in rec.leaves) byName.getOrPut(leaf.name) { ArrayList() } += LeafMention(m.index, leaf.contribution)
                }
                for ((name, sub) in byName) {
                    scanLeaf(relMatrix, sub, prefix + PoisonPathStep.Leaf(name), seen, out)
                }
            }
            is MapValueContribution.NestedMap -> {
                val seedOf = { v: MapValueContribution -> (v as? MapValueContribution.NestedMap)?.descriptor?.seed }
                // A seed replaces the whole nested map, so a conflict of seeds poisons it at `prefix`, and the scan
                // stops. Seeds agree by `mapSeedPayloadsAgree`, as at the cell.
                val seedConflict = leafSeedConflict(relMatrix, mentions, seedOf) { a, b ->
                    val da = (a as? MapValueContribution.NestedMap)?.descriptor
                    val db = (b as? MapValueContribution.NestedMap)?.descriptor
                    da == null || db == null || mapSeedPayloadsAgree(da, db)
                }
                if (seedConflict != null) {
                    emitSeedConflict(relMatrix, mentions, seedConflict, prefix, seen, out)
                    return
                }
                val window = leafWindow(relMatrix, mentions, seedOf)
                for ((key, sub) in subKeyMentions(window)) {
                    scanLeaf(relMatrix, sub, prefix + PoisonPathStep.Key(key), seen, out)
                }
            }
            is MapValueContribution.NestedList -> {
                val seedOf = { v: MapValueContribution -> (v as? MapValueContribution.NestedList)?.descriptor?.seed }
                val seedConflict = leafSeedConflict(relMatrix, mentions, seedOf) { a, b ->
                    val da = (a as? MapValueContribution.NestedList)?.descriptor
                    val db = (b as? MapValueContribution.NestedList)?.descriptor
                    da == null || db == null || sameElements(da.seedElements, db.seedElements)
                }
                if (seedConflict != null) {
                    emitSeedConflict(relMatrix, mentions, seedConflict, prefix, seen, out)
                    return
                }
                emitPairwise(relMatrix, leafWindow(relMatrix, mentions, seedOf), prefix, seen, out)
            }
            // The union branch rule of `docs/specs/composable-defaults-spec.md` §7. A change of branch is a statement
            // about the whole value, so the front of the mentions picks the branch, by the replace algebra. A front
            // that holds two branches poisons the value at `prefix`. The arm then scans a group of the mentions of one
            // branch as a value of that branch, a record by its leaves.
            //
            // Deliberate: a group keeps every mention of its branch, and not only those of the front. A higher
            // mention that writes no leaf does not hide a lower one that writes it, as in the record arm.
            //
            // Deliberate: the arm also scans a record group of a branch that does not win the front, and not only the
            // group of the winning branch. At projection, the descriptor of the configuration joins the fold at the
            // top (§6.4), and can take any branch that a mention writes. A conflict of two rules in that group then
            // poisons, as §7 and §12.6 require. The fold does not pick one of their writes by the linearization
            // (`topologicalOrder`). The projection places only a poison whose path the fold with the configuration
            // reaches (`survivingLeafPoisons` in `EvaluatorImpl.kt`). A poison at a path stands in place of the value
            // there, and of the poisons below it (`buildMapValue` in `ContainerProjection.kt`).
            //
            // The arm skips a scalar group of a branch that does not win the front. Its payload is a whole value. It
            // shows only when it wins the front, or when that branch is written in the configuration and resolves the
            // value.
            is MapValueContribution.UnionValue -> {
                val front = maximalFrontBy(mentions) { a, b -> relMatrix.rel(a.index, b.index) }
                val branchOf = { m: LeafMention -> (m.value as MapValueContribution.UnionValue).branch }
                val multiBranchFront = front.map(branchOf).distinct().size > 1
                if (multiBranchFront) emitPairwise(relMatrix, front, prefix, seen, out)
                val winning = if (multiBranchFront) null else branchOf(front.first())
                val byBranch = LinkedHashMap<Any, MutableList<LeafMention>>()
                for (m in mentions) {
                    val u = m.value as MapValueContribution.UnionValue
                    byBranch.getOrPut(u.branch) { ArrayList() } += LeafMention(m.index, u.inner)
                }
                for ((branch, group) in byBranch) {
                    if (branch == winning || group.first().value is MapValueContribution.NestedRecord) {
                        scanLeaf(relMatrix, group, prefix, seen, out)
                    }
                }
            }
            is MapValueContribution.Scalar -> {
                val front = maximalFrontBy(mentions) { a, b -> relMatrix.rel(a.index, b.index) }
                emitPairwise(relMatrix, front, prefix, seen, out)
            }
        }
    }

    /**
     * The conflict of the seed axis of a list or map leaf, or null when the axis is clean
     * (`docs/specs/composable-defaults-spec.md` §6.4). It is [findSeedConflictBy] over [mentions], and holds their
     * indices. A mention takes the relation of its point. [leafWindow] reads the seals of the leaf only after this
     * check.
     */
    private fun leafSeedConflict(
        relMatrix: RelMatrix<MapDescriptor>,
        mentions: List<LeafMention>,
        seed: (MapValueContribution) -> SeedOp?,
        agrees: (MapValueContribution, MapValueContribution) -> Boolean,
    ): SeedConflict? = findSeedConflictBy(
        mentions,
        rel = { a, b -> relMatrix.rel(a.index, b.index) },
        seed = { seed(it.value) },
        agrees = { a, b -> agrees(a.value, b.value) },
    )

    /**
     * Adds to [out] the poison of the conflict between the mentions [a] and [b] at [prefix], when [prefix] has no
     * poison yet. [detailOverride] replaces the detail of [detailFor] for a comparable restrict collision, whose
     * escapes differ ([RESTRICT_COLLISION_DETAIL]).
     */
    private fun emitConflict(
        ordered: List<ContainerPoint<MapDescriptor>>,
        a: LeafMention,
        b: LeafMention,
        kind: ConflictKind,
        prefix: List<PoisonPathStep>,
        seen: MutableSet<List<Any>>,
        out: MutableList<LeafPoison>,
        detailOverride: String? = null,
    ) {
        if (seen.add(prefix.poisonPathKey())) {
            val detail = detailOverride?.let { structuralDetail(it) }
                ?: pairDetail(ordered, a.index, b.index, sticky = kind == ConflictKind.STICKY)
            out += LeafPoison(prefix, poisonFromKeyValue(ordered, a.index, b.index, detail, a.value, b.value))
        }
    }

    /**
     * Adds to [out] the poison of the conflict of the seed axis [conflict], which [leafSeedConflict] finds among
     * [mentions] ([emitConflict]).
     */
    private fun emitSeedConflict(
        relMatrix: RelMatrix<MapDescriptor>,
        mentions: List<LeafMention>,
        conflict: SeedConflict,
        prefix: List<PoisonPathStep>,
        seen: MutableSet<List<Any>>,
        out: MutableList<LeafPoison>,
    ) = emitConflict(
        relMatrix.ordered, mentions[conflict.i], mentions[conflict.j], ConflictKind.SEED, prefix, seen, out,
        detailOverride = if (conflict.restrictCollision) RESTRICT_COLLISION_DETAIL else null,
    )

    /** Adds to [out] the poison of the first incomparable pair of [mentions] that conflicts ([emitConflict]). */
    private fun emitPairwise(
        relMatrix: RelMatrix<MapDescriptor>,
        mentions: List<LeafMention>,
        prefix: List<PoisonPathStep>,
        seen: MutableSet<List<Any>>,
        out: MutableList<LeafPoison>,
    ) {
        for (a in mentions.indices) for (b in a + 1 until mentions.size) {
            if (relMatrix.rel(mentions[a].index, mentions[b].index) != Rel.INCOMPARABLE) continue
            val kind = conflictKind(mentions[a].value, mentions[b].value) ?: continue
            emitConflict(relMatrix.ordered, mentions[a], mentions[b], kind, prefix, seen, out)
            return
        }
    }

    /**
     * The mentions in the seal window of the leaf (`docs/specs/composable-defaults-spec.md` §6.4), from which a seal
     * excludes a mention by the reach of its point (§12.13). A caller calls it only after [leafSeedConflict] finds no
     * conflict, so it compares no payloads.
     */
    private fun leafWindow(relMatrix: RelMatrix<MapDescriptor>, mentions: List<LeafMention>, seed: (MapValueContribution) -> SeedOp?): List<LeafMention> {
        val window = sealWindowOf(
            mentions.size,
            { seed(mentions[it].value) },
            payloadsAgree = { _, _ -> true },
            reaches = { remover, origin -> relMatrix.rel(mentions[origin].index, mentions[remover].index) == Rel.BELOW },
        )
        // TODO: Report a comparable `reset` above a `restrict` of the leaf as a poison of the leaf, as for the same
        // seals of a whole cell. Today an inverted window keeps every mention, and no scan reports the comparable pair.
        // The composition then gives no warning, where a whole cell gives one. The projection still reports the error.
        if (window.verdict != SealVerdict.CLEAN) return mentions
        return mentions.filterIndexed { i, _ -> window.includes(i) }
    }

    /**
     * The mentions of each key of the nested maps of [mentions], by [descriptorImage]. A key that one mention writes
     * takes part in no conflict (`docs/specs/composable-defaults-spec.md` §6.4).
     */
    private fun subKeyMentions(mentions: List<LeafMention>): List<Pair<EffectiveValue, List<LeafMention>>> {
        val byKey = LinkedHashMap<Any, Pair<EffectiveValue, MutableList<LeafMention>>>()
        for (m in mentions) {
            val d = (m.value as? MapValueContribution.NestedMap)?.descriptor ?: continue
            for ((vk, kv) in descriptorImage(d)) byKey.getOrPut(vk) { kv.first to ArrayList() }.second += LeafMention(m.index, kv.second)
        }
        return byKey.values.toList()
    }

    /** The keys that both [a] and [b] write, by [valueKey], in the order of their first entry in [a]. */
    private fun sharedMapKeys(a: MapDescriptor, b: MapDescriptor): List<EffectiveValue> {
        val bKeys = (b.seedEntries + b.put).mapTo(HashSet()) { valueKey(it.first) }
        val seen = HashSet<Any>()
        return (a.seedEntries + a.put).mapNotNull { (k, _) ->
            val kk = valueKey(k)
            if (kk in bKeys && seen.add(kk)) k else null
        }
    }
    // endregion

    // region The seed axis
    /**
     * The items that no other item of [items] is above, by [rel]. Two of them are incomparable, since one would
     * otherwise be below the other. It serves the points of a cell and the mentions of a leaf alike.
     */
    private fun <T> maximalFrontBy(items: List<T>, rel: (T, T) -> Rel): List<T> =
        items.filter { p -> items.none { q -> q !== p && rel(p, q) == Rel.BELOW } }

    /**
     * The items that no other item of [items] is below, by [rel]. [findSeedConflictBy] still tests a `restrict` that is
     * not in this front, as the higher of a comparable restrict collision.
     */
    private fun <T> minimalFrontBy(items: List<T>, rel: (T, T) -> Rel): List<T> =
        maximalFrontBy(items) { a, b -> rel(b, a) }

    /** The first pair of [front] that does not agree, as a conflict of their indices in [points], or null. */
    private fun <T> pairwiseSeedPoison(
        points: List<T>,
        front: List<T>,
        agrees: (T, T) -> Boolean,
    ): SeedConflict? {
        for (a in front.indices) for (b in a + 1 until front.size) {
            if (!agrees(front[a], front[b])) {
                return SeedConflict(points.indexOfIdentity(front[a]), points.indexOfIdentity(front[b]))
            }
        }
        return null
    }

    /**
     * A conflict of the seed axis between the items at [i] and [j] of the caller's list. [restrictCollision] marks a
     * comparable restrict collision, whose detail is [RESTRICT_COLLISION_DETAIL], and not one of [detailFor].
     */
    private class SeedConflict(val i: Int, val j: Int, val restrictCollision: Boolean = false)

    /**
     * The index of [x] by identity.
     *
     * Deliberate: it does not call `indexOf`, which compares by `equals`. Neither [ContainerPoint] nor [LeafMention]
     * defines `equals`, and the identity test does not depend on that.
     */
    private fun <T> List<T>.indexOfIdentity(x: T): Int = indexOfFirst { it === x }

    /**
     * The first conflict of the seed axis among [points], or null when the axis is clean
     * (`docs/specs/composable-defaults-spec.md` §5.4, §6.4 and §12.13). Two incomparable seed-setters of any kinds
     * whose payloads differ poison. A seed-setter that a seal excludes, or that another of its kind dominates, never
     * sets the seed, and takes part in no conflict. A `reset` at a strictly higher point then dissolves a conflict
     * below it (§5.4). The exception is a `restrict` above a `restrict` with another payload, which collides with it
     * (§5.4).
     *
     * It scans only the fronts, the highest `reset`s ([maximalFrontBy]), the lowest `restrict`s ([minimalFrontBy])
     * and the highest `seed`s that no seal excludes. It also scans each `restrict` above a `restrict` of that front.
     *
     * Deliberate: one function serves a cell and a leaf of a map value ([leafSeedConflict]), and not a copy at each.
     * The two levels then check the seals alike (§6.4).
     */
    private fun <T> findSeedConflictBy(
        points: List<T>,
        rel: (T, T) -> Rel,
        seed: (T) -> SeedOp?,
        agrees: (T, T) -> Boolean,
    ): SeedConflict? {
        val resets = ArrayList<T>()
        val restricts = ArrayList<T>()
        val seeds = ArrayList<T>()
        for (p in points) {
            when (seed(p)) {
                SeedOp.RESET -> resets += p
                SeedOp.RESTRICT -> restricts += p
                SeedOp.SEED -> seeds += p
                null -> {}
            }
        }

        val resetFront = maximalFrontBy(resets, rel)
        pairwiseSeedPoison(points, resetFront, agrees)?.let { return it }

        val restrictFront = minimalFrontBy(restricts, rel)
        pairwiseSeedPoison(points, restrictFront, agrees)?.let { return it }

        // A comparable restrict collision (`docs/specs/composable-defaults-spec.md` §5.4). The front of the `reset`s
        // resolves their conflicts, since two `reset`s nest. The front of the `restrict`s does not, since a lock
        // forbids a change above it, and a higher lock with another payload contradicts it. `rel` is the fold order and
        // not the linearization, so the test is deterministic. Agreeing payloads are exempt.
        for (lower in restrictFront) {
            for (higher in restricts) {
                if (higher !== lower && rel(higher, lower) == Rel.ABOVE && !agrees(lower, higher)) {
                    return SeedConflict(
                        points.indexOfIdentity(lower),
                        points.indexOfIdentity(higher),
                        restrictCollision = true,
                    )
                }
            }
        }

        // A seed below a `reset` of the front, or above a `restrict` of the front, never sets the seed.
        val liveSeeds = seeds.filter { i ->
            resetFront.none { r -> rel(i, r) == Rel.BELOW } &&
                restrictFront.none { t -> rel(i, t) == Rel.ABOVE }
        }

        // The front of the live seeds. A live seed below another never sets the seed either, since the highest
        // seed-setter sets it (`docs/specs/composable-defaults-spec.md` §0).
        val seedFront = maximalFrontBy(liveSeeds, rel)
        pairwiseSeedPoison(points, seedFront, agrees)?.let { return it }

        // Each seed of the front against every member of the seal fronts; see `crossKindSeedPoison`.
        for (i in seedFront) {
            crossKindSeedPoison(points, i, resetFront, rel, agrees)?.let { return it }
            crossKindSeedPoison(points, i, restrictFront, rel, agrees)?.let { return it }
        }

        // An incomparable `reset` against a `restrict`, every member of each front. The fold reports a comparable
        // `reset` above a `restrict`, whatever the payloads, and `windowInversionPoison` names the two seals. Whether
        // agreeing payloads are exempt there is open (`docs/specs/composable-defaults-spec.md` §5.4).
        for (r in resetFront) {
            crossKindSeedPoison(points, r, restrictFront, rel, agrees)?.let { return it }
        }
        return null
    }

    /**
     * The first member of [ys] that [x] is incomparable to and disagrees with, as a conflict of the seed axis, or null
     * (`docs/specs/composable-defaults-spec.md` §12.13).
     *
     * Deliberate: it tests every member of the front [ys], and not one member for the front. The members of a front
     * agree on their payloads, but each may relate otherwise to [x]. One `restrict` of a front can be above a `reset`,
     * a clean seal. Its incomparable peer with the same payload can conflict with that `reset` (§12.13).
     */
    private fun <T> crossKindSeedPoison(
        points: List<T>,
        x: T,
        ys: List<T>,
        rel: (T, T) -> Rel,
        agrees: (T, T) -> Boolean,
    ): SeedConflict? {
        for (y in ys) {
            if (rel(x, y) == Rel.INCOMPARABLE && !agrees(x, y)) {
                return SeedConflict(points.indexOfIdentity(x), points.indexOfIdentity(y))
            }
        }
        return null
    }

    /** [findSeedConflictBy] over the points of a cell, which [compare] relates. */
    private fun <D> findSeedConflict(
        points: List<ContainerPoint<D>>,
        layers: Layers,
        authority: AuthorityOrder,
        seed: (D) -> SeedOp?,
        agrees: (D, D) -> Boolean,
    ): SeedConflict? = findSeedConflictBy(
        points,
        rel = { a, b -> compare(a, b, layers, authority) },
        seed = { seed(it.descriptor) },
        agrees = { a, b -> agrees(a.descriptor, b.descriptor) },
    )
    // endregion

    // region Poison message construction
    private const val RESET_ESCAPE = "a reset at a strictly higher point"
    private const val AUTHORITY_ESCAPE = "an authority edge between them"
    private const val PLANE_ESCAPE = "switching one side to the opposite plane (prepend/append)"
    private const val RANK_ESCAPE = "a differentiating specificity rank"

    /**
     * The detail of a poison, with the tokens of the escapes it names ([ContainerPoison.escapes]). [detailFor] builds
     * the two from the same tests, so that they agree. A structural conflict names no escape ([structuralDetail]).
     */
    private class ConflictDetail(val text: String, val escapes: List<String>)

    private fun structuralDetail(text: String): ConflictDetail = ConflictDetail(text, emptyList())

    /**
     * The detail of a conflict between two points, which names the escapes of `docs/specs/composable-defaults-spec.md`
     * §5.4 with their [DiagnosticEscapes] tokens. Between two contributors, it names a `reset` at a strictly higher
     * point and an authority edge, and for a conflict of prepends or appends ([stickyPlane]) the opposite plane too.
     * Between two rules of one contributor, it names a different rank. The detail opens with the cause, as
     * a scalar poison does ([INCOMPARABLE_DETAIL], [SAME_SPECIFICITY_DETAIL]), whose escape is a witness instead (§2).
     *
     * Deliberate: it does not offer to set a bare value, which is a `seed` and not an escape (§0).
     *
     * TODO: Name every escape of a tie between two rules of one contributor. These are a `reset` at a strictly higher
     * point and a different rank, and the opposite plane for a tie of prepends or appends. Today it names only the
     * rank, though a higher `reset` dissolves the tie too (§5.4).
     */
    private fun detailFor(crossContributor: Boolean, stickyPlane: Boolean): ConflictDetail = if (crossContributor) {
        val escapeText = if (stickyPlane) "$RESET_ESCAPE, $AUTHORITY_ESCAPE, or $PLANE_ESCAPE" else "$RESET_ESCAPE, or $AUTHORITY_ESCAPE"
        val escapes = if (stickyPlane) {
            listOf(DiagnosticEscapes.RESET_ABOVE, DiagnosticEscapes.AUTHORITY_EDGE, DiagnosticEscapes.OPPOSITE_PLANE)
        } else {
            listOf(DiagnosticEscapes.RESET_ABOVE, DiagnosticEscapes.AUTHORITY_EDGE)
        }
        ConflictDetail("$INCOMPARABLE_DETAIL; escapes: $escapeText", escapes)
    } else {
        ConflictDetail("$SAME_SPECIFICITY_DETAIL; escape: $RANK_ESCAPE", listOf(DiagnosticEscapes.SPECIFICITY_RANK))
    }

    /**
     * The detail of a window inversion, a comparable `reset` above a `restrict`
     * (`docs/specs/composable-defaults-spec.md` §5.4). It names no escape of [detailFor], since the pair is ordered
     * already, by layer, authority or rank. It names the structural resolutions of §5.4, to drop one of the two ops or
     * to change which one is on top.
     */
    private const val WINDOW_INVERSION_DETAIL =
        "a reset sits above a restrict — the floor discards the lock, the lock forbids the floor; " +
            "this is a genuine ordering, not an incomparability — drop one of the two ops, or change " +
            "which one ends up on top (reverse the dependency, or move one to a different layer)"

    /**
     * The detail of a comparable restrict collision, two ordered `restrict`s with different payloads
     * (`docs/specs/composable-defaults-spec.md` §5.4). It names no escape of [detailFor], since none dissolves an
     * ordered pair, and names the structural resolutions of §5.4. `NESTED_RESTRICT_COLLISION_DETAIL` in
     * `ContainerProjection.kt` takes its opening and its advice for the value of one key.
     */
    private const val RESTRICT_COLLISION_DETAIL =
        "a restrict sits above another restrict with a different value — the lower lock forbids " +
            "everything above it, the higher lock asserts otherwise; this is a genuine ordering, not " +
            "an incomparability, and neither a reset nor an authority edge dissolves it — drop one of " +
            "the two restricts, or make their values agree"

    /**
     * Whether [a] comes after [b] in [identityKey] order, the canonical order of the sides of a poison
     * (`docs/specs/composable-defaults-spec.md` §12.11).
     */
    private fun <D> canonicallyAfter(a: ContainerPoint<D>, b: ContainerPoint<D>): Boolean =
        ComparableListComparator.compare(identityKey(a), identityKey(b)) > 0

    /**
     * The value of [d] as one literal of configuration source, for [PoisonContributor.valueLiteral]. It is null when
     * [d] is not a lone seed ([isLoneSeed]), or when an element renders as no literal.
     */
    private fun pureSeedLiteral(d: ListDescriptor): String? =
        if (isLoneSeed(d)) renderListLiteral(d.seedElements) else null

    /** The same as the list [pureSeedLiteral], for a map descriptor. */
    private fun pureSeedLiteral(d: MapDescriptor): String? =
        if (isLoneSeed(d)) renderMapLiteral(d.seedEntries) else null

    /**
     * [elements] as a list literal of configuration source, or null when an element renders as no literal
     * ([configSourceLiteral]). It is the list arm of [configSourceLiteral] for the payload of a seed, which is not an
     * [xdl.eval.EffectiveList] node.
     */
    private fun renderListLiteral(elements: List<EffectiveValue>): String? {
        if (elements.isEmpty()) return "[]"
        val parts = ArrayList<String>(elements.size)
        for (e in elements) parts += configSourceLiteral(e) ?: return null
        return "[" + parts.joinToString(", ") + "]"
    }

    /**
     * The same as [renderListLiteral], for the entries of a map seed, whose values render by
     * [mapValueContributionLiteral].
     */
    private fun renderMapLiteral(entries: List<Pair<EffectiveValue, MapValueContribution>>): String? {
        if (entries.isEmpty()) return "[:]"
        val parts = ArrayList<String>(entries.size)
        for ((k, v) in entries) {
            val kl = configSourceLiteral(k) ?: return null
            val vl = mapValueContributionLiteral(v) ?: return null
            parts += "$kl: $vl"
        }
        return "[" + parts.joinToString(", ") + "]"
    }

    /**
     * The value [c] of a map entry as one literal, for [PoisonContributor.valueLiteral], or null. A record is not one
     * literal, and neither is a list or map whose descriptor is not a lone seed.
     */
    private fun mapValueContributionLiteral(c: MapValueContribution): String? = when (c) {
        is MapValueContribution.Scalar -> configSourceLiteral(c.value)
        is MapValueContribution.NestedList -> pureSeedLiteral(c.descriptor)
        is MapValueContribution.NestedMap -> pureSeedLiteral(c.descriptor)
        is MapValueContribution.NestedRecord -> null
        is MapValueContribution.UnionValue -> mapValueContributionLiteral(c.inner)
    }

    /**
     * The poison of the conflict between `points[i0]` and `points[j0]`, whose payloads are [pa0] and [pb0]. It names
     * the two sides in [identityKey] order, each with its payload. The second side anchors the poison, as the second
     * conflicting contribution anchors a scalar poison (`docs/specs/composable-defaults-spec.md` §12.11).
     * [labelFor] gives the label of a side, and [literalOf] its [PoisonContributor.valueLiteral].
     */
    private fun <D, P> pairPoison(
        points: List<ContainerPoint<D>>,
        i0: Int,
        j0: Int,
        detail: ConflictDetail,
        pa0: P,
        pb0: P,
        labelFor: (ContainerPoint<D>, P, crossContributor: Boolean) -> String,
        literalOf: (P) -> String?,
    ): ContainerPoison {
        val swap = canonicallyAfter(points[i0], points[j0])
        val i = if (swap) j0 else i0
        val j = if (swap) i0 else j0
        val pa = if (swap) pb0 else pa0
        val pb = if (swap) pa0 else pb0
        val crossContributor = points[i].contributor != points[j].contributor
        val contributors = listOf(i to pa, j to pb).map { (k, p) ->
            val pt = points[k]
            PoisonContributor(labelFor(pt, p, crossContributor), pt.documentName, pt.loc, pt.endLoc, valueLiteral = literalOf(p))
        }
        val anchor = points[j]
        return ContainerPoison(contributors, detail.text, anchor.documentName, anchor.loc, anchor.endLoc, detail.escapes)
    }

    /**
     * The poison of a conflict of a whole cell between `points[i0]` and `points[j0]` ([pairPoison]). A side's label
     * names its contributor, or its rule between two rules of one contributor, with no value, as
     * [PoisonContributor.label] gives for a container cell. [literalOf] is [pureSeedLiteral] for the type of
     * descriptor, which only a caller can pick, since `D` is generic here.
     */
    private fun <D> poisonFrom(
        points: List<ContainerPoint<D>>,
        i0: Int,
        j0: Int,
        detail: ConflictDetail,
        literalOf: (D) -> String?,
    ): ContainerPoison = pairPoison(
        points, i0, j0, detail, points[i0].descriptor, points[j0].descriptor,
        labelFor = { p, _, crossContributor -> pointLabel(p, crossContributor) },
        literalOf = literalOf,
    )

    /**
     * The poison of the conflict at a leaf of a map value between `ordered[i0]` and `ordered[j0]`, whose values there
     * are [va0] and [vb0] ([pairPoison]). A side's label adds its value, as a scalar poison does
     * (`docs/specs/composable-defaults-spec.md` §8), or its branch when the two sides disagree on a branch. A value
     * that renders as no literal leaves the label bare.
     *
     * Each side gives its value as [PoisonContributor.valueLiteral], in a conflict of branches too, since writing one
     * side's literal picks that side's branch.
     */
    private fun poisonFromKeyValue(
        ordered: List<ContainerPoint<MapDescriptor>>,
        i0: Int,
        j0: Int,
        detail: ConflictDetail,
        va0: MapValueContribution,
        vb0: MapValueContribution,
    ): ContainerPoison {
        // A disagreement of branches names each side's branch, such as `plugin-a = branch R`, since the branch is what
        // differs (`docs/specs/composable-defaults-spec.md` §7). The test reads both sides, before `pairPoison` orders
        // them, and is symmetric. When the branches agree, a side renders its value.
        val branchConflict = va0 is MapValueContribution.UnionValue && vb0 is MapValueContribution.UnionValue &&
            va0.branch != vb0.branch
        return pairPoison(
            ordered, i0, j0, detail, va0, vb0,
            labelFor = { p, v, crossContributor ->
                val id = pointLabel(p, crossContributor)
                val what =
                    if (branchConflict) "branch " + renderTypeName((v as MapValueContribution.UnionValue).branch)
                    else renderScalarContribution(v)
                what?.let { "$id = $it" } ?: id
            },
            literalOf = ::mapValueContributionLiteral,
        )
    }

    /**
     * The name of [p] in a poison: its contributor between contributors, its rule between two rules of one contributor.
     * The name of a point that a preset supplied, by a reference or a refined base (`docs/specs/presets-spec.md`
     * §17.2), also names that preset. The contributor or the rule does not say which of two inherited points is which.
     */
    private fun <D> pointLabel(p: ContainerPoint<D>, crossContributor: Boolean): String {
        val preset = p.displayOrigin?.preset?.takeIf { p.plane != Plane.Written }
        return when {
            crossContributor -> p.contributor.id + (preset?.let { " (preset '$it')" } ?: "")
            preset != null -> "preset '$preset'"
            else -> p.keyLabel
        }
    }

    /**
     * The literal of the scalar [c] for the label of a poison, or null when [c] is not a primitive. A union value
     * renders the payload of its branch, such as `plugin-a = 5`; [poisonFromKeyValue] renders a disagreement of
     * branches.
     */
    private fun renderScalarContribution(c: MapValueContribution): String? = when (c) {
        is MapValueContribution.Scalar -> (c.value as? EffectivePrimitive)?.let { p -> renderPrimitiveLiteral(p.value) }
        is MapValueContribution.UnionValue -> renderScalarContribution(c.inner)
        else -> null
    }

    private fun <D> pairDetail(points: List<ContainerPoint<D>>, i: Int, j: Int, sticky: Boolean): ConflictDetail =
        detailFor(crossContributor = points[i].contributor != points[j].contributor, stickyPlane = sticky)

    private fun <D> seedDetail(points: List<ContainerPoint<D>>, c: SeedConflict): ConflictDetail =
        if (c.restrictCollision) structuralDetail(RESTRICT_COLLISION_DETAIL) else pairDetail(points, c.i, c.j, sticky = false)

    /**
     * The poison of a fold whose seal window is not clean, which names the two seals in conflict
     * ([SealWindow.conflictLower], [SealWindow.conflictUpper]). After [findSeedConflict], it is a comparable `reset`
     * above a `restrict` (`docs/specs/composable-defaults-spec.md` §5.4). A restrict collision ([restrictCollision])
     * takes its own detail.
     *
     * Deliberate: it builds the poison and not the cell. A caller reads [restrictCollision] off its kind of fold
     * result, and builds its kind of cell, and the two kinds share no interface.
     */
    private fun <D> windowInversionPoison(
        ordered: List<ContainerPoint<D>>,
        window: SealWindow,
        restrictCollision: Boolean,
        literalOf: (D) -> String?,
    ): ContainerPoison {
        val detail = if (restrictCollision) RESTRICT_COLLISION_DETAIL else WINDOW_INVERSION_DETAIL
        return poisonFrom(ordered, window.conflictLower, window.conflictUpper, structuralDetail(detail), literalOf)
    }
    // endregion

    // region List
    /**
     * The composed cell of the contribution points [points] of a `[T]` cell (`docs/specs/composable-defaults-spec.md`
     * §5). A conflict of the whole cell leaves it no origins and no descriptors, with its poison.
     *
     * @throws IllegalStateException when the layer of a point is not a layer of [layers].
     */
    fun resolveList(points: List<ContainerPoint<ListDescriptor>>, layers: Layers, authority: AuthorityOrder): ListComposedCell {
        // 1. Dedup of agreeing points, each written op once
        val deduped = dedupeAgreeing(oncePerOp(points, layers, authority), layers, authority) { a, b -> sameFullDescriptor(a, b) }

        // 2. The seed axis
        // This step reads the fronts, so that a `reset` at a strictly higher point dissolves a conflict below it.
        findSeedConflict(deduped, layers, authority, { it.seed }) { a, b -> sameElements(a.seedElements, b.seedElements) }
            ?.let { c ->
                return poisonedListCell(
                    ListFoldResult.POISONED,
                    poisonFrom(deduped, c.i, c.j, seedDetail(deduped, c)) { d: ListDescriptor -> pureSeedLiteral(d) },
                    poisonedOrigins = containerOrigins(deduped), poisonedDescriptors = deduped.map { it.descriptor },
                )
            }

        // 3. Linearization
        val relMatrix = topologicalOrder(deduped, layers, authority) { canonicalKey(it) { seedRank(it.seed) } }
        val ordered = relMatrix.ordered
        val descriptors = ordered.map { it.descriptor }

        // 4. The strictly-below mask
        // The fold reads the fold order, and not the linearization, for a `remove` and a seal
        // (`docs/specs/composable-defaults-spec.md` §12.7 and §12.13). This step builds the mask only for a cell with a
        // `remove` or a seal (`consultsReaches`). The fold of any other cell never reads the relation.
        val reachableBelow = if (consultsReaches(descriptors)) computeReachableBelow(relMatrix) else null
        val reaches = reachesOf(reachableBelow)

        // 5. Conflicts of prepends and of appends
        // The scan reads only the points in the window, so that a `reset` at a strictly higher point dissolves a
        // conflict below it (`docs/specs/composable-defaults-spec.md` §5.4). When the seals contradict each other,
        // there is no window to read, and step 6 reports that conflict.
        val window = sealWindow(ordered, { it.descriptor.seed }, { a, b -> sameElements(a.descriptor.seedElements, b.descriptor.seedElements) }, reaches)
        if (window.verdict == SealVerdict.CLEAN) {
            for (i in ordered.indices) {
                if (!window.includes(i)) continue
                for (j in (i + 1) until ordered.size) {
                    if (!window.includes(j)) continue
                    if (relMatrix.rel(i, j) != Rel.INCOMPARABLE) continue
                    if (listStickyConflicts(ordered[i].descriptor, ordered[j].descriptor)) {
                        return poisonedListCell(
                            ListFoldResult.POISONED,
                            poisonFrom(ordered, i, j, pairDetail(ordered, i, j, sticky = true)) { d: ListDescriptor -> pureSeedLiteral(d) },
                            poisonedOrigins = containerOrigins(ordered), poisonedDescriptors = descriptors,
                        )
                    }
                }
            }
        }

        // 6. Fold
        val fold = foldList(descriptors, reaches)
        if (fold.poisoned) {
            return poisonedListCell(
                fold,
                windowInversionPoison(ordered, window, fold.restrictCollision) { d: ListDescriptor -> pureSeedLiteral(d) },
                poisonedOrigins = containerOrigins(ordered), poisonedDescriptors = descriptors,
            )
        }
        return ListComposedCell(containerOrigins(ordered), descriptors, fold, null, reachableBelow)
    }

    private fun poisonedListCell(
        fold: ListFoldResult,
        poison: ContainerPoison,
        poisonedOrigins: List<ContainerOrigin> = emptyList(),
        poisonedDescriptors: List<ListDescriptor> = emptyList(),
    ): ListComposedCell =
        ListComposedCell(emptyList(), emptyList(), fold, poison, poisonedOrigins = poisonedOrigins, poisonedDescriptors = poisonedDescriptors)
    // endregion

    // region Map
    /**
     * The composed cell of the contribution points [points] of a `[K: V]` cell
     * (`docs/specs/composable-defaults-spec.md` §6), with its leaf poisons and its order poisons. A conflict of the
     * whole cell leaves it no origins and no descriptors, with its poison.
     *
     * @throws IllegalStateException when the layer of a point is not a layer of [layers].
     */
    fun resolveMap(points: List<ContainerPoint<MapDescriptor>>, layers: Layers, authority: AuthorityOrder): MapComposedCell {
        // 1. Dedup of agreeing points
        //
        // Deliberate: the test compares an image of each descriptor, built once, and not the descriptors with
        // `sameFullDescriptor`, which builds two maps for each pair. In a profile, those maps were the next cost after
        // the poison scan. The measurement of the two changes is at `scanKeyConflicts`. `imagesEqual` compares as
        // `sameFullDescriptor` does.
        val imageCache = identityMapOf<MapDescriptor, MapImage>(points.size)
        val deduped = dedupeAgreeing(oncePerOp(points, layers, authority), layers, authority) { a, b ->
            imagesEqual(imageCache.getOrPut(a) { mapImageFor(a) }, imageCache.getOrPut(b) { mapImageFor(b) })
        }

        // 2. The seed axis
        // As for a list, with seeds that agree only when equal (`mapSeedPayloadsAgree`).
        findSeedConflict(deduped, layers, authority, { it.seed }, ContainerCellComposer::mapSeedPayloadsAgree)
            ?.let { c ->
                return poisonedMapCell(
                    MapFoldResult.POISONED,
                    poisonFrom(deduped, c.i, c.j, seedDetail(deduped, c)) { d: MapDescriptor -> pureSeedLiteral(d) },
                    poisonedOrigins = containerOrigins(deduped), poisonedDescriptors = deduped.map { it.descriptor },
                )
            }

        // 3. Linearization
        val relMatrix = topologicalOrder(deduped, layers, authority) { canonicalKey(it) { seedRank(it.seed) } }
        val ordered = relMatrix.ordered
        val descriptors = ordered.map { it.descriptor }

        // 4. The strictly-below mask
        // As for a list. The fold of a map also reads the fold order for an order conflict of the keys of a payload or
        // a `sort` (`docs/specs/map-ordering-spec.md` §1). It reads it for the ops of a nested value too, at any depth
        // (`consultsReachesMap`).
        val reachableBelow = if (consultsReachesMap(descriptors)) computeReachableBelow(relMatrix) else null
        val reaches = reachesOf(reachableBelow)

        // 5. Window and fold
        // A seal window that is not clean poisons the whole cell, before any scan of its keys.
        val window = sealWindow(ordered, { it.descriptor.seed }, { a, b -> mapSeedPayloadsAgree(a.descriptor, b.descriptor) }, reaches)

        val fold = foldMap(descriptors, reaches)
        if (fold.poisoned) {
            return poisonedMapCell(
                fold,
                windowInversionPoison(ordered, window, fold.restrictCollision) { d: MapDescriptor -> pureSeedLiteral(d) },
                poisonedOrigins = containerOrigins(ordered), poisonedDescriptors = descriptors,
            )
        }

        // 6. Conflicts at the leaves of the values
        // A conflict at one leaf poisons only that leaf, and every other leaf and key composes
        // (`docs/specs/composable-defaults-spec.md` §6.4). The cell keeps `fold` whole beside the poisons, and the
        // projection places each poison in the value. The scan reads only the points in the window, as for a list.
        val leafPoisons = scanKeyConflicts(relMatrix, window, fold)

        // 7. Order conflicts
        // The fold reports the order conflict of the cell, and the fold of each nested map value its own, of which
        // `collectNestedOrderPoisons` collects only some. Each is a poison apart from the leaf poisons
        // (`docs/specs/map-ordering-spec.md` §3).
        val orderPoisons = ArrayList<MapOrderPoison>()
        fold.orderConflict?.let { orderPoisons += orderPoisonFrom(ordered, it, emptyList()) }
        collectNestedOrderPoisons(fold.entries, ordered, emptyList(), orderPoisons)

        return MapComposedCell(containerOrigins(ordered), descriptors, fold, null, leafPoisons, reachableBelow, orderPoisons)
    }

    private fun poisonedMapCell(
        fold: MapFoldResult,
        poison: ContainerPoison,
        poisonedOrigins: List<ContainerOrigin> = emptyList(),
        poisonedDescriptors: List<MapDescriptor> = emptyList(),
    ): MapComposedCell =
        MapComposedCell(emptyList(), emptyList(), fold, poison, poisonedOrigins = poisonedOrigins, poisonedDescriptors = poisonedDescriptors)

    /**
     * The poisons at the leaves of a map cell, which [scanLeaf] finds among the mentions of each key of [fold] in
     * [window].
     */
    private fun scanKeyConflicts(relMatrix: RelMatrix<MapDescriptor>, window: SealWindow, fold: MapFoldResult): List<LeafPoison> {
        val ordered = relMatrix.ordered
        // A mention that a `remove` strikes takes no part in a conflict (`docs/specs/composable-defaults-spec.md`
        // §12.12). `fold.removed` holds the strikes, each with the index of the point that added the mention. The fold
        // ran over the descriptors of `ordered`, so that index is a place in `ordered`.
        val struckByKey = HashMap<Any, MutableSet<Int>>()
        for (r in fold.removed) struckByKey.getOrPut(valueKey(r.key)) { HashSet() }.add(r.addedByIndex)
        // Deliberate: the scan builds an image of each point in the window, and the points that write each key, once.
        // It does not build them again for each mention. In a profile, building them for each mention was the main
        // allocation of the scan. With the image cache of the dedup in `resolveMap`, this change took
        // `resolveEnvironment` of `CompositionBenchmark`, run with 16 contributors and 100 keys, from 1,818 to 667 µs
        // and from 9.2 to 3.6 MB allocated per operation (the platform not recorded).
        val windowImages = HashMap<Int, Map<Any, Pair<EffectiveValue, MapValueContribution>>>(ordered.size)
        val mentionersByKey = HashMap<Any, MutableList<Int>>()
        for (i in ordered.indices) {
            if (!window.includes(i)) continue
            val image = descriptorImage(ordered[i].descriptor)
            windowImages[i] = image
            for (k in image.keys) {
                if (struckByKey[k]?.contains(i) == true) continue
                mentionersByKey.getOrPut(k) { ArrayList() }.add(i)
            }
        }
        val leafPoisons = ArrayList<LeafPoison>()
        val seenPaths = HashSet<List<Any>>()
        for (entry in fold.entries) {
            val keyVK = valueKey(entry.key)
            val mentioners = mentionersByKey[keyVK] ?: continue
            if (mentioners.size < 2) continue
            val mentions = mentioners.map { LeafMention(it, windowImages.getValue(it).getValue(keyVK).second) }
            scanLeaf(relMatrix, mentions, listOf(PoisonPathStep.Key(entry.key)), seenPaths, leafPoisons)
        }
        return leafPoisons
    }

    /**
     * The poison of the order conflict [conflict] (`docs/specs/map-ordering-spec.md` §1), whose contributors are the
     * points of the edges of its cycle. The point of the cycle that comes last in [identityKey] order anchors it
     * (`docs/specs/composable-defaults-spec.md` §12.11). [points] are those that the indices of [conflict] name, the
     * cell's or a nested map value's. [path] leads to that value, and is empty for the cell's own order.
     */
    private fun orderPoisonFrom(points: List<ContainerPoint<MapDescriptor>>, conflict: MapOrderConflict, path: List<PoisonPathStep>): MapOrderPoison {
        fun contributor(originIndex: Int): PoisonContributor {
            val point = points[originIndex]
            return PoisonContributor(point.contributor.id, point.documentName, point.loc, point.endLoc)
        }
        val cycle = conflict.cycle.map { MapOrderCycleStep(contributor(it.origin), it.before, it.after) }
        val anchor = conflict.cycle.map { points[it.origin] }.reduce { a, b -> if (canonicallyAfter(a, b)) a else b }
        return MapOrderPoison(cycle, anchor.documentName, anchor.loc, anchor.endLoc, path)
    }

    /**
     * Adds to [out] the order conflicts of the nested map values of [entries], each with the path of its value
     * (`docs/specs/map-ordering-spec.md` §3). A nested fold numbers its points among those of its value, and
     * [MapValueFold.MapValue.originIndices] maps them back onto [points].
     */
    private fun collectNestedOrderPoisons(
        entries: List<MapFoldEntry>,
        points: List<ContainerPoint<MapDescriptor>>,
        prefix: List<PoisonPathStep>,
        out: MutableList<MapOrderPoison>,
    ) {
        for (entry in entries) {
            val value = entry.value
            // TODO: Walk the leaves of a merged record value too. Today the walk enters only a map value. The order
            // conflict of a map in a record leaf of a `[K: Record]` value then gives no warning and no error. The dump
            // renders its keys in the fallback order.
            if (value !is MapValueFold.MapValue) continue
            val nestedPoints = value.originIndices.map { points[it] }
            val nestedPath = prefix + PoisonPathStep.Key(entry.key)
            val conflict = value.fold.orderConflict
            // TODO: Walk the map values below a map value that has an order conflict too. Today the walk stops at that
            // value, so with conflicts at `k` and at `k.x` the composition reports only the conflict at `k`.
            if (conflict != null) out += orderPoisonFrom(nestedPoints, conflict, nestedPath)
            else collectNestedOrderPoisons(value.fold.entries, nestedPoints, nestedPath, out)
        }
    }

    /**
     * The entries of [d] by the [valueKey] of their keys, the seed's and then the `put`s', the last entry of a key
     * winning.
     *
     * TODO: Read the value that [foldMap] reads for a key written in two `put`s of one op record. Today the image takes
     * the second value and the fold the first. The composition can then poison a value that the
     * fold drops. `parseMapOpRecord` in `:xdl-eval` accepts the two `put`s; see its `TODO`.
     */
    private fun descriptorImage(d: MapDescriptor): Map<Any, Pair<EffectiveValue, MapValueContribution>> {
        val image = LinkedHashMap<Any, Pair<EffectiveValue, MapValueContribution>>(d.seedEntries.size + d.put.size)
        for (entry in d.seedEntries) image[valueKey(entry.first)] = entry
        for (entry in d.put) image[valueKey(entry.first)] = entry
        return image
    }
    // endregion
}
