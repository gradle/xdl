package xdl.eval

// The comparisons of descriptors and of their payloads that the composition algebra reads for agreement
// (`docs/specs/composable-defaults-spec.md` §5.4 and §6.4). The composition reads them for its dedup and its conflicts.
// The fold reads `sameElements` and `mapEntriesEqual` for the collision of a `restrict` of config with a `restrict` of
// a rule. Config's descriptor is in no composed cell. They are in this module so that the composition and the
// fold compare by one definition.
//
// They compare payloads with `writtenValueEquals` and `valueEquals`, never with `equals`. A descriptor carries source
// ranges, and two payloads written at different offsets are equal (§5.2).

/**
 * Whether the list payloads [a] and [b] are equal by written V-EQ, element by element
 * (`docs/specs/composable-defaults-spec.md` §5.2). It is the comparison of list payloads in the composition and in
 * the fold, for a nested list too. The remove of an element compares with [writtenValueEquals] directly.
 *
 * It also compares the `removeKeys` of two map descriptors. The written reading changes nothing there, since a map key
 * is an [EffectivePrimitive].
 */
fun sameElements(a: List<EffectiveValue>, b: List<EffectiveValue>): Boolean =
    a.size == b.size && a.indices.all { writtenValueEquals(a[it], b[it]) }

/**
 * Whether two list descriptors are equal, op by op. It is the test of the dedup, which keeps one instance of equal
 * descriptors (`docs/specs/composable-defaults-spec.md` §5.4).
 */
fun sameFullDescriptor(a: ListDescriptor, b: ListDescriptor): Boolean =
    a.seed == b.seed && sameElements(a.seedElements, b.seedElements) &&
        sameElements(a.prepend, b.prepend) && sameElements(a.append, b.append) && sameElements(a.remove, b.remove)

/**
 * Whether two map descriptors are equal, op by op. The map payloads compare by [mapEntriesEqual], and the order of
 * their keys by [sameEntryOrder]. It is the test of the dedup (`docs/specs/composable-defaults-spec.md` §6.4).
 *
 * Deliberate: the test is equality, and not the absence of conflict. With the absence of conflict, the dedup would
 * drop one of two incomparable descriptors whose compound values are disjoint, with its leaves.
 */
fun sameFullDescriptor(a: MapDescriptor, b: MapDescriptor): Boolean =
    a.seed == b.seed && mapEntriesEqual(a.seedEntries, b.seedEntries) &&
        mapEntriesEqual(a.put, b.put) && sameElements(a.removeKeys, b.removeKeys) &&
        sameEntryOrder(a, b)

/**
 * Whether [a] and [b] write the keys of the seed, of the `put`s and of the `sort` in the same order, position by
 * position. [mapEntriesEqual] matches the keys of a payload as a set, since value equality ignores the entry order
 * (`docs/specs/composable-defaults-spec.md` §0).
 *
 * Deliberate: two descriptors equal in value whose key sequences contradict stay two descriptors, and the dedup does
 * not reduce them to one. The fold then has both sequences, and reports their order conflict ([MapOrderConflict],
 * `docs/specs/map-ordering-spec.md` §3).
 */
private fun sameEntryOrder(a: MapDescriptor, b: MapDescriptor): Boolean =
    sameKeySequence(a.seedEntries, b.seedEntries) && sameKeySequence(a.put, b.put) &&
        sameElements(a.sortKeys, b.sortKeys)

private fun sameKeySequence(
    a: List<Pair<EffectiveValue, MapValueContribution>>,
    b: List<Pair<EffectiveValue, MapValueContribution>>,
): Boolean = a.size == b.size && a.indices.all { valueKey(a[it].first) == valueKey(b[it].first) }

/**
 * Whether [a] and [b] have the same size and the same keys, by [valueKey], and [valuesMatch] matches the values of
 * each key. [mapEntriesEqual] reads it with equality. A caller may pass another match, such as the absence of
 * conflict.
 */
fun mapEntriesMatch(
    a: List<Pair<EffectiveValue, MapValueContribution>>,
    b: List<Pair<EffectiveValue, MapValueContribution>>,
    valuesMatch: (MapValueContribution, MapValueContribution) -> Boolean,
): Boolean {
    if (a.size != b.size) return false
    val byKeyA = a.associateBy { valueKey(it.first) }
    val byKeyB = b.associateBy { valueKey(it.first) }
    if (byKeyA.keys != byKeyB.keys) return false
    return byKeyA.all { (k, va) -> valuesMatch(va.second, byKeyB.getValue(k).second) }
}

/**
 * Whether the map payloads [a] and [b] are equal. Agreement reads equality, and not the absence of conflict, for the
 * reason that the map [sameFullDescriptor] gives.
 */
fun mapEntriesEqual(
    a: List<Pair<EffectiveValue, MapValueContribution>>,
    b: List<Pair<EffectiveValue, MapValueContribution>>,
): Boolean = mapEntriesMatch(a, b, ::mapValueEquals)

