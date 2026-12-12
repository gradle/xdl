package xdl.eval

// The fold of a container cell: the list fold of `docs/specs/composable-defaults-spec.md` §5.1 and the map fold of
// §6.1, as pure functions. The caller orders the descriptors, lowest priority first, so that the level of a descriptor
// is its index. "Below" and "above" are by index, except where a `Reaches` gives them. It gives them in the seal
// window, in the removes, and in the test of an order conflict (`MapOrderConflict`).
//
// The fold computes no comparability and no poison between contributors, which the composition computes (§2). The only
// poisons it finds are the two structural ones, a restrict collision and a window inversion (§5.4 and §6.4). An ordered
// list of descriptors shows them by itself. A map fold also reports an order conflict between incomparable descriptors,
// from which the composition makes a poison of the entry order (§6.4).

import xdl.annotations.StableContract

// region Ops, list descriptors and result items
/**
 * The seed-setting op of a descriptor (`docs/specs/composable-defaults-spec.md` §0). A descriptor carries at most
 * one.
 */
@StableContract
enum class SeedOp { SEED, RESET, RESTRICT }

/** The plane of the list fold that an assembled element comes from (`docs/specs/composable-defaults-spec.md` §5.1). */
enum class ListFoldOp { PREPEND, SEED, APPEND }

/**
 * The ops of one contribution point on a `[T]` cell, the unit of the list fold
 * (`docs/specs/composable-defaults-spec.md` §4 and §5.1).
 */
data class ListDescriptor @StableContract constructor(
    val seed: SeedOp? = null,
    /** The payload of [seed], empty when [seed] is null. */
    val seedElements: List<EffectiveValue> = emptyList(),
    val prepend: List<EffectiveValue> = emptyList(),
    val append: List<EffectiveValue> = emptyList(),
    val remove: List<EffectiveValue> = emptyList(),
    /**
     * Whether the descriptor is that of the configuration. The fold reads it only to keep a no-op remove of config out
     * of [ListFoldResult.noopRemoves] (`docs/specs/composable-defaults-spec.md` §11).
     */
    val isConfigDescriptor: Boolean = false,
)

/** An element of a folded `[T]` value, with the op that placed it. */
data class ListElement(
    val value: EffectiveValue,
    val originIndex: Int,
    val op: ListFoldOp,
)

/** An element of the `removed:` sidecar (`docs/specs/composable-defaults-spec.md` §5.1). */
data class RemovedListElement(
    val value: EffectiveValue,
    val addedByIndex: Int,
    val removedByIndex: Int,
)

/**
 * A value of a `remove` or `removeKeys` payload that reached nothing
 * (`docs/specs/composable-defaults-spec.md` §5.1). Its warning is [DiagnosticCodes.W_COMPOSE_NOOP_REMOVE]. A
 * result holds one only for a descriptor of a rule, since §11 defers the warning for config.
 */
data class NoopRemove(val removerIndex: Int, val target: EffectiveValue)
// endregion

// region Reach relation
/**
 * Whether the descriptor at `originLevel` is strictly below the descriptor at `removerLevel` in the partial order of
 * the fold (`docs/specs/composable-defaults-spec.md` §12.7). The removes read it (§5.1 and §6.1), and so does the seal
 * window (§12.13). The test of an order conflict ([MapOrderConflict]) reads it too
 * (`docs/specs/map-ordering-spec.md` §1). The caller supplies it, since the layers, the authority and the ranks of the
 * points are not in the descriptors.
 */
typealias Reaches = (removerLevel: Int, originLevel: Int) -> Boolean

/** The [Reaches] of a totally ordered fold. */
internal val indexOrderReaches: Reaches = { removerLevel, originLevel -> originLevel < removerLevel }

/**
 * The [Reaches] that the strictly-below mask [reachableBelow] of a cell denotes ([ListComposedCell.reachableBelow]). It
 * is public so that another module folds a cell with the mask it builds for it. `containerReaches` in
 * `ContainerProjection.kt` reads a mask the same way, and adds config.
 */
fun reachesOf(reachableBelow: List<List<Int>>?): Reaches =
    if (reachableBelow == null) indexOrderReaches else { r, o -> reachableBelow[r].contains(o) }

/**
 * The [Reaches] of a nested value cell, a view of [outer] where nested level `k` is outer level `originIndices[k]`.
 * [needed] is whether a fold of the nested descriptors can consult the relation, as [consultsReaches] or
 * [consultsReachesMap] gives it. When it is false, the result is [indexOrderReaches], which that fold never calls.
 *
 * Deliberate: it builds no capturing lambda for a nested fold that never calls it
 * (`docs/specs/composable-defaults-spec.md` §12.15).
 */
internal fun projectReaches(outer: Reaches, originIndices: List<Int>, needed: Boolean): Reaches =
    if (!needed) indexOrderReaches else { nestedRemover, nestedOrigin -> outer(originIndices[nestedRemover], originIndices[nestedOrigin]) }

/**
 * Whether one of [descs] carries a `remove`. A `remove` and a seal ([hasSeals]) are the ops that can make a
 * [foldList] of [descs] consult [Reaches].
 */
internal fun hasRemoves(descs: List<ListDescriptor>): Boolean = descs.any { it.remove.isNotEmpty() }

/**
 * Whether one of [descs] carries a seal, a `reset` or a `restrict`. A seal makes a fold consult [Reaches] as a
 * `remove` does, since the fold reads its seal window by reach (`docs/specs/composable-defaults-spec.md` §12.13).
 */
internal fun hasSeals(descs: List<ListDescriptor>): Boolean = descs.any { it.seed == SeedOp.RESET || it.seed == SeedOp.RESTRICT }

internal fun hasSealsMap(descs: List<MapDescriptor>): Boolean = descs.any { it.seed == SeedOp.RESET || it.seed == SeedOp.RESTRICT }

/**
 * Whether a fold of the `[T]` cell [descriptors] can consult [Reaches]. A scan of the descriptors of the cell is
 * enough, since a list element is never a descriptor. It is public, so that another module builds the strictly-below
 * mask of a cell only for a fold that can consult the relation (`docs/specs/composable-defaults-spec.md` §12.13).
 */
