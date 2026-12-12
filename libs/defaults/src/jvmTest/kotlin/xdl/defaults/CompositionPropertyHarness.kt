package xdl.defaults

// The fixtures of the property tests of the container composition. They build points and generators, transcribe the
// fold order (`specRel`), and give the canonical forms of a composed cell.

import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.filter
import io.kotest.property.arbitrary.flatMap
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import kotlin.random.Random
import xdl.eval.EffectiveProperty
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveValue
import xdl.eval.ListComposedCell
import xdl.eval.ListDescriptor
import xdl.eval.ListFoldResult
import xdl.eval.MapComposedCell
import xdl.eval.MapDescriptor
import xdl.eval.MapFoldResult
import xdl.eval.MapValueContribution
import xdl.eval.MapValueFold
import xdl.eval.Provenance
import xdl.eval.RECORD_LEAF_ALPHABET
import xdl.eval.RecordLeafContribution
import xdl.eval.SCALAR_STRING_ALPHABET
import xdl.eval.SHARED_RECORD_TYPE
import xdl.eval.STRING_TYPE
import xdl.eval.ScopeKey
import xdl.eval.arbListDescriptor
import xdl.eval.arbMapDescriptors
import xdl.eval.arbScalarValue
import xdl.eval.poisonPathKey
import xdl.eval.sameFullDescriptor
import xdl.eval.strValue
import xdl.eval.valueKey
import xdl.eval.writtenValueKey

// region Layers and contributors
internal val PLUGIN = LayerId("plugin")
internal val SETTINGS = LayerId("settings")
internal val CONFIG = LayerId("config")
internal val LAYERS: Layers = Layers.of(listOf(PLUGIN, SETTINGS, CONFIG))

internal val CONTRIBUTOR_POOL = listOf("c1", "c2", "c3", "c4")
// endregion

// region Values and descriptors
/** A string value equal to a generated one ([strValue]). */
internal fun strVal(s: String): EffectiveValue = strValue(s)

/** A map key equal to a generated one ([strValue]). */
internal fun mapKeyVal(k: String): EffectiveValue = strValue(k)

internal fun scalarPut(key: String, value: String): List<Pair<EffectiveValue, MapValueContribution>> =
    listOf(mapKeyVal(key) to MapValueContribution.Scalar(strVal(value)))

internal fun recordPut(key: String, leaves: Map<String, String>): Pair<EffectiveValue, MapValueContribution> =
    mapKeyVal(key) to MapValueContribution.NestedRecord(
        type = SHARED_RECORD_TYPE,
        leaves = leaves.map { (name, v) -> RecordLeafContribution(name = name, contribution = MapValueContribution.Scalar(strVal(v))) },
    )

internal fun recordValue(vararg props: EffectiveProperty): EffectiveRecord = EffectiveRecord(
    properties = props.toList(),
    activeExtensions = emptyList(),
    type = SHARED_RECORD_TYPE,
    nameLoc = -1,
    nameEndLoc = -1,
    loc = -1,
    endLoc = -1,
)

internal fun leafProp(name: String, value: String, provenance: Provenance): EffectiveProperty =
    EffectiveProperty(name = name, type = STRING_TYPE, value = strVal(value), provenance = provenance, nameLoc = -1, nameEndLoc = -1)
// endregion

// region Point construction
internal fun listPoint(
    contributor: String,
    descriptor: ListDescriptor,
    layer: LayerId = PLUGIN,
    rank: Int = 0,
    scope: ScopeKey = ScopeKey.Root("T"),
    idx: Int = 0,
): ContainerCellComposer.ContainerPoint<ListDescriptor> = ContainerCellComposer.ContainerPoint(
    layer, ContributorId(contributor), rank, descriptor,
    documentName = "doc-$contributor-$idx", loc = -1, endLoc = -1, keyLabel = contributor, scope = scope,
)

internal fun mapPoint(
    contributor: String,
    descriptor: MapDescriptor,
    layer: LayerId = PLUGIN,
    rank: Int = 0,
    scope: ScopeKey = ScopeKey.Root("T"),
    idx: Int = 0,
): ContainerCellComposer.ContainerPoint<MapDescriptor> = ContainerCellComposer.ContainerPoint(
    layer, ContributorId(contributor), rank, descriptor,
    documentName = "doc-$contributor-$idx", loc = -1, endLoc = -1, keyLabel = contributor, scope = scope,
)
// endregion

