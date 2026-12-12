package xdl.eval

// The generators of kotest property tests for the inputs of the fold of a container cell: `ListDescriptor`,
// `MapDescriptor` and their payloads (`docs/specs/composable-defaults-spec.md` §5.1 and §6.1). They are public so that
// the modules that depend on this one test with the same distributions.
//
// Deliberate: the alphabets are small, and not the wide defaults of kotest. Two strings that `arbScalarValue` draws
// from the four of `SCALAR_STRING_ALPHABET` are equal one time in four. A property test then also checks a `remove`, an
// agreement and a dedup on values that are equal by V-EQ (§5.2).

import io.kotest.property.Arb
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.flatMap
import io.kotest.property.arbitrary.frequency
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.shuffle

// region Alphabets
val SCALAR_STRING_ALPHABET: List<String> = listOf("a", "b", "c", "d")

val SCALAR_INT_ALPHABET: List<Long> = listOf(1L, 2L, 3L)

/** The keys of a map that [arbMapDescriptor] generates. A nested map has the keys of [NESTED_MAP_KEY_ALPHABET]. */
val MAP_KEY_ALPHABET: List<String> = listOf("k1", "k2", "k3", "k4")

/**
 * The keys of a generated nested map ([MapValueContribution.NestedMap]).
 *
 * Deliberate: they are not those of [MAP_KEY_ALPHABET], so that a failing case shows which keys are of a nested map.
 */
val NESTED_MAP_KEY_ALPHABET: List<String> = listOf("nk1", "nk2")

/** The property names of each generated record, whether a record value or the record of a map value. */
val RECORD_LEAF_ALPHABET: List<String> = listOf("p", "q", "r")
// endregion

// region Shared types and values
val STRING_TYPE: ResolvedType = ResolvedPrimitive(PrimitiveKind.String)

val INT_TYPE: ResolvedType = ResolvedPrimitive(PrimitiveKind.Int)

/**
 * The type of every generated record value, and of every `NestedRecord` contribution outside a union. Two of these
 * records are of the same type only when they share this instance, since [ResolvedRecord] compares by identity.
 */
val SHARED_RECORD_TYPE: ResolvedRecord =
    ResolvedRecord(QName(listOf("test", "Rec")), properties = emptyList(), traits = emptySet())

val UNION_BRANCH_SCALAR: ResolvedType = ResolvedPrimitive(PrimitiveKind.String)

/**
 * The branch of a generated [MapValueContribution.UnionValue] whose value is a record, and the type of that record. In
 * the generated data, the record branch of a union and the record value of a map are two declarations, this one and
 * [SHARED_RECORD_TYPE].
 *
 * Every generated record branch is this instance, so that two of them are one branch. A comparison of two union values
 * reads their branches ([MapValueContribution.UnionValue]), and [ResolvedRecord] compares by identity.
 */
val UNION_BRANCH_RECORD: ResolvedRecord =
    ResolvedRecord(QName(listOf("test", "UnionRec")), properties = emptyList(), traits = emptySet())

/**
 * A string value of [STRING_TYPE] with no source range, as every generated string is. It is public so that a test can
 * build a value, such as a map key, equal to a generated one.
 */
fun strValue(s: String): EffectiveValue = EffectivePrimitive(PrimitiveValue.Str(s), STRING_TYPE, loc = -1, endLoc = -1)
// endregion

// region Weighted choice
private fun <A> weighted(vararg options: Pair<Int, Arb<A>>): Arb<A> {
    require(options.size >= 2) { "weighted() needs at least two options" }
    return Arb.frequency(options[0], options[1], *options.copyOfRange(2, options.size))
}
// endregion

// region Scalars and records
val arbScalarValue: Arb<EffectiveValue> = run {
    val str: Arb<EffectiveValue> = Arb.element(SCALAR_STRING_ALPHABET).map { strValue(it) }
    val int: Arb<EffectiveValue> = Arb.element(SCALAR_INT_ALPHABET).map {
        EffectivePrimitive(PrimitiveValue.Int(it), INT_TYPE, loc = -1, endLoc = -1)
    }
    weighted(80 to str, 20 to int)
}