fun consultsReaches(descriptors: List<ListDescriptor>): Boolean = hasRemoves(descriptors) || hasSeals(descriptors)

/**
 * Whether a fold of the `[K: V]` cell [descriptors] can consult [Reaches], at any depth. A list, a map, a record or a
 * union value of the map can carry a `remove` or a seal of its own (`docs/specs/composable-defaults-spec.md` §6). A
 * payload or a `sort` of several keys ([KEYS_PER_ORDER_EDGE]) gives order edges. The test of an order conflict
 * ([MapOrderConflict]) between them reads the relation (`docs/specs/map-ordering-spec.md` §1). The fold and the
 * composition read it, so that this file holds the walk once, beside the descriptors it walks.
 */
fun consultsReachesMap(descriptors: List<MapDescriptor>): Boolean =
    descriptors.any { d ->
        d.removeKeys.isNotEmpty() || d.seed == SeedOp.RESET || d.seed == SeedOp.RESTRICT ||
            d.seedEntries.size >= KEYS_PER_ORDER_EDGE || d.put.size >= KEYS_PER_ORDER_EDGE || d.sortKeys.size >= KEYS_PER_ORDER_EDGE ||
            d.seedEntries.any { (_, v) -> consultsReachesInValue(v) } ||
            d.put.any { (_, v) -> consultsReachesInValue(v) }
    }

private fun consultsReachesInValue(c: MapValueContribution): Boolean = when (c) {
    is MapValueContribution.Scalar -> false
    is MapValueContribution.NestedList -> c.descriptor.remove.isNotEmpty() || c.descriptor.seed == SeedOp.RESET || c.descriptor.seed == SeedOp.RESTRICT
    is MapValueContribution.NestedMap -> consultsReachesMap(listOf(c.descriptor))
    is MapValueContribution.NestedRecord -> c.leaves.any { consultsReachesInValue(it.contribution) }
    is MapValueContribution.UnionValue -> consultsReachesInValue(c.inner)
}
// endregion

// region Seal window
/**
 * The numbers of descriptors that the seals of a fold excluded (`docs/specs/composable-defaults-spec.md`
 * §12.13). It also holds the seals that the fold credits with the exclusions. The projection gives it as a
 * [WindowClip]. The window holds counts and no bounds, since under a partial order the floored and the clipped
 * descriptors are not always index ranges.
 */
data class FoldWindow(
    /**
     * The index of the `reset` that the fold credits with the floor, or `-1` when no `reset` floored a descriptor. It
     * is the highest-index `reset` that reached a descriptor. Two incomparable `reset`s can floor different
     * descriptors. [flooredCount] then counts the descriptors of both, and this names one of the `reset`s.
     *
     * Deliberate: it names one `reset`, and not a list of them (`docs/specs/composable-defaults-spec.md` §12.13).
     */
    val floorIndex: Int = -1,
    val flooredCount: Int = 0,
    /**
     * The index of the `restrict` that the fold credits with the lock, or `-1` when no `restrict` clipped a descriptor.
     * It is the lowest-index `restrict` that reached a descriptor. As for [floorIndex], it names one of several
     * incomparable `restrict`s.
     */
    val lockIndex: Int = -1,
    val clippedCount: Int = 0,
) {
    companion object {
        /** The window that excludes nothing: that of a fold with no seal, or whose seals reach nothing. */
        val OPEN = FoldWindow()
    }
}

/**
 * The verdict of the seal window of `docs/specs/composable-defaults-spec.md` §5.1 and §6.1 on the placement of the
 * seals ([sealWindowOf]).
 */
enum class SealVerdict {
    /** No seal contradicts another, and [SealWindow.includes] gives the window. */
    CLEAN,

    /**
     * A `reset` reaches a `restrict`, a window inversion (`docs/specs/composable-defaults-spec.md` §5.4 and §6.4).
     */
    WINDOW_INVERSION,

    /**
     * A `restrict` reaches another `restrict` with a different payload, a restrict collision
     * (`docs/specs/composable-defaults-spec.md` §5.4). It is the verdict when the input also has a [WINDOW_INVERSION]
     * (§12.8).
     */
    RESTRICT_COLLISION,
}

/**
 * The seal window of a fold (`docs/specs/composable-defaults-spec.md` §5.1 and §6.1), which [sealWindowOf] computes
 * by reach (§12.13).
 */
class SealWindow internal constructor(
    /** Whether a seal excludes each descriptor, by index, or null when no seal excludes one. */
    private val excluded: BooleanArray?,
    /** The summary of the exclusions, which the fold result carries. */
    val clip: FoldWindow,
    val verdict: SealVerdict,
    /**
     * When [verdict] is not [SealVerdict.CLEAN], the index of the seal that [conflictUpper] reaches: the `restrict`
     * of an inversion, or the lower `restrict` of a collision. `-1` otherwise.
     */
    val conflictLower: Int,
    /** When [verdict] is not [SealVerdict.CLEAN], the index of the seal that reaches [conflictLower], else `-1`. */
    val conflictUpper: Int,
) {
    /**
     * Whether descriptor [i] is in the window, as a descriptor that no `reset` reaches and that reaches no `restrict`.
     * The steps after the window test every index with it, since the window is not always an index range.
     */
    fun includes(i: Int): Boolean = excluded == null || !excluded[i]

    companion object {
        val OPEN = SealWindow(null, FoldWindow.OPEN, SealVerdict.CLEAN, -1, -1)
    }
}

/**
 * The seal window of [size] descriptors (`docs/specs/composable-defaults-spec.md` §12.13). A `reset` floors each
 * descriptor that [reaches] places strictly below it, and a `restrict` clips each one strictly above it. A seal
 * excludes no descriptor incomparable to it. [seedAt] and [payloadsAgree] read a descriptor of either container kind,
 * so that both folds and the composition compute the window with this function.
 *
 * Deliberate: the fold reads the window by reach, as a set, not as the index range between the last `reset` and the
 * first `restrict` (§12.13).
 */