// region The fold order of the spec
/** The relation of one point to another by [specRel]. */
internal enum class SpecRel { ABOVE, BELOW, INCOMPARABLE }

/**
 * The relation of [a] to [b] by the fold order of `docs/specs/composable-defaults-spec.md` §2. It does not read
 * [ContainerCellComposer.ContainerPoint.plane] (`docs/specs/presets-spec.md` §17.2), since every point that the
 * generators build is a written point.
 *
 * Deliberate: it is written from the spec, and does not call the composer's `compare`, so that a test checks the
 * composer against the spec.
 */
internal fun <D> specRel(
    a: ContainerCellComposer.ContainerPoint<D>,
    b: ContainerCellComposer.ContainerPoint<D>,
    layers: Layers,
    authority: AuthorityOrder,
): SpecRel {
    val pa = layers.precedence(a.layer)
    val pb = layers.precedence(b.layer)
    if (pa != pb) return if (pa > pb) SpecRel.ABOVE else SpecRel.BELOW
    return if (a.contributor == b.contributor) {
        when {
            a.rank == b.rank -> SpecRel.INCOMPARABLE
            a.rank < b.rank -> SpecRel.ABOVE
            else -> SpecRel.BELOW
        }
    } else {
        when (authority.compare(a.contributor, b.contributor)) {
            Authority.ABOVE -> SpecRel.ABOVE
            Authority.BELOW -> SpecRel.BELOW
            Authority.INCOMPARABLE -> SpecRel.INCOMPARABLE
        }
    }
}

/**
 * A random linear extension of [specRel] over [points], lowest priority first. At each step it picks one of the
 * lowest points left at random.
 */
internal fun <D> randomLinearExtension(
    points: List<ContainerCellComposer.ContainerPoint<D>>,
    layers: Layers,
    authority: AuthorityOrder,
    rnd: Random,
): List<ContainerCellComposer.ContainerPoint<D>> {
    val remaining = points.toMutableList()
    val result = ArrayList<ContainerCellComposer.ContainerPoint<D>>(points.size)
    while (remaining.isNotEmpty()) {
        val minimals = remaining.filter { x -> remaining.none { y -> y !== x && specRel(x, y, layers, authority) == SpecRel.ABOVE } }
        val pick = minimals[rnd.nextInt(minimals.size)]
        result += pick
        remaining.remove(pick)
    }
    return result
}
// endregion

// region Canonical forms
// The forms by which two results compare, whatever the order of the points. A list keeps the order of its elements,
// which is part of its value (`docs/specs/composable-defaults-spec.md` §5.1). The leaf poisons of a cell compare as a
// set, and so do the entries of a map.

internal fun multiset(values: List<Any>): Map<Any, Int> = values.groupingBy { it }.eachCount()

internal fun canonListFold(f: ListFoldResult): Any = listOf(
    f.poisoned,
    f.restrictCollision,
    f.elements.map { writtenValueKey(it.value) },
    multiset(f.removed.map { writtenValueKey(it.value) }),
)

/**
 * The canonical form of the map fold [f].
 *
 * TODO: Compare the entries of [f] in their order, and add the order poisons of the cell to [canonMapCell]. Today the
 * entries compare as a set. Two cells with entries in different orders then compare equal, though the order is part
 * of the value (`docs/specs/map-ordering-spec.md` §1).
 */
internal fun canonMapFold(f: MapFoldResult): Any = listOf(
    f.poisoned,
    f.restrictCollision,
    f.entries.map { valueKey(it.key) to canonValueFold(it.value) }.toSet(),
    multiset(f.removed.map { valueKey(it.key) }),
)

internal fun canonValueFold(v: MapValueFold): Any = when (v) {
    is MapValueFold.ScalarValue -> listOf("scalar", writtenValueKey(v.value))
    is MapValueFold.ListValue -> listOf("list", canonListFold(v.fold))
    is MapValueFold.MapValue -> listOf("map", canonMapFold(v.fold))
    is MapValueFold.RecordMerge -> listOf(
        "record",
        v.leaves.map { (name, fold) -> name to canonValueFold(fold) }.toSet(),
    )
}

/**
 * Each element of the fold with the document of its point. A test then asserts which of two points that write one
 * value contributes it. Two incomparable points with different prepends, or different appends, poison
 * (`docs/specs/composable-defaults-spec.md` §5.4), so a third incomparable point can only repeat a payload.
 */