/**
 * The provenance of a generated record property. It is sometimes [Provenance.SchemaDefault], so that the two readings
 * of V-EQ, [writtenValueEquals] and [valueEquals], differ on some generated records.
 */
private val arbLeafProvenance: Arb<Provenance> = weighted(
    70 to Arb.constant<Provenance>(Provenance.Config),
    30 to Arb.constant<Provenance>(Provenance.SchemaDefault),
)

private val arbRecordProperty: Arb<EffectiveProperty> =
    Arb.bind(Arb.element(RECORD_LEAF_ALPHABET), arbScalarValue, arbLeafProvenance) { name, value, prov ->
        EffectiveProperty(name = name, type = value.type, value = value, provenance = prov, nameLoc = -1, nameEndLoc = -1)
    }

/**
 * A record value of type [SHARED_RECORD_TYPE], with one to three properties whose names are in [RECORD_LEAF_ALPHABET].
 * Two properties of a record can have one name, since the generator draws the names with replacement.
 */
val arbRecordValue: Arb<EffectiveRecord> =
    Arb.list(arbRecordProperty, 1..3).map { props ->
        EffectiveRecord(
            properties = props,
            activeExtensions = emptyList(),
            type = SHARED_RECORD_TYPE,
            nameLoc = -1,
            nameEndLoc = -1,
            loc = -1,
            endLoc = -1,
        )
    }

val arbScalarOrRecordValue: Arb<EffectiveValue> =
    weighted(60 to arbScalarValue, 40 to arbRecordValue.map { it as EffectiveValue })
// endregion

// region List descriptors
private val arbSeedOp: Arb<SeedOp> = weighted(
    60 to Arb.constant(SeedOp.SEED),
    20 to Arb.constant(SeedOp.RESET),
    20 to Arb.constant(SeedOp.RESTRICT),
)

private val arbSeedOpOrNull: Arb<SeedOp?> = weighted(
    40 to arbSeedOp.map { it as SeedOp? },
    60 to Arb.constant<SeedOp?>(null),
)

private val arbIsConfigDescriptor: Arb<Boolean> = weighted(
    15 to Arb.constant(true),
    85 to Arb.constant(false),
)

/**
 * A [ListDescriptor] of elements that [elementArb] draws. It has a seed op in about two of five draws, with zero to
 * three seed elements. [elementArb] draws the elements of `remove` too, so that a remove can match an element of
 * another descriptor.
 */
fun arbListDescriptor(elementArb: Arb<EffectiveValue> = arbScalarValue): Arb<ListDescriptor> =
    Arb.bind(
        arbSeedOpOrNull,
        Arb.list(elementArb, 0..3),
        Arb.list(elementArb, 0..2),
        Arb.list(elementArb, 0..2),
        Arb.list(elementArb, 0..2),
        arbIsConfigDescriptor,
    ) { seed, seedElements, prepend, append, remove, isConfig ->
        ListDescriptor(
            seed = seed,
            seedElements = if (seed == null) emptyList() else seedElements,
            prepend = prepend,
            append = append,
            remove = remove,
            isConfigDescriptor = isConfig,
        )
    }

/**
 * A list of [countRange] descriptors that [arbListDescriptor] draws, lowest priority first, the order of [foldList].
 */
fun arbListDescriptors(elementArb: Arb<EffectiveValue> = arbScalarValue, countRange: IntRange = 0..6): Arb<List<ListDescriptor>> =
    Arb.list(arbListDescriptor(elementArb), countRange)

val arbScalarListDescriptors: Arb<List<ListDescriptor>> = arbListDescriptors(arbScalarValue)

val arbMixedListDescriptors: Arb<List<ListDescriptor>> = arbListDescriptors(arbScalarOrRecordValue)
// endregion

// region Map value contributions and map descriptors
/** The case of a generated [MapValueContribution], which stands for the declared type of a value ([KeyPlan]). */
private enum class MapValueKind { Scalar, NestedList, NestedRecord, NestedMap, UnionValue }

private val arbMapValueKind: Arb<MapValueKind> = weighted(
    50 to Arb.constant(MapValueKind.Scalar),
    20 to Arb.constant(MapValueKind.NestedList),
    15 to Arb.constant(MapValueKind.NestedRecord),
    10 to Arb.constant(MapValueKind.NestedMap),
    5 to Arb.constant(MapValueKind.UnionValue),
)