fun sealWindowOf(size: Int, seedAt: (Int) -> SeedOp?, payloadsAgree: (Int, Int) -> Boolean, reaches: Reaches): SealWindow {
    var resets: MutableList<Int>? = null
    var restricts: MutableList<Int>? = null
    for (i in 0 until size) {
        when (seedAt(i)) {
            SeedOp.RESET -> (resets ?: ArrayList<Int>(2).also { resets = it }).add(i)
            SeedOp.RESTRICT -> (restricts ?: ArrayList<Int>(2).also { restricts = it }).add(i)
            SeedOp.SEED, null -> {}
        }
    }
    val rs = resets
    val ts = restricts
    if (rs == null && ts == null) return SealWindow.OPEN

    // A restrict collision first (`docs/specs/composable-defaults-spec.md` §12.8). The composition poisons a pair of
    // differing `restrict`s where neither reaches the other (§12.13), which this test does not report.
    if (ts != null) {
        for (a in ts.indices) for (b in ts.indices) {
            if (a == b) continue
            val upper = ts[a]
            val lower = ts[b]
            if (reaches(upper, lower) && !payloadsAgree(lower, upper)) {
                return SealWindow(null, FoldWindow.OPEN, SealVerdict.RESTRICT_COLLISION, lower, upper)
            }
        }
    }
    // A window inversion. Whether equal payloads are exempt is open (`docs/specs/composable-defaults-spec.md` §5.4).
    if (rs != null && ts != null) {
        for (r in rs) for (t in ts) if (reaches(r, t)) return SealWindow(null, FoldWindow.OPEN, SealVerdict.WINDOW_INVERSION, t, r)
    }

    var excluded: BooleanArray? = null
    var floorIndex = -1
    var flooredCount = 0
    var lockIndex = -1
    var clippedCount = 0
    for (i in 0 until size) {
        var floored = false
        if (rs != null) for (r in rs) if (reaches(r, i)) { floored = true; if (r > floorIndex) floorIndex = r }
        var clipped = false
        if (ts != null) for (t in ts) if (reaches(i, t)) { clipped = true; if (lockIndex < 0 || t < lockIndex) lockIndex = t }
        // Under a transitive `reaches`, no descriptor is both floored and clipped. That would place a `restrict`
        // strictly below a `reset`, the inversion that the test above rejects.
        if (floored) flooredCount++
        if (clipped) clippedCount++
        if (floored || clipped) (excluded ?: BooleanArray(size).also { excluded = it })[i] = true
    }
    if (excluded == null) return SealWindow.OPEN
    return SealWindow(excluded, FoldWindow(floorIndex, flooredCount, lockIndex, clippedCount), SealVerdict.CLEAN, -1, -1)
}
// endregion

/**
 * The value of a folded `[T]` cell (`docs/specs/composable-defaults-spec.md` §5.1). A poisoned result has no element,
 * no removed element and no no-op remove.
 */
data class ListFoldResult(
    /** Whether the fold finds a window inversion or a restrict collision. */
    val poisoned: Boolean,
    val elements: List<ListElement>,
    val removed: List<RemovedListElement>,
    val noopRemoves: List<NoopRemove>,
    /** Whether the poison is a restrict collision. */
    val restrictCollision: Boolean = false,
    /** The window, [FoldWindow.OPEN] for a poisoned result, a fold of no descriptor, or seals that exclude nothing. */
    val window: FoldWindow = FoldWindow.OPEN,
) {
    companion object {
        val POISONED = ListFoldResult(poisoned = true, elements = emptyList(), removed = emptyList(), noopRemoves = emptyList())
        val RESTRICT_COLLISION = POISONED.copy(restrictCollision = true)
        val EMPTY = ListFoldResult(poisoned = false, elements = emptyList(), removed = emptyList(), noopRemoves = emptyList())
    }
}

// region Map descriptors and results
/**
 * The value that one contribution point gives a map key. Its case follows the declared value type of the map
 * (`docs/specs/composable-defaults-spec.md` §6).
 */
sealed interface MapValueContribution {
    /**
     * The start of the source range of the value from which the evaluator extracted this contribution, or `-1` for a
     * synthesized one. The projection of a map whose only descriptor is a lone seed ([isLoneSeed]) gives the range to
     * the node of the value. The range of the node must contain the text of the value, so that a cursor in that text
     * finds the node.
     *
     * The fold must ignore it. The comparisons of the fold, and those of the dedup of the composition, read
     * [valueEquals], [writtenValueEquals], [sameFullDescriptor] and [mapValueEquals], never `equals`.
     */
    val loc: Int

    /** The exclusive end of the source range of the value, or `-1` with [loc]. The fold must ignore it too. */
    val endLoc: Int

    /**
     * A value of a scalar or a refinement type, or of a branch of a union that is not a record ([UnionValue]).
     */
    data class Scalar(val value: EffectiveValue) : MapValueContribution {
        override val loc: Int get() = value.loc
        override val endLoc: Int get() = value.endLoc
    }
    /** See `docs/specs/composable-defaults-spec.md` §6.5. */
    data class NestedList(
        val descriptor: ListDescriptor,
        override val loc: Int = -1,
        override val endLoc: Int = -1,
    ) : MapValueContribution
    data class NestedMap(
        val descriptor: MapDescriptor,
        override val loc: Int = -1,
        override val endLoc: Int = -1,
    ) : MapValueContribution
    /**
     * A value of a record type, as the leaves that the contribution point wrote, each with its contribution. The fold
     * merges the records of a key leaf by leaf ([foldRecordValue], `docs/specs/composable-defaults-spec.md` §6 and §7).
     * A record element of a list has no such contribution, since only a key gives a value an identity to merge by (§6).
     */
    data class NestedRecord(
        val type: ResolvedType,
        val leaves: List<RecordLeafContribution>,
        override val loc: Int = -1,
        override val endLoc: Int = -1,
    ) : MapValueContribution

    /**
     * A value of a union type (`docs/specs/composable-defaults-spec.md` §7).
     *
     * Deliberate: it wraps the contribution of the branch, which does not stand in place of the union value (§12.15).
     */
    data class UnionValue(
        /** The resolved branch, which a comparison of two union values reads first, before any content. */
        val branch: ResolvedType,
        /** The contribution of [branch], a [NestedRecord] for a record branch, else a [Scalar], containers included. */
        val inner: MapValueContribution,
        override val loc: Int = -1,
        override val endLoc: Int = -1,
    ) : MapValueContribution
}