internal fun ListComposedCell.elementTrace(): List<Pair<String, Any>> =
    fold.elements.map { origins[it.originIndex].documentName to writtenValueKey(it.value) }

/** The entries of a fold whose values are all scalars, as a set of keys and values, with no document and no order. */
internal fun MapComposedCell.entryTrace(): Set<Pair<Any, EffectiveValue>> =
    fold.entries.map { valueKey(it.key) to (it.value as MapValueFold.ScalarValue).value }.toSet()

internal fun canonListCell(cell: ListComposedCell): Any = listOf(
    cell.cellPoison != null,
    canonListFold(cell.fold),
)

internal fun canonMapCell(cell: MapComposedCell): Any = listOf(
    cell.cellPoison != null,
    canonMapFold(cell.fold),
    cell.leafPoisons.map { it.path.poisonPathKey() }.toSet(),
)
// endregion

// region Generators
private val CONTRIBUTOR_PAIRS: List<Pair<Int, Int>> =
    CONTRIBUTOR_POOL.indices.flatMap { i -> (i + 1 until CONTRIBUTOR_POOL.size).map { j -> i to j } }

private fun arbWeightedBoolean(pTruePercent: Int): Arb<Boolean> = Arb.int(1..100).map { it <= pTruePercent }

/**
 * A random dependency graph over [CONTRIBUTOR_POOL], with no cycle, since an edge goes only from a contributor to a
 * later one of the pool.
 */
internal val arbDependsOn: Arb<Map<ContributorId, Set<ContributorId>>> =
    Arb.list(arbWeightedBoolean(25), CONTRIBUTOR_PAIRS.size..CONTRIBUTOR_PAIRS.size).map { flags ->
        val m = mutableMapOf<ContributorId, MutableSet<ContributorId>>()
        CONTRIBUTOR_PAIRS.forEachIndexed { idx, (i, j) ->
            if (flags[idx]) m.getOrPut(ContributorId(CONTRIBUTOR_POOL[i])) { mutableSetOf() }.add(ContributorId(CONTRIBUTOR_POOL[j]))
        }
        m
    }

internal val arbContributorChoice: Arb<String> = Arb.element(CONTRIBUTOR_POOL)
internal val arbLayerChoice: Arb<LayerId> = Arb.element(listOf(PLUGIN, SETTINGS, CONFIG))
internal val arbRankChoice: Arb<Int> = Arb.int(0..2)

/** Generated points of a list cell, with the authority order of their contributors. */
internal class ListPointsBundle(val points: List<ContainerCellComposer.ContainerPoint<ListDescriptor>>, val authority: AuthorityOrder)
/** Generated points of a map cell, with the authority order of their contributors. */
internal class MapPointsBundle(val points: List<ContainerCellComposer.ContainerPoint<MapDescriptor>>, val authority: AuthorityOrder)

/** The generated fields of a point of [arbListPointsBundle]. */
private data class ListPointMeta(val contributor: String, val layer: LayerId, val rank: Int, val descriptor: ListDescriptor)

/**
 * Points of a list cell, each with a random contributor, layer, rank and descriptor ([arbListDescriptor]), and a random
 * authority order.
 */
internal val arbListPointsBundle: Arb<ListPointsBundle> =
    Arb.bind(
        Arb.list(
            Arb.bind(arbContributorChoice, arbLayerChoice, arbRankChoice, arbListDescriptor(arbScalarValue), ::ListPointMeta),
            1..6,
        ),
        arbDependsOn,
    ) { metas, dep ->
        val points = metas.mapIndexed { idx, m -> listPoint(m.contributor, m.descriptor, m.layer, m.rank, idx = idx) }
        ListPointsBundle(points, AuthorityOrder.reachability(dep))
    }

/** The generated fields of a point of [arbMapPointsBundle], all but its descriptor. */
private data class PointHead(val contributor: String, val layer: LayerId, val rank: Int)

/**
 * The same as [arbListPointsBundle] for a map cell, whose descriptors share the kinds of each key
 * ([arbMapDescriptors]).
 */
internal val arbMapPointsBundle: Arb<MapPointsBundle> =
    Arb.list(Arb.bind(arbContributorChoice, arbLayerChoice, arbRankChoice, ::PointHead), 1..6).flatMap { heads ->
        Arb.bind(arbMapDescriptors(heads.size..heads.size), arbDependsOn) { descriptors, dep ->
            val points = heads.zip(descriptors).mapIndexed { idx, (head, d) ->
                mapPoint(head.contributor, d, head.layer, head.rank, idx = idx)
            }
            MapPointsBundle(points, AuthorityOrder.reachability(dep))
        }
    }