/** The kind of each leaf name of a `NestedRecord` contribution, which [arbKeyPlan] draws into each [KeyPlan]. */
private val arbLeafKindByName: Arb<Map<String, MapValueKind>> =
    Arb.bind(RECORD_LEAF_ALPHABET.map { arbMapValueKind }) { kinds -> RECORD_LEAF_ALPHABET.zip(kinds).toMap() }

/** The kind of each key of a `NestedMap` contribution, which [arbKeyPlan] draws into each [KeyPlan]. */
private val arbNestedMapKindByKey: Arb<Map<String, MapValueKind>> =
    Arb.bind(NESTED_MAP_KEY_ALPHABET.map { arbMapValueKind }) { kinds -> NESTED_MAP_KEY_ALPHABET.zip(kinds).toMap() }

private fun arbRecordLeaf(leafKinds: Map<String, MapValueKind>, depth: Int): Arb<RecordLeafContribution> =
    Arb.element(RECORD_LEAF_ALPHABET).flatMap { name ->
        val childKind = leafKinds[name] ?: MapValueKind.Scalar
        contributionArbForKind(childKind, leafKinds = emptyMap(), nestedMapKinds = emptyMap(), depth = depth + 1)
            .map { c -> RecordLeafContribution(name = name, contribution = c) }
    }

private fun arbUnionContribution(leafKinds: Map<String, MapValueKind>, depth: Int): Arb<MapValueContribution.UnionValue> =
    weighted(
        1 to arbScalarValue.map { MapValueContribution.UnionValue(UNION_BRANCH_SCALAR, MapValueContribution.Scalar(it)) },
        1 to Arb.list(arbRecordLeaf(leafKinds, depth), 1..3).map { leaves ->
            MapValueContribution.UnionValue(UNION_BRANCH_RECORD, MapValueContribution.NestedRecord(UNION_BRANCH_RECORD, leaves))
        },
    )

/**
 * The depth from which [contributionArbForKind] generates only scalars, whatever the kind. It bounds the nesting of a
 * generated value. A contribution at depth 0 has its leaves or entries at depth 1, and theirs are scalars.
 */
private const val SCALAR_ONLY_DEPTH = 2

/**
 * A [MapValueContribution] of the case [kind] at [depth], or a scalar from [SCALAR_ONLY_DEPTH] on. [leafKinds] gives
 * the kinds of the leaves of a `NestedRecord` or of the record branch of a `UnionValue`. [nestedMapKinds] gives those
 * of the keys of a `NestedMap` ([KeyPlan]).
 */
private fun contributionArbForKind(
    kind: MapValueKind,
    leafKinds: Map<String, MapValueKind>,
    nestedMapKinds: Map<String, MapValueKind>,
    depth: Int,
): Arb<MapValueContribution> {
    if (depth >= SCALAR_ONLY_DEPTH) return arbScalarValue.map { MapValueContribution.Scalar(it) }
    return when (kind) {
        MapValueKind.Scalar -> arbScalarValue.map { MapValueContribution.Scalar(it) }
        MapValueKind.NestedList -> arbListDescriptor(arbScalarValue).map { MapValueContribution.NestedList(it) }
        MapValueKind.NestedRecord -> Arb.list(arbRecordLeaf(leafKinds, depth), 1..3).map { leaves ->
            MapValueContribution.NestedRecord(SHARED_RECORD_TYPE, leaves)
        }
        MapValueKind.NestedMap -> arbNestedMapDescriptor(nestedMapKinds, depth + 1).map { MapValueContribution.NestedMap(it) }
        MapValueKind.UnionValue -> arbUnionContribution(leafKinds, depth)
    }
}

/**
 * The [MapDescriptor] of a `NestedMap` contribution, over [NESTED_MAP_KEY_ALPHABET], with the kind of each key from
 * [nestedMapKinds] ([KeyPlan]). Its entries are at [depth]. A key is in the seed or in the `put` of the descriptor, not
 * both, as in [arbMapDescriptor].
 *
 * The leaves and keys below an entry are scalars, since [arbNestedEntriesForKeys] gives them no kinds. The same holds
 * below a record leaf ([arbRecordLeaf]). A generated value then has kinds at its first nested level, and none deeper.
 * [SCALAR_ONLY_DEPTH] makes those leaves and keys scalars too.
 */