/** A written leaf of a [MapValueContribution.NestedRecord]. */
data class RecordLeafContribution(
    val name: String,
    val contribution: MapValueContribution,
    /**
     * The start of the leaf's name, or `-1` for a synthesized leaf. When the fold does not merge the record, the
     * projection gives the property of the leaf the range of this name. A cursor on the name then finds the property.
     * The range of the whole property follows from the name and the value.
     */
    val nameLoc: Int = -1,
    /** The exclusive end of the leaf's name, or `-1` with [nameLoc]. */
    val nameEndLoc: Int = -1,
)

/**
 * The ops of one contribution point on a `[K: V]` cell, the unit of the map fold
 * (`docs/specs/composable-defaults-spec.md` §4 and §6.1).
 */
data class MapDescriptor(
    val seed: SeedOp? = null,
    /** The payload of [seed], as [ListDescriptor.seedElements] is for a list. */
    val seedEntries: List<Pair<EffectiveValue, MapValueContribution>> = emptyList(),
    val put: List<Pair<EffectiveValue, MapValueContribution>> = emptyList(),
    val removeKeys: List<EffectiveValue> = emptyList(),
    /**
     * The keys of the `sort`s, in written order. They give order edges, and neither add nor remove a key
     * (`docs/specs/map-ordering-spec.md` §1). A key that the folded map does not hold gives no edge.
     */
    val sortKeys: List<EffectiveValue> = emptyList(),
    /**
     * Whether the descriptor is that of the configuration, as in [ListDescriptor]. The map fold also reads it to keep a
     * no-op `sort` of config out of [MapFoldResult.noopSorts].
     */
    val isConfigDescriptor: Boolean = false,
)

/**
 * A mention of a scalar value at a map key that survives to the fold of the key's value. A [MapValueFold.ScalarValue]
 * carries every mention, and not only the winner, for the `overrides` and `; also` annotations of the dump
 * (`docs/specs/composable-defaults-spec.md` §8). [fromSeed] is true for an entry of the winning seed payload, and false
 * for a `put`.
 *
 * Deliberate: [fromSeed] is a `Boolean`, and not a [CompositionOp] (§12.15).
 */
data class ScalarMention(val value: EffectiveValue, val originIndex: Int, val fromSeed: Boolean)

/**
 * The folded value of one map key (`docs/specs/composable-defaults-spec.md` §6.1). A list or a map value is the
 * result of its own fold, which can be poisoned while the map is not (§6.5).
 */
sealed interface MapValueFold {
    /** A scalar value, the mention of highest priority. */
    data class ScalarValue(
        val value: EffectiveValue,
        val originIndex: Int,
        /** Every mention at the key, in fold order ([ScalarMention]). */
        val mentions: List<ScalarMention> = listOf(ScalarMention(value, originIndex, fromSeed = true)),
    ) : MapValueFold
    /**
     * A list value, the result of a list fold (`docs/specs/composable-defaults-spec.md` §6.5). [descriptors] are the
     * descriptors of that fold, lowest priority first. The projection reads them for the node choice of §8, as at the
     * top level. [originIndices] maps an index of [descriptors], and an origin index in [fold], to an index of the
     * outer descriptors.
     */
    data class ListValue(val fold: ListFoldResult, val descriptors: List<ListDescriptor>, val originIndices: List<Int>) : MapValueFold
    /** A map value, the result of a map fold. [descriptors] and [originIndices] are as in [ListValue]. */
    data class MapValue(val fold: MapFoldResult, val descriptors: List<MapDescriptor>, val originIndices: List<Int>) : MapValueFold
    /** A record value, which the fold merges leaf by leaf (`docs/specs/composable-defaults-spec.md` §6 and §7). */
    data class RecordMerge(
        val type: ResolvedType,
        /** The folded value of each leaf, in the order in which the mentions first name them. */
        val leaves: List<Pair<String, MapValueFold>>,
        /** The index of the mention of highest priority, which the projection gives as the provenance of the value. */
        val originIndex: Int,
    ) : MapValueFold
}

data class MapFoldEntry(
    val key: EffectiveValue,
    val value: MapValueFold,
)

/** A key of the `removed:` sidecar. */
data class RemovedMapEntry(
    val key: EffectiveValue,
    val addedByIndex: Int,
    val removedByIndex: Int,
)

/**
 * A key of a `sort` that neither the winning seed nor a `put` of the window writes, a no-op
 * (`docs/specs/map-ordering-spec.md` §1). So is a key that only a losing seed, or a contribution outside the window,
 * writes. Whether such a key counts as put is an open question of §1. Its warning is
 * [DiagnosticCodes.W_COMPOSE_NOOP_SORT]. As for a [NoopRemove], a result holds one only for a descriptor of a rule.
 */
data class NoopSort(val sorterIndex: Int, val key: EffectiveValue)

/**
 * An order edge of the cycle of a [MapOrderConflict] (`docs/specs/map-ordering-spec.md` §1). The descriptor at index
 * [origin] orders the key [before] before the key [after].
 */
data class MapOrderCycleEdge(val origin: Int, val before: EffectiveValue, val after: EffectiveValue)

/**
 * An order conflict, made of order edges of incomparable descriptors that contradict each other on the entry order of
 * a map (`docs/specs/map-ordering-spec.md` §1). [foldMap] reports it, and the composition builds from it a poison of
 * the entry order (`docs/specs/composable-defaults-spec.md` §6.4).
 *
 * [cycle] holds the order edges of a loop that the partial order of the fold cannot break. It holds every edge of the
 * loop, so that the message of the conflict names every contributor on it, not only two. At least two of the edges
 * come from descriptors incomparable to each other. The edges chain, `cycle[i].after == cycle[i + 1].before`, and the
 * last edge ends at `cycle[0].before`. A descriptor can be the origin of several edges, such as `a<b` and `b<c` of one
 * `put [a, b, c]`. The loop starts at the key that comes first in insertion order
 * (`docs/specs/map-ordering-spec.md` §2).
 */
data class MapOrderConflict(val cycle: List<MapOrderCycleEdge>)

/**
 * The value of a folded `[K: V]` cell (`docs/specs/composable-defaults-spec.md` §6.1). A poisoned value at one key does
 * not poison the map. It is a [MapValueFold.ListValue] or a [MapValueFold.MapValue] with a poisoned fold, at the key
 * or at a leaf of a record value.
 */