/** The generated shape of a point of [arbUniquePayloadListBundle]. */
private data class UniqueCounts(
    val contributor: String,
    val layer: LayerId,
    val rank: Int,
    val prependCount: Int,
    val appendCount: Int,
    /** The targets of the point's `remove`; see [arbPhantomOrRealTarget]. */
    val removeTargets: List<String>,
)

/**
 * A target of a `remove`, named as the payloads of [arbUniquePayloadListBundle] are. The generator draws it with no
 * regard to the points, so that it names a written value or none.
 */
private val arbPhantomOrRealTarget: Arb<String> =
    Arb.bind(Arb.int(0..5), Arb.element(listOf("p", "a")), Arb.int(0..2)) { idx, kind, n -> "v$idx-$kind$n" }

/**
 * Points of a list cell with prepends, appends and removes, and no seed-setting op. Each prepended or appended value
 * is unique to its point, so that no two points that prepend or append agree, and no dedup hides a conflict. A
 * `remove` may name a written value or none ([arbPhantomOrRealTarget]).
 */
internal val arbUniquePayloadListBundle: Arb<ListPointsBundle> =
    Arb.bind(
        Arb.list(
            Arb.bind(
                Arb.bind(arbContributorChoice, arbLayerChoice, arbRankChoice, Arb.int(0..2), Arb.int(0..2), ::UniqueCountsBase),
                Arb.list(arbPhantomOrRealTarget, 0..2),
            ) { base, removeTargets -> UniqueCounts(base.contributor, base.layer, base.rank, base.prependCount, base.appendCount, removeTargets) },
            1..6,
        ),
        arbDependsOn,
    ) { counts, dep ->
        val points = counts.mapIndexed { idx, c ->
            val prepend = (0 until c.prependCount).map { n -> strVal("v$idx-p$n") }
            val append = (0 until c.appendCount).map { n -> strVal("v$idx-a$n") }
            val remove = c.removeTargets.map { strVal(it) }
            listPoint(c.contributor, ListDescriptor(prepend = prepend, append = append, remove = remove), c.layer, c.rank, idx = idx)
        }
        ListPointsBundle(points, AuthorityOrder.reachability(dep))
    }

/** The first five fields of [UniqueCounts], which [arbUniquePayloadListBundle] binds before the targets of removes. */
private data class UniqueCountsBase(val contributor: String, val layer: LayerId, val rank: Int, val prependCount: Int, val appendCount: Int)

/** Two different strings of [SCALAR_STRING_ALPHABET]. */
internal val arbDistinctPair: Arb<Pair<String, String>> =
    Arb.bind(Arb.element(SCALAR_STRING_ALPHABET), Arb.element(SCALAR_STRING_ALPHABET)) { a, b -> a to b }
        .filter { it.first != it.second }

/** The leaves of a record on which two contributors agree, and those on which they disagree. */
internal data class LocalityCase(val agree: List<String>, val disagree: List<String>)

/** A random split of [RECORD_LEAF_ALPHABET] into a [LocalityCase] with at least one leaf that disagrees. */
internal val arbRecordLocalityCase: Arb<LocalityCase> =
    Arb.list(Arb.boolean(), RECORD_LEAF_ALPHABET.size..RECORD_LEAF_ALPHABET.size).map { flags ->
        val disagree = RECORD_LEAF_ALPHABET.filterIndexed { i, _ -> flags[i] }
        val agree = RECORD_LEAF_ALPHABET.filterIndexed { i, _ -> !flags[i] }
        LocalityCase(agree, disagree)
    }.filter { it.disagree.isNotEmpty() }

/**
 * The orders of [points] that a property compares with the order of the input: the reversal, then three shuffles of
 * `Random(seed)`. The reversal swaps every pair at once. A result that depends on which of two points a scan meets
 * first then fails at the first comparison. The shuffles sample the other orders.
 *
 * Deliberate: the shuffles take a generated seed, and not an unseeded `Random`. The seed that Kotest reports for a
 * failure then repeats the comparison that failed.
 */
internal fun <T> permutationsOf(points: List<T>, seed: Long): List<List<T>> {
    val rnd = Random(seed)
    return listOf(points.reversed()) + List(3) { points.shuffled(rnd) }
}
// endregion