private fun arbNestedMapDescriptor(nestedMapKinds: Map<String, MapValueKind>, depth: Int): Arb<MapDescriptor> =
    Arb.bind(arbSeedOpOrNull, arbKeySubsetFrom(NESTED_MAP_KEY_ALPHABET, 0..2)) { seed, keys -> seed to keys }.flatMap { (seed, seedKeys) ->
        val effectiveSeedKeys = if (seed == null) emptyList() else seedKeys
        val putPool = NESTED_MAP_KEY_ALPHABET - effectiveSeedKeys.toSet()
        Arb.bind(
            arbNestedEntriesForKeys(nestedMapKinds, effectiveSeedKeys, depth),
            arbKeySubsetFrom(putPool, 0..2).flatMap { keys -> arbNestedEntriesForKeys(nestedMapKinds, keys, depth) },
            arbKeySubsetFrom(NESTED_MAP_KEY_ALPHABET, 0..1),
            arbIsConfigDescriptor,
        ) { seedEntries, put, removeKeys, isConfig ->
            MapDescriptor(
                seed = seed,
                seedEntries = seedEntries,
                put = put,
                removeKeys = removeKeys.map(::strValue),
                isConfigDescriptor = isConfig,
            )
        }
    }

/**
 * The entries of [keys] of a nested map, in their order, each with a contribution at [depth] of its kind in
 * [nestedMapKinds]. The leaves and keys below an entry have no kinds; see [arbNestedMapDescriptor].
 */
private fun arbNestedEntriesForKeys(
    nestedMapKinds: Map<String, MapValueKind>,
    keys: List<String>,
    depth: Int,
): Arb<List<Pair<EffectiveValue, MapValueContribution>>> =
    if (keys.isEmpty()) {
        Arb.constant(emptyList())
    } else {
        Arb.bind(
            keys.map { k ->
                val childKind = nestedMapKinds[k] ?: MapValueKind.Scalar
                contributionArbForKind(childKind, leafKinds = emptyMap(), nestedMapKinds = emptyMap(), depth = depth)
                    .map { c -> strValue(k) to c }
            },
        ) { it }
    }

/**
 * A [MapValueContribution] at [depth], of a random case. It is a scalar in half of the draws, and otherwise a nested
 * list, record, map or union value. From [SCALAR_ONLY_DEPTH] on, it is a scalar.
 *
 * Two draws can differ in case, but two mentions of one key are of one case ([MapValueContribution]). The descriptors
 * of [arbMapDescriptors] give such mentions.
 */
fun arbMapValueContribution(depth: Int = 0): Arb<MapValueContribution> =
    Arb.bind(arbMapValueKind, arbLeafKindByName, arbNestedMapKindByKey) { kind, leafKinds, nestedMapKinds -> Triple(kind, leafKinds, nestedMapKinds) }
        .flatMap { (kind, leafKinds, nestedMapKinds) -> contributionArbForKind(kind, leafKinds, nestedMapKinds, depth) }

/**
 * The kinds of the value at one key of a generated map:
 *
 * - [kind], the case of its contribution;
 * - [leafKinds], the kind of each leaf name of its record, which [contributionArbForKind] reads when [kind] is
 *   `NestedRecord` or `UnionValue`;
 * - [nestedMapKinds], the kind of each key of its nested map, which [contributionArbForKind] reads when [kind] is
 *   `NestedMap`.
 *
 * [arbKindsByKey] draws one plan for each key of a descriptor list. Every mention of the key in the list then has a
 * contribution of one case, at its leaves and nested keys too. The fold of a key reads its mentions by the declared
 * type of its value, the same for every mention (`docs/specs/composable-defaults-spec.md` §6.1).
 */
private data class KeyPlan(val kind: MapValueKind, val leafKinds: Map<String, MapValueKind>, val nestedMapKinds: Map<String, MapValueKind>)