data class MapFoldResult(
    /** Whether the fold finds a structural poison of the map (`docs/specs/composable-defaults-spec.md` §6.1). */
    val poisoned: Boolean,
    val entries: List<MapFoldEntry>,
    val removed: List<RemovedMapEntry>,
    val noopRemoves: List<NoopRemove>,
    val restrictCollision: Boolean = false,
    /** The seal window, as [ListFoldResult.window]. */
    val window: FoldWindow = FoldWindow.OPEN,
    /**
     * The order conflict of the map, or null when there is none (`docs/specs/map-ordering-spec.md` §1). With a
     * conflict, [entries] are in a fallback order. It is the order that the edges give when the fold drops each edge
     * that would close a cycle. A reader that does not materialize the map then still has its value.
     */
    val orderConflict: MapOrderConflict? = null,
    val noopSorts: List<NoopSort> = emptyList(),
) {
    companion object {
        val POISONED = MapFoldResult(poisoned = true, entries = emptyList(), removed = emptyList(), noopRemoves = emptyList())
        val RESTRICT_COLLISION = POISONED.copy(restrictCollision = true)
        val EMPTY = MapFoldResult(poisoned = false, entries = emptyList(), removed = emptyList(), noopRemoves = emptyList())
    }
}
// endregion

// region List fold
/**
 * The value of the list cell [descriptors], lowest priority first, by the steps of
 * `docs/specs/composable-defaults-spec.md` §5.1. [reaches] places the seal window (§12.13) and the reach of the
 * removes (§12.7).
 */
fun foldList(descriptors: List<ListDescriptor>, reaches: Reaches = indexOrderReaches): ListFoldResult {
    if (descriptors.isEmpty()) return ListFoldResult.EMPTY

    // 1. Window
    //
    // Deliberate: this step calls `sealWindowOf` only for a fold with a seal, although `sealWindowOf` returns
    // `SealWindow.OPEN` when there is none (`docs/specs/composable-defaults-spec.md` §12.15).
    val window =
        if (!hasSeals(descriptors)) SealWindow.OPEN
        else sealWindowOf(
            descriptors.size,
            { descriptors[it].seed },
            { a, b -> sameElements(descriptors[a].seedElements, descriptors[b].seedElements) },
            reaches,
        )
    when (window.verdict) {
        SealVerdict.RESTRICT_COLLISION -> return ListFoldResult.RESTRICT_COLLISION
        SealVerdict.WINDOW_INVERSION -> return ListFoldResult.POISONED
        SealVerdict.CLEAN -> {}
    }

    // 2. Seed
    var seedIndex = -1
    for (i in descriptors.indices) if (window.includes(i) && descriptors[i].seed != null) seedIndex = i
    val seed = if (seedIndex >= 0) descriptors[seedIndex].seedElements else emptyList()

    // 3. Prepends / appends
    // This step takes prepends from the highest level down and appends from the lowest up, so that the
    // highest-priority payload is outermost. Each payload keeps its order.
    val prependElems = ArrayList<ListElement>()
    for (i in descriptors.indices.reversed()) {
        if (!window.includes(i)) continue
        for (v in descriptors[i].prepend) prependElems += ListElement(v, i, ListFoldOp.PREPEND)
    }
    val seedElems = seed.map { ListElement(it, seedIndex, ListFoldOp.SEED) }
    val appendElems = ArrayList<ListElement>()
    for (i in descriptors.indices) {
        if (!window.includes(i)) continue
        for (v in descriptors[i].append) appendElems += ListElement(v, i, ListFoldOp.APPEND)
    }

    // 4. Assemble
    val live = ArrayList<ListElement>(prependElems.size + seedElems.size + appendElems.size)
    live += prependElems
    live += seedElems
    live += appendElems

    // 5. Removes
    // A `remove` spares the elements of its descriptor when `reaches(i, i)` is false, as it is in a strict order. That
    // gives the own-removes-first of `docs/specs/composable-defaults-spec.md` §4, in whatever order this step processes
    // the descriptors.
    val removed = ArrayList<RemovedListElement>()
    val noop = ArrayList<NoopRemove>()
    for (i in descriptors.indices) {
        if (!window.includes(i)) continue
        val d = descriptors[i]
        for (target in d.remove) {
            // Elements compare by `writtenValueEquals`, so that a schema default that the evaluator materializes in a
            // record element takes no part in a match (`docs/specs/composable-defaults-spec.md` §5.2).
            val hits = live.filter { reaches(i, it.originIndex) && writtenValueEquals(it.value, target) }
            if (hits.isEmpty()) {
                if (!d.isConfigDescriptor) noop += NoopRemove(i, target)
            } else {
                for (hit in hits) {
                    live.remove(hit)
                    removed += RemovedListElement(hit.value, addedByIndex = hit.originIndex, removedByIndex = i)
                }
            }
        }
    }

    return ListFoldResult(poisoned = false, elements = live, removed = removed, noopRemoves = noop, window = window.clip)
}
// endregion

// region Map fold
/**
 * The value of the map cell [descriptors], lowest priority first, by the steps of
 * `docs/specs/composable-defaults-spec.md` §6.1. It reads [reaches] as [foldList] does, and for the test of an order
 * conflict ([MapOrderConflict]). The fold of each nested value reads it through [projectReaches].
 *
 * The entries are in the entry order that §6.1 composes (`docs/specs/map-ordering-spec.md` §1). When incomparable
 * contributors contradict each other, [MapFoldResult.orderConflict] holds the cycle, and the entries keep a fallback
 * order.
 *
 * TODO: Take no order edge from a losing seed, one that a higher seed-setting op overrides
 * (`docs/specs/composable-defaults-spec.md` §6.1). Today every other seed of the window gives the order edges of
 * its keys that the folded map holds. The fold then merges an edge of a losing seed as any other edge. It can reorder
 * the map, or make an order conflict with an edge of an incomparable descriptor.
 */