/**
 * Whether the map values [a] and [b] are equal. A union compares by its branch and its contribution
 * (`docs/specs/composable-defaults-spec.md` §7).
 *
 * A map compares no two contributions of different cases, since its value type is fixed. §5.2 leaves open which
 * equality of a compound value applies.
 */
fun mapValueEquals(a: MapValueContribution, b: MapValueContribution): Boolean = when {
    a is MapValueContribution.Scalar && b is MapValueContribution.Scalar -> valueEquals(a.value, b.value)
    a is MapValueContribution.UnionValue && b is MapValueContribution.UnionValue ->
        a.branch == b.branch && mapValueEquals(a.inner, b.inner)
    a is MapValueContribution.NestedList && b is MapValueContribution.NestedList -> sameFullDescriptor(a.descriptor, b.descriptor)
    a is MapValueContribution.NestedMap && b is MapValueContribution.NestedMap -> sameFullDescriptor(a.descriptor, b.descriptor)
    a is MapValueContribution.NestedRecord && b is MapValueContribution.NestedRecord -> {
        val aByName = a.leaves.associate { it.name to it.contribution }
        val bByName = b.leaves.associate { it.name to it.contribution }
        aByName.keys == bByName.keys && aByName.all { (name, va) -> mapValueEquals(va, bByName.getValue(name)) }
    }
    else -> false
}

/**
 * Whether [d] is a lone seed: a `seed` and no other op, as a bare `[ … ]` literal or `{ seed [ … ] }` gives. A cell
 * whose only descriptor is a lone seed is a plain [EffectiveList] or [EffectiveMap]
 * (`docs/specs/composable-defaults-spec.md` §8). It is public so that another module shows a conflicting contribution
 * as a value literal only when it is a lone seed.
 *
 * Deliberate: a lone `reset` or `restrict` is not a lone seed (§12.15).
 */
fun isLoneSeed(d: ListDescriptor): Boolean =
    d.seed == SeedOp.SEED && d.prepend.isEmpty() && d.append.isEmpty() && d.remove.isEmpty()

/**
 * The same as the list [isLoneSeed], for a map descriptor.
 *
 * TODO: Return false for a descriptor with a `sort`, as for one with a `put` or a `remove`. Today a `seed` with a
 * `sort` and no other op is a lone seed. When `m` is written in no rule, a configuration `m { seed [...] sort [...] }`
 * projects as a plain [EffectiveMap] with the configuration's provenance, not as a composition
 * (`docs/specs/composable-defaults-spec.md` §8).
 */
fun isLoneSeed(d: MapDescriptor): Boolean =
    d.seed == SeedOp.SEED && d.put.isEmpty() && d.removeKeys.isEmpty()

/**
 * The precomputed form of a [MapDescriptor], which [imagesEqual] compares as [sameFullDescriptor] compares the
 * descriptor. A caller builds one for each descriptor, so that a pairwise dedup builds no map for each pair. It is
 * beside [sameFullDescriptor], so that a reader can check the two comparisons against each other.
 */
class MapImage(
    val seed: SeedOp?,
    val seedSize: Int,
    val seedImage: Map<Any, MapValueContribution>,
    val putSize: Int,
    val putImage: Map<Any, MapValueContribution>,
    val removeKeyVKs: List<Any>,
    val seedKeyVKs: List<Any>,
    val putKeyVKs: List<Any>,
    val sortKeyVKs: List<Any>,
)

fun mapImageFor(d: MapDescriptor): MapImage = MapImage(
    d.seed, d.seedEntries.size, imageEntries(d.seedEntries), d.put.size, imageEntries(d.put),
    d.removeKeys.map { valueKey(it) },
    d.seedEntries.map { valueKey(it.first) }, d.put.map { valueKey(it.first) }, d.sortKeys.map { valueKey(it) },
)

private fun imageEntries(entries: List<Pair<EffectiveValue, MapValueContribution>>): Map<Any, MapValueContribution> {
    val image = LinkedHashMap<Any, MapValueContribution>(entries.size)
    for ((k, v) in entries) image[valueKey(k)] = v
    return image
}

/**
 * Whether the descriptors of [a] and [b] are equal by [sameFullDescriptor]. The sizes are those of the lists, as in
 * [mapEntriesMatch], and the `removeKeys` compare in order, as in [sameElements]. The key sequences of the seed, the
 * `put`s and the `sort` compare as in [sameEntryOrder].
 */
fun imagesEqual(a: MapImage, b: MapImage): Boolean =
    a.seed == b.seed && a.seedSize == b.seedSize && imageValuesEqual(a.seedImage, b.seedImage) &&
        a.putSize == b.putSize && imageValuesEqual(a.putImage, b.putImage) && a.removeKeyVKs == b.removeKeyVKs &&
        a.seedKeyVKs == b.seedKeyVKs && a.putKeyVKs == b.putKeyVKs && a.sortKeyVKs == b.sortKeyVKs

private fun imageValuesEqual(a: Map<Any, MapValueContribution>, b: Map<Any, MapValueContribution>): Boolean =
    a.size == b.size && a.all { (k, va) -> b[k]?.let { mapValueEquals(va, it) } == true }