private val arbKeyPlan: Arb<KeyPlan> = Arb.bind(arbMapValueKind, arbLeafKindByName, arbNestedMapKindByKey, ::KeyPlan)

private val arbKindsByKey: Arb<Map<String, KeyPlan>> =
    Arb.bind(MAP_KEY_ALPHABET.map { arbKeyPlan }) { plans -> MAP_KEY_ALPHABET.zip(plans).toMap() }

private fun arbKeySubsetFrom(pool: List<String>, countRange: IntRange): Arb<List<String>> =
    if (pool.isEmpty()) {
        Arb.constant(emptyList())
    } else {
        Arb.bind(Arb.shuffle(pool), Arb.int(countRange)) { shuffled, n -> shuffled.take(n.coerceIn(0, shuffled.size)) }
    }

private fun arbKeySubset(countRange: IntRange): Arb<List<String>> = arbKeySubsetFrom(MAP_KEY_ALPHABET, countRange)

private fun arbEntriesForKeys(kindsByKey: Map<String, KeyPlan>, keys: List<String>): Arb<List<Pair<EffectiveValue, MapValueContribution>>> =
    if (keys.isEmpty()) {
        Arb.constant(emptyList())
    } else {
        Arb.bind(
            keys.map { k ->
                val plan = kindsByKey.getValue(k)
                contributionArbForKind(plan.kind, plan.leafKinds, plan.nestedMapKinds, depth = 0).map { c -> strValue(k) to c }
            },
        ) { it }
    }

private fun arbMapEntriesFrom(kindsByKey: Map<String, KeyPlan>, pool: List<String>, countRange: IntRange): Arb<List<Pair<EffectiveValue, MapValueContribution>>> =
    arbKeySubsetFrom(pool, countRange).flatMap { keys -> arbEntriesForKeys(kindsByKey, keys) }

/** A [MapDescriptor] of the shape of [arbMapDescriptor], with the kinds of [kindsByKey]. */
private fun arbMapDescriptorForPlan(kindsByKey: Map<String, KeyPlan>): Arb<MapDescriptor> =
    Arb.bind(arbSeedOpOrNull, arbKeySubset(0..3)) { seed, keys -> seed to keys }.flatMap { (seed, seedKeys) ->
        // A descriptor with no seed op has no seed entries (see `MapDescriptor`), and its `put` can then take any key.
        val effectiveSeedKeys = if (seed == null) emptyList() else seedKeys
        val putPool = MAP_KEY_ALPHABET - effectiveSeedKeys.toSet()
        Arb.bind(
            arbEntriesForKeys(kindsByKey, effectiveSeedKeys),
            arbMapEntriesFrom(kindsByKey, putPool, 0..3),
            arbKeySubset(0..2),
            arbIsConfigDescriptor,
        ) { seedEntries, put, removeKeys, isConfig ->
            MapDescriptor(
                seed = seed,
                seedEntries = seedEntries,
                put = put,
                removeKeys = removeKeys.map(::strValue),
                isConfigDescriptor = isConfig,
            )
        }
    }

/**
 * A [MapDescriptor] over [MAP_KEY_ALPHABET], with kinds of its keys that [arbKindsByKey] draws for this descriptor and
 * no other ([KeyPlan]). It has a seed op in about two of five draws, with zero to three seed entries. It has zero to
 * three entries of `put`, and zero to two keys of `remove`.
 *
 * A key is in the seed or in the `put` of the descriptor, not both, so that a valid op record can give the descriptor.
 * An op record with a key in both is an error (`docs/specs/composable-defaults-spec.md` §12.9).
 */
fun arbMapDescriptor(): Arb<MapDescriptor> = arbKindsByKey.flatMap { arbMapDescriptorForPlan(it) }

/**
 * A list of [countRange] descriptors of the shape of [arbMapDescriptor], lowest priority first, the order of
 * [foldMap]. The descriptors of the list share the kinds of each key. The mentions of a key are then of one case, which
 * follows the declared value type of the map ([MapValueContribution]).
 */
fun arbMapDescriptors(countRange: IntRange = 0..6): Arb<List<MapDescriptor>> =
    arbKindsByKey.flatMap { kindsByKey -> Arb.list(arbMapDescriptorForPlan(kindsByKey), countRange) }
// endregion