fun foldMap(descriptors: List<MapDescriptor>, reaches: Reaches = indexOrderReaches): MapFoldResult {
    if (descriptors.isEmpty()) return MapFoldResult.EMPTY

    // 1. Window, as in `foldList`
    val window =
        if (!hasSealsMap(descriptors)) SealWindow.OPEN
        else sealWindowOf(
            descriptors.size,
            { descriptors[it].seed },
            { a, b -> mapEntriesEqual(descriptors[a].seedEntries, descriptors[b].seedEntries) },
            reaches,
        )
    when (window.verdict) {
        SealVerdict.RESTRICT_COLLISION -> return MapFoldResult.RESTRICT_COLLISION
        SealVerdict.WINDOW_INVERSION -> return MapFoldResult.POISONED
        SealVerdict.CLEAN -> {}
    }

    // 2. Seed
    var seedIndex = -1
    for (i in descriptors.indices) if (window.includes(i) && descriptors[i].seed != null) seedIndex = i

    // 3. Entries
    val mentions = ArrayList<Mention>()
    for (i in descriptors.indices) {
        if (!window.includes(i)) continue
        if (i == seedIndex) {
            for ((k, v) in descriptors[i].seedEntries) mentions += Mention(k, v, i, fromSeed = true)
        }
        for ((k, v) in descriptors[i].put) mentions += Mention(k, v, i, fromSeed = false)
    }

    // 5. Entry order, its insertion order, read before the removes
    // The insertion order counts a mention that a `remove` strikes. The test of a no-op `sort` reads every mention too.
    val firstSeen = LinkedHashMap<Any, EffectiveValue>()
    for (m in mentions) firstSeen.getOrPut(valueKey(m.key)) { m.key }

    // 4. Removes
    val removedSidecar = ArrayList<RemovedMapEntry>()
    val noop = ArrayList<NoopRemove>()
    val surviving = mentions.toMutableList()
    for (i in descriptors.indices) {
        if (!window.includes(i)) continue
        for (target in descriptors[i].removeKeys) {
            val hits = surviving.filter { reaches(i, it.originIndex) && valueEquals(it.key, target) }
            if (hits.isEmpty()) {
                if (!descriptors[i].isConfigDescriptor) noop += NoopRemove(i, target)
            } else {
                for (hit in hits) {
                    surviving.remove(hit)
                    removedSidecar += RemovedMapEntry(hit.key, addedByIndex = hit.originIndex, removedByIndex = i)
                }
            }
        }
    }

    // The mentions of each surviving key (step 3)
    val byKey = LinkedHashMap<Any, MutableList<Mention>>()
    for (m in surviving) byKey.getOrPut(valueKey(m.key)) { ArrayList() }.add(m)

    // 5. Entry order, after the removes
    val sortSequences = ArrayList<Pair<Int, List<Any>>>()
    val noopSorts = ArrayList<NoopSort>()
    for (i in descriptors.indices) {
        if (!window.includes(i) || descriptors[i].sortKeys.isEmpty()) continue
        val presentSortKeys = ArrayList<Any>()
        for (key in descriptors[i].sortKeys) {
            val keyId = valueKey(key)
            when {
                !firstSeen.containsKey(keyId) -> if (!descriptors[i].isConfigDescriptor) noopSorts += NoopSort(i, key)
                byKey.containsKey(keyId) && !presentSortKeys.contains(keyId) -> presentSortKeys.add(keyId)
            }
        }
        if (presentSortKeys.size >= KEYS_PER_ORDER_EDGE) sortSequences += i to presentSortKeys
    }

    // The winning seed gives its order through its mentions. Every other seed of the window gives the sequence of its
    // keys that the folded map holds. With these sequences, the order of a seed incomparable to the winner counts
    // (`docs/specs/map-ordering-spec.md` §1).
    val seedSequences = ArrayList<Pair<Int, List<Any>>>()
    for (i in descriptors.indices) {
        if (!window.includes(i) || i == seedIndex || descriptors[i].seed == null) continue
        val presentSeedKeys = ArrayList<Any>()
        for ((key, _) in descriptors[i].seedEntries) {
            val keyId = valueKey(key)
            if (byKey.containsKey(keyId) && !presentSeedKeys.contains(keyId)) presentSeedKeys.add(keyId)
        }
        if (presentSeedKeys.size >= KEYS_PER_ORDER_EDGE) seedSequences += i to presentSeedKeys
    }

    val insertionOrder = firstSeen.keys.filter { byKey.containsKey(it) }
    val ordering = resolveMapEntryOrder(surviving, seedSequences, sortSequences, reaches, insertionOrder)
    val entries = ArrayList<MapFoldEntry>()
    for (keyId in ordering.order) {
        val group = byKey[keyId] ?: continue // not reached, since `ordering.order` holds only keys of `byKey`
        entries += MapFoldEntry(firstSeen.getValue(keyId), foldValueCell(group, reaches))
    }
    val orderConflict = ordering.conflict?.let { rawConflict ->
        MapOrderConflict(rawConflict.cycle.map { MapOrderCycleEdge(it.origin, firstSeen.getValue(it.before), firstSeen.getValue(it.after)) })
    }

    return MapFoldResult(poisoned = false, entries = entries, removed = removedSidecar, noopRemoves = noop, window = window.clip, orderConflict = orderConflict, noopSorts = noopSorts)
}

/** A mention of a map key by the descriptor at [originIndex], in [foldMap]. [fromSeed] is as in [ScalarMention]. */
private data class Mention(val key: EffectiveValue, val contribution: MapValueContribution, val originIndex: Int, val fromSeed: Boolean)

/**
 * The folded value of one key, from its surviving [mentions]
 * (`docs/specs/composable-defaults-spec.md` §6.1).
 */
private fun foldValueCell(mentions: List<Mention>, reaches: Reaches): MapValueFold =
    foldContributions(mentions.map { ValueMention(it.contribution, it.originIndex, it.fromSeed) }, reaches)

/** A [Mention] with no key, so that [foldContributions] folds the value of a key and of a record leaf alike. */
private data class ValueMention(val contribution: MapValueContribution, val originIndex: Int, val fromSeed: Boolean)

/**
 * The folded value of a key or of a record leaf, by the case of its [mentions]. The mentions share one case of
 * [MapValueContribution], since the value type is fixed. [reaches] is over the indices of [mentions]. It folds a nested
 * list or map over a new descriptor list, whose fold reads [reaches] through [projectReaches].
 */
private fun foldContributions(mentions: List<ValueMention>, reaches: Reaches): MapValueFold {
    val highest = mentions.maxByOrNull { it.originIndex }!!
    return when (val c = highest.contribution) {
        is MapValueContribution.Scalar -> {
            val all = mentions.map { ScalarMention((it.contribution as MapValueContribution.Scalar).value, it.originIndex, it.fromSeed) }
            MapValueFold.ScalarValue(c.value, highest.originIndex, all)
        }
        // The branch of the mention of highest priority is the branch of the value, and this arm drops the mentions of
        // other branches (`docs/specs/composable-defaults-spec.md` §7). The composition computes whether two mentions
        // of different branches are comparable.
        is MapValueContribution.UnionValue -> {
            val branch = c.branch
            val onBranch = mentions.filter { (it.contribution as MapValueContribution.UnionValue).branch == branch }
            foldContributions(onBranch.map { ValueMention((it.contribution as MapValueContribution.UnionValue).inner, it.originIndex, it.fromSeed) }, reaches)
        }
        is MapValueContribution.NestedList -> {
            val sorted = mentions.sortedBy { it.originIndex }
            val descs = sorted.map { (it.contribution as MapValueContribution.NestedList).descriptor }
            val originIndices = sorted.map { it.originIndex }
            val nestedReaches = projectReaches(reaches, originIndices, consultsReaches(descs))
            MapValueFold.ListValue(foldList(descs, nestedReaches), descs, originIndices)
        }
        is MapValueContribution.NestedMap -> {
            val sorted = mentions.sortedBy { it.originIndex }
            val descs = sorted.map { (it.contribution as MapValueContribution.NestedMap).descriptor }
            val originIndices = sorted.map { it.originIndex }
            // Deliberate: the guard is `consultsReachesMap`, which walks every depth, and not a scan of only `descs`
            // (`docs/specs/composable-defaults-spec.md` §12.15).
            val nestedReaches = projectReaches(reaches, originIndices, consultsReachesMap(descs))
            MapValueFold.MapValue(foldMap(descs, nestedReaches), descs, originIndices)
        }
        is MapValueContribution.NestedRecord -> foldRecordValue(c.type, mentions, reaches)
    }
}

/**
 * The merged value of a record key or leaf, from its record [mentions] (`docs/specs/composable-defaults-spec.md` §6 and
 * §7). [foldContributions] folds each leaf from the mentions that write it, in the order in which the mentions first
 * name the leaves. The composition finds the poison of a leaf, and this fold does not.
 */
private fun foldRecordValue(type: ResolvedType, mentions: List<ValueMention>, reaches: Reaches): MapValueFold.RecordMerge {
    val leafNames = LinkedHashSet<String>()
    for (m in mentions) for ((name, _) in (m.contribution as MapValueContribution.NestedRecord).leaves) leafNames += name
    val leaves = leafNames.map { name ->
        val leafMentions = mentions.mapNotNull { m ->
            (m.contribution as MapValueContribution.NestedRecord).leaves.lastOrNull { it.name == name }
                ?.let { ValueMention(it.contribution, m.originIndex, m.fromSeed) }
        }
        // This function does not project `reaches`, since the mentions of a leaf keep the indices of `mentions`.
        name to foldContributions(leafMentions, reaches)
    }
    return MapValueFold.RecordMerge(type, leaves, mentions.maxOf { it.originIndex })
}
// endregion

// region Map entry order
/**
 * The number of keys that an order edge relates. A key sequence of fewer keys, such as a `put` of one key, gives no
 * edge (`docs/specs/map-ordering-spec.md` §1).
 */
internal const val KEYS_PER_ORDER_EDGE = 2

/**
 * The entry order of a map, from its [surviving] mentions and the key sequences [seedSequences] and [sortSequences]
 * (`docs/specs/map-ordering-spec.md` §1). [seedSequences] are those of the seeds of the window other than the winning
 * one, and [sortSequences] those of the `sort`s. [insertionOrder] holds the surviving keys in the order of their first
 * mention, and [MapOrdering.order] is a permutation of it. Keys compare by [valueKey].
 *
 * The winning seed gives a key sequence, and so do the `put`s of each descriptor. Such a sequence holds the keys of the
 * surviving mentions in written order, each key once. Each key sequence gives the order edges of [forEachOrderedPair].
 * Accepts the edges in descending origin index. Since the index order is a linear extension of [reaches], an edge
 * comes after every edge of a descriptor strictly above it. Drops an edge that would close a cycle with the accepted
 * edges.
 *
 * The cycle of a drop is an order conflict ([MapOrderConflict]) when a closing path holds an edge whose origin is
 * incomparable to the dropped edge's. Otherwise each edge on the closing paths comes from the dropped edge's
 * descriptor or from a descriptor strictly above it. The drop is then the higher-wins of
 * `docs/specs/composable-defaults-spec.md` §6.1. A cycle through a strictly higher edge and an incomparable one
 * is a conflict too, which `docs/specs/map-ordering-spec.md` §1 leaves open. [MapOrdering.conflict] holds the cycle of
 * the first conflict. It runs through the first accepted edge that is on a closing path and has an origin incomparable
 * to the dropped edge's.
 *
 * Kahn's algorithm linearizes the accepted edges, and breaks a tie between ready keys by [insertionOrder]. With no
 * edge, the order is [insertionOrder].
 */
private fun resolveMapEntryOrder(
    surviving: List<Mention>,
    seedSequences: List<Pair<Int, List<Any>>>,
    sortSequences: List<Pair<Int, List<Any>>>,
    reaches: Reaches,
    insertionOrder: List<Any>,
): MapOrdering {
    // A key written in two `put`s of one op record keeps the place of its first mention.
    val payloadSequences = LinkedHashMap<Pair<Int, Boolean>, MutableList<Any>>()
    for (mention in surviving) {
        val keys = payloadSequences.getOrPut(mention.originIndex to mention.fromSeed) { ArrayList() }
        val keyId = valueKey(mention.key)
        if (!keys.contains(keyId)) keys.add(keyId)
    }
    val edges = ArrayList<OrderEdge>()
    var sequenceCounter = 0
    for ((group, keys) in payloadSequences) {
        forEachOrderedPair(keys) { before, after -> edges += OrderEdge(before, after, group.first, sequenceCounter++) }
    }
    for ((origin, keys) in seedSequences + sortSequences) {
        forEachOrderedPair(keys) { before, after -> edges += OrderEdge(before, after, origin, sequenceCounter++) }
    }
    if (edges.isEmpty()) return MapOrdering(insertionOrder, null)

    // Acceptance
    edges.sortWith(compareByDescending<OrderEdge> { it.origin }.thenBy { it.sequence })

    val successors = HashMap<Any, LinkedHashSet<Any>>()
    val accepted = ArrayList<OrderEdge>()
    fun incomparable(firstOrigin: Int, secondOrigin: Int): Boolean =
        firstOrigin != secondOrigin && !reaches(firstOrigin, secondOrigin) && !reaches(secondOrigin, firstOrigin)

    // The shortest path of accepted edges from `src` to `dst`, empty when the two are equal. It builds its adjacency on
    // each call, since the acceptance loop calls it only for the first conflict, once for each half of its cycle.
    fun acceptedPath(src: Any, dst: Any): List<OrderEdge> {
        if (src == dst) return emptyList()
        val adjacency = HashMap<Any, MutableList<OrderEdge>>()
        for (e in accepted) adjacency.getOrPut(e.from) { ArrayList() }.add(e)
        val arrivedBy = HashMap<Any, OrderEdge>()
        val queue = ArrayDeque<Any>().apply { addLast(src) }
        val visited = HashSet<Any>().apply { add(src) }
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node == dst) break
            for (e in adjacency[node].orEmpty()) if (visited.add(e.to)) { arrivedBy[e.to] = e; queue.addLast(e.to) }
        }
        val path = ArrayList<OrderEdge>()
        var cur = dst
        while (cur != src) { val e = arrivedBy[cur] ?: return emptyList(); path.add(e); cur = e.from }
        path.reverse()
        return path
    }

    var conflict: RawOrderConflict? = null
    for (edge in edges) {
        if (edge.from == edge.to) continue
        val fromSuccessors = successors.getOrPut(edge.from) { LinkedHashSet() }
        if (edge.to in fromSuccessors) continue
        if (precedes(successors, edge.to, edge.from)) {
            // The edge would close a cycle, and this loop drops it. The first drop with an incomparable partner on
            // a closing path is the conflict.
            if (conflict == null) {
                val partner = accepted.firstOrNull { other ->
                    incomparable(edge.origin, other.origin) && precedes(successors, edge.to, other.from) &&
                        precedes(successors, other.to, edge.from)
                }
                if (partner != null) {
                    val cycleEdges = buildList {
                        add(edge)
                        addAll(acceptedPath(edge.to, partner.from))
                        add(partner)
                        addAll(acceptedPath(partner.to, edge.from))
                    }
                    // The start of the cycle (see `MapOrderConflict`).
                    val startAt = cycleEdges.indices.minByOrNull { insertionOrder.indexOf(cycleEdges[it].from) } ?: 0
                    val rotated = cycleEdges.subList(startAt, cycleEdges.size) + cycleEdges.subList(0, startAt)
                    conflict = RawOrderConflict(rotated.map { RawCycleEdge(it.origin, it.from, it.to) })
                }
            }
            continue
        }
        fromSuccessors.add(edge.to)
        accepted += edge
    }

    // Linearization
    val inDegree = HashMap<Any, Int>()
    for (keyId in insertionOrder) inDegree[keyId] = 0
    for ((_, targets) in successors) for (target in targets) inDegree[target] = (inDegree[target] ?: 0) + 1
    val position = HashMap<Any, Int>()
    insertionOrder.forEachIndexed { index, keyId -> position[keyId] = index }
    val ready = insertionOrder.filterTo(ArrayList()) { inDegree.getValue(it) == 0 }
    val result = ArrayList<Any>(insertionOrder.size)
    while (ready.isNotEmpty()) {
        val next = ready.minByOrNull { position.getValue(it) }!!
        ready.remove(next)
        result += next
        successors[next]?.forEach { successor ->
            val remaining = inDegree.getValue(successor) - 1
            inDegree[successor] = remaining
            if (remaining == 0) ready.add(successor)
        }
    }
    return MapOrdering(result, conflict)
}

/**
 * Calls [action] with each pair of [sequence], the earlier element first. These pairs are the order edges of a key
 * sequence, every pair and not only adjacent ones (`docs/specs/map-ordering-spec.md` §1). For example, `[a, b, c]`
 * gives `a<b`, `a<c` and `b<c`.
 */
internal inline fun <T> forEachOrderedPair(sequence: List<T>, action: (before: T, after: T) -> Unit) {
    for (earlier in sequence.indices) for (later in earlier + 1 until sequence.size) action(sequence[earlier], sequence[later])
}

/** Whether a path of the edges of [successors] leads from [from] to [to]. */
internal fun precedes(successors: Map<Any, Set<Any>>, from: Any, to: Any): Boolean {
    if (from == to) return true
    val stack = ArrayDeque<Any>()
    stack.addLast(from)
    val visited = HashSet<Any>()
    while (stack.isNotEmpty()) {
        val node = stack.removeLast()
        if (!visited.add(node)) continue
        if (node == to) return true
        successors[node]?.forEach { stack.addLast(it) }
    }
    return false
}

/**
 * An order edge, [from] before [to], of the descriptor at index [origin]. [sequence] is its place in the order in which
 * [resolveMapEntryOrder] builds the edges. [resolveMapEntryOrder] accepts the edges of one origin in that order.
 */
private class OrderEdge(val from: Any, val to: Any, val origin: Int, val sequence: Int)

/**
 * The result of [resolveMapEntryOrder]. With a conflict ([MapFoldResult.orderConflict]), [order] is a fallback order.
 * Both hold the [valueKey] of each key, which [foldMap] maps back to the key.
 */
private class MapOrdering(val order: List<Any>, val conflict: RawOrderConflict?)

/** A [MapOrderCycleEdge] that holds the [valueKey] of each key. */
private class RawCycleEdge(val origin: Int, val before: Any, val after: Any)

/** A [MapOrderConflict] whose edges hold the [valueKey] of each key. */
private class RawOrderConflict(val cycle: List<RawCycleEdge>)
// endregion
