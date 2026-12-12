package xdl.eval

// An oracle for the fold of `ContainerFold.kt`: the list fold of `docs/specs/composable-defaults-spec.md` §5.1 and the
// map fold of §6.1. Its maintainers write it from the spec and not from the fold, for clarity over speed. The exception
// is the merge of the entry orders of a map, whose acceptance of edges, cycle and linearization mirror the fold's.
// `ContainerFoldPropertySpec` compares the two on generated inputs. The level of a descriptor is its index, as in the
// fold.

// region List fold
/**
 * The oracle of [foldList]: the list fold of `docs/specs/composable-defaults-spec.md` §5.1, step by step. It reads
 * [reaches] as §12.7 and §12.13 state.
 */
fun referenceFoldList(descriptors: List<ListDescriptor>, reaches: Reaches = indexOrderReaches): ListFoldResult {
    if (descriptors.isEmpty()) return ListFoldResult.EMPTY

    // 1. Window
    val resetLevels = descriptors.indices.filter { descriptors[it].seed == SeedOp.RESET }
    val restrictLevels = descriptors.indices.filter { descriptors[it].seed == SeedOp.RESTRICT }

    // A restrict collision before a window inversion (`docs/specs/composable-defaults-spec.md` §12.8).
    val collision = restrictLevels.any { hi ->
        restrictLevels.any { lo -> reaches(hi, lo) && !writtenListEquals(descriptors[hi].seedElements, descriptors[lo].seedElements) }
    }
    if (collision) return ListFoldResult.RESTRICT_COLLISION

    if (resetLevels.any { rr -> restrictLevels.any { tt -> reaches(rr, tt) } }) return ListFoldResult.POISONED

    val flooredLevels = descriptors.indices.filter { i -> resetLevels.any { rr -> reaches(rr, i) } }
    val clippedLevels = descriptors.indices.filter { i -> restrictLevels.any { tt -> reaches(i, tt) } }
    val window = descriptors.indices.filter { it !in flooredLevels && it !in clippedLevels }

    // 2. Seed
    val seedSetterIdx = window.lastOrNull { descriptors[it].seed != null }
    val seedElements = seedSetterIdx?.let { descriptors[it].seedElements } ?: emptyList()

    // 3. Prepends / appends
    val prepend = mutableListOf<ListElement>()
    for (level in window.reversed()) {
        for (v in descriptors[level].prepend) prepend.add(ListElement(v, level, ListFoldOp.PREPEND))
    }
    val seed = seedElements.map { v -> ListElement(v, seedSetterIdx ?: -1, ListFoldOp.SEED) }
    val append = mutableListOf<ListElement>()
    for (level in window) {
        for (v in descriptors[level].append) append.add(ListElement(v, level, ListFoldOp.APPEND))
    }

    // 4. Assemble
    var elements: List<ListElement> = prepend + seed + append

    // 5. Removes
    val removedSidecar = mutableListOf<RemovedListElement>()
    val noopRemoves = mutableListOf<NoopRemove>()
    for (level in window) {
        val desc = descriptors[level]
        for (target in desc.remove) {
            val matchedIdx = elements.withIndex()
                .filter { (_, el) -> reaches(level, el.originIndex) && writtenValueEquals(el.value, target) }
                .map { it.index }
            if (matchedIdx.isEmpty()) {
                if (!desc.isConfigDescriptor) noopRemoves.add(NoopRemove(removerIndex = level, target = target))
            } else {
                for (idx in matchedIdx) {
                    val el = elements[idx]
                    removedSidecar.add(RemovedListElement(el.value, addedByIndex = el.originIndex, removedByIndex = level))
                }
                val matchedSet = matchedIdx.toSet()
                elements = elements.filterIndexed { idx, _ -> idx !in matchedSet }
            }
        }
    }

    return ListFoldResult(
        poisoned = false, elements = elements, removed = removedSidecar, noopRemoves = noopRemoves,
        window = referenceWindow(descriptors.indices, resetLevels, restrictLevels, flooredLevels, clippedLevels, reaches),
    )
}

/**
 * Whether two list payloads are equal by written V-EQ, element by element (`docs/specs/composable-defaults-spec.md`
 * §5.2).
 */
private fun writtenListEquals(a: List<EffectiveValue>, b: List<EffectiveValue>): Boolean =
    a.size == b.size && a.zip(b).all { (x, y) -> writtenValueEquals(x, y) }
// endregion

// region Map fold and the shared window
/** The contribution of the level [originIndex] at a map key. [fromSeed] is as in [ScalarMention]. */
private data class RefMention(val contribution: MapValueContribution, val originIndex: Int, val fromSeed: Boolean)

/**
 * The oracle of [foldMap]: the map fold of `docs/specs/composable-defaults-spec.md` §6.1. It reads [reaches] as
 * [referenceFoldList] does, and through [projectReaches] for a nested value. The entries are in the order of [foldMap].
 */
fun referenceFoldMap(descriptors: List<MapDescriptor>, reaches: Reaches = indexOrderReaches): MapFoldResult {
    if (descriptors.isEmpty()) return MapFoldResult.EMPTY

    // 1. Window, as in `referenceFoldList`
    val resetLevels = descriptors.indices.filter { descriptors[it].seed == SeedOp.RESET }
    val restrictLevels = descriptors.indices.filter { descriptors[it].seed == SeedOp.RESTRICT }

    // A restrict collision before a window inversion, as in `referenceFoldList`.
    val collision = restrictLevels.any { hi ->
        restrictLevels.any { lo -> reaches(hi, lo) && !mapPayloadEquals(descriptors[hi].seedEntries, descriptors[lo].seedEntries) }
    }
    if (collision) return MapFoldResult.RESTRICT_COLLISION

    if (resetLevels.any { rr -> restrictLevels.any { tt -> reaches(rr, tt) } }) return MapFoldResult.POISONED

    val flooredLevels = descriptors.indices.filter { i -> resetLevels.any { rr -> reaches(rr, i) } }
    val clippedLevels = descriptors.indices.filter { i -> restrictLevels.any { tt -> reaches(i, tt) } }
    val window = descriptors.indices.filter { it !in flooredLevels && it !in clippedLevels }

    // 2. Seed
    val seedSetterIdx = window.lastOrNull { descriptors[it].seed != null }

    // 3. Entries
    val mentionsByKey = LinkedHashMap<Any, MutableList<RefMention>>()
    val keyValueByKeyId = HashMap<Any, EffectiveValue>()

    fun record(key: EffectiveValue, contribution: MapValueContribution, level: Int, fromSeed: Boolean) {
        val id = valueKey(key)
        keyValueByKeyId.putIfAbsent(id, key)
        mentionsByKey.getOrPut(id) { mutableListOf() }.add(RefMention(contribution, level, fromSeed))
    }

    for (level in window) {
        val desc = descriptors[level]
        if (level == seedSetterIdx) {
            for ((k, v) in desc.seedEntries) record(k, v, level, fromSeed = true)
        }
        for ((k, v) in desc.put) record(k, v, level, fromSeed = false)
    }

    // 5. Entry order, its insertion order, before the removes
    val firstMentionOrder = mentionsByKey.keys.toList()

    // 4. Removes
    val removedSidecar = mutableListOf<RemovedMapEntry>()
    val noopRemoves = mutableListOf<NoopRemove>()
    for (level in window) {
        val desc = descriptors[level]
        for (target in desc.removeKeys) {
            val id = valueKey(target)
            val mentions = mentionsByKey[id]
            val matches = mentions?.filter { reaches(level, it.originIndex) } ?: emptyList()
            if (matches.isEmpty()) {
                if (!desc.isConfigDescriptor) noopRemoves.add(NoopRemove(removerIndex = level, target = target))
            } else {
                for (m in matches) {
                    removedSidecar.add(RemovedMapEntry(keyValueByKeyId.getValue(id), addedByIndex = m.originIndex, removedByIndex = level))
                }
                mentions!!.removeAll(matches)
            }
        }
    }

    // 5. Entry order, after the removes
    val survivingIds = firstMentionOrder.filter { !mentionsByKey[it].isNullOrEmpty() }
    val survivingSet = survivingIds.toSet()

    // A key of a `sort` absent from `keyValueByKeyId` is a no-op (see `NoopSort`).
    val sortSequences = mutableListOf<Pair<Int, List<Any>>>()
    val noopSorts = mutableListOf<NoopSort>()
    for (level in window) {
        val desc = descriptors[level]
        if (desc.sortKeys.isEmpty()) continue
        val present = mutableListOf<Any>()
        for (key in desc.sortKeys) {
            val id = valueKey(key)
            when {
                id !in keyValueByKeyId -> if (!desc.isConfigDescriptor) noopSorts.add(NoopSort(level, key))
                id in survivingSet && !present.contains(id) -> present.add(id)
            }
        }
        if (present.size >= 2) sortSequences.add(level to present)
    }

    val ordering = referenceEntryOrder(descriptors, window, seedSetterIdx, mentionsByKey, survivingIds, reaches, sortSequences)
    val entries = ordering.first.mapNotNull { id ->
        val mentions = mentionsByKey[id]
        if (mentions.isNullOrEmpty()) null else MapFoldEntry(key = keyValueByKeyId.getValue(id), value = dispatchMentions(mentions, reaches))
    }
    val orderConflict = ordering.second?.let {
        MapOrderConflict(it.cycle.map { e -> MapOrderCycleEdge(e.origin, keyValueByKeyId.getValue(e.before), keyValueByKeyId.getValue(e.after)) })
    }

    return MapFoldResult(
        poisoned = false, entries = entries, removed = removedSidecar, noopRemoves = noopRemoves,
        window = referenceWindow(descriptors.indices, resetLevels, restrictLevels, flooredLevels, clippedLevels, reaches),
        orderConflict = orderConflict, noopSorts = noopSorts,
    )
}

/** An order edge of the cycle of an order conflict, with the [valueKey] of each key, as in `RawCycleEdge`. */
private class RefCycleEdge(val origin: Int, val before: Any, val after: Any)

/** The order conflict that [referenceEntryOrder] returns, as in `RawOrderConflict` of `ContainerFold.kt`. */
private class RefRawConflict(val cycle: List<RefCycleEdge>)

/**
 * The oracle of the merge of the entry orders (`docs/specs/map-ordering-spec.md` §1): the order of the surviving keys
 * [insertionOrder], and the order conflict, or null. The key sequences are those of the winning seed, of the `put`s, of
 * the other seeds of the window and of [sortSequences]. Each holds its keys that survive, in written order.
 */
private fun referenceEntryOrder(
    descriptors: List<MapDescriptor>,
    window: List<Int>,
    seedSetterIdx: Int?,
    mentionsByKey: Map<Any, MutableList<RefMention>>,
    insertionOrder: List<Any>,
    reaches: Reaches,
    sortSequences: List<Pair<Int, List<Any>>>,
): Pair<List<Any>, RefRawConflict?> {
    fun survived(level: Int, keyId: Any, fromSeed: Boolean): Boolean =
        mentionsByKey[keyId]?.any { it.originIndex == level && it.fromSeed == fromSeed } == true

    val sequences = mutableListOf<Pair<Int, List<Any>>>() // (level, surviving key ids in written order)
    for (level in window) {
        val descriptor = descriptors[level]
        if (level == seedSetterIdx) {
            val seedKeys = descriptor.seedEntries.map { valueKey(it.first) }.distinct().filter { survived(level, it, true) }
            if (seedKeys.size >= 2) sequences.add(level to seedKeys)
        }
        val putKeys = descriptor.put.map { valueKey(it.first) }.distinct().filter { survived(level, it, false) }
        if (putKeys.size >= 2) sequences.add(level to putKeys)
    }
    // The other seeds of the window give their key sequences, as in `foldMap`.
    val survivingKeySet = insertionOrder.toSet()
    val seedSequences = mutableListOf<Pair<Int, List<Any>>>()
    for (level in window) {
        if (level == seedSetterIdx || descriptors[level].seed == null) continue
        val keys = descriptors[level].seedEntries.map { valueKey(it.first) }.distinct().filter { it in survivingKeySet }
        if (keys.size >= 2) seedSequences.add(level to keys)
    }
    if (sequences.isEmpty() && seedSequences.isEmpty() && sortSequences.isEmpty()) return insertionOrder to null

    data class Edge(val from: Any, val to: Any, val level: Int, val sequence: Int)
    val edges = mutableListOf<Edge>()
    var sequenceCounter = 0
    for ((level, keys) in sequences) for (earlier in keys.indices) for (later in earlier + 1 until keys.size) {
        edges.add(Edge(keys[earlier], keys[later], level, sequenceCounter++))
    }
    for ((level, keys) in seedSequences + sortSequences) for (earlier in keys.indices) for (later in earlier + 1 until keys.size) {
        edges.add(Edge(keys[earlier], keys[later], level, sequenceCounter++))
    }
    edges.sortWith(compareByDescending<Edge> { it.level }.thenBy { it.sequence })

    val successors = HashMap<Any, LinkedHashSet<Any>>()
    val accepted = mutableListOf<Edge>()
    fun precedes(from: Any, to: Any): Boolean {
        if (from == to) return true
        val visited = HashSet<Any>()
        val stack = ArrayDeque<Any>()
        stack.addLast(from)
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            if (!visited.add(node)) continue
            if (node == to) return true
            successors[node]?.forEach { stack.addLast(it) }
        }
        return false
    }
    fun incomparable(firstOrigin: Int, secondOrigin: Int) =
        firstOrigin != secondOrigin && !reaches(firstOrigin, secondOrigin) && !reaches(secondOrigin, firstOrigin)

    // The shortest path of accepted edges, as `acceptedPath` in `resolveMapEntryOrder` finds it, so that the cycles
    // of the oracle and of the fold are equal.
    fun acceptedPath(src: Any, dst: Any): List<Edge> {
        if (src == dst) return emptyList()
        val adjacency = HashMap<Any, MutableList<Edge>>()
        for (e in accepted) adjacency.getOrPut(e.from) { ArrayList() }.add(e)
        val arrivedBy = HashMap<Any, Edge>()
        val queue = ArrayDeque<Any>().apply { addLast(src) }
        val visited = HashSet<Any>().apply { add(src) }
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node == dst) break
            for (e in adjacency[node].orEmpty()) if (visited.add(e.to)) { arrivedBy[e.to] = e; queue.addLast(e.to) }
        }
        val path = mutableListOf<Edge>()
        var cur = dst
        while (cur != src) { val e = arrivedBy[cur] ?: return emptyList(); path.add(e); cur = e.from }
        path.reverse()
        return path
    }

    var conflict: RefRawConflict? = null
    for (edge in edges) {
        if (edge.from == edge.to) continue
        val fromSuccessors = successors.getOrPut(edge.from) { LinkedHashSet() }
        if (edge.to in fromSuccessors) continue
        if (precedes(edge.to, edge.from)) {
            if (conflict == null) {
                val partner = accepted.firstOrNull { other -> incomparable(edge.level, other.level) && precedes(edge.to, other.from) && precedes(other.to, edge.from) }
                if (partner != null) {
                    val cycleEdges = buildList {
                        add(edge)
                        addAll(acceptedPath(edge.to, partner.from))
                        add(partner)
                        addAll(acceptedPath(partner.to, edge.from))
                    }
                    val startAt = cycleEdges.indices.minByOrNull { insertionOrder.indexOf(cycleEdges[it].from) } ?: 0
                    val rotated = cycleEdges.subList(startAt, cycleEdges.size) + cycleEdges.subList(0, startAt)
                    conflict = RefRawConflict(rotated.map { RefCycleEdge(it.level, it.from, it.to) })
                }
            }
            continue
        }
        fromSuccessors.add(edge.to)
        accepted.add(edge)
    }

    val inDegree = HashMap<Any, Int>()
    insertionOrder.forEach { inDegree[it] = 0 }
    successors.values.forEach { targets -> targets.forEach { target -> inDegree[target] = (inDegree[target] ?: 0) + 1 } }
    val position = HashMap<Any, Int>()
    insertionOrder.forEachIndexed { index, keyId -> position[keyId] = index }
    val ready = insertionOrder.filterTo(ArrayList()) { inDegree.getValue(it) == 0 }
    val result = ArrayList<Any>(insertionOrder.size)
    while (ready.isNotEmpty()) {
        val next = ready.minByOrNull { position.getValue(it) }!!
        ready.remove(next)
        result.add(next)
        successors[next]?.forEach { successor ->
            val remaining = inDegree.getValue(successor) - 1
            inDegree[successor] = remaining
            if (remaining == 0) ready.add(successor)
        }
    }
    return result to conflict
}

/** The [FoldWindow] of `docs/specs/composable-defaults-spec.md` §5.1 and §6.1, for both oracles. */
private fun referenceWindow(
    levels: IntRange,
    resetLevels: List<Int>,
    restrictLevels: List<Int>,
    flooredLevels: List<Int>,
    clippedLevels: List<Int>,
    reaches: Reaches,
): FoldWindow = FoldWindow(
    floorIndex = resetLevels.filter { rr -> levels.any { reaches(rr, it) } }.maxOrNull() ?: -1,
    flooredCount = flooredLevels.size,
    lockIndex = restrictLevels.filter { tt -> levels.any { reaches(it, tt) } }.minOrNull() ?: -1,
    clippedCount = clippedLevels.size,
)

/**
 * The mention of highest priority (`docs/specs/composable-defaults-spec.md` §6.1, and §7 for a union): the
 * highest [RefMention.originIndex], the first one on a tie. A tie is between the winning seed and a `put` of the same
 * level at one key, which the extraction rejects (§12.9). Only a test that builds the descriptors reaches it, and the
 * fold resolves it the same way.
 */
private fun winner(mentions: List<RefMention>): RefMention =
    mentions.reduce { acc, m -> if (m.originIndex > acc.originIndex) m else acc }

private fun dispatchMentions(mentions: List<RefMention>, reaches: Reaches): MapValueFold =
    when (mentions.first().contribution) {
        is MapValueContribution.Scalar -> dispatchScalar(mentions)
        is MapValueContribution.NestedList -> dispatchNestedList(mentions, reaches)
        is MapValueContribution.NestedMap -> dispatchNestedMap(mentions, reaches)
        is MapValueContribution.NestedRecord -> dispatchNestedRecord(mentions, reaches)
        is MapValueContribution.UnionValue -> dispatchUnion(mentions, reaches)
    }

private fun dispatchScalar(mentions: List<RefMention>): MapValueFold.ScalarValue {
    val w = winner(mentions)
    val winningValue = (w.contribution as MapValueContribution.Scalar).value
    val scalarMentions = mentions.map { m -> ScalarMention((m.contribution as MapValueContribution.Scalar).value, m.originIndex, m.fromSeed) }
    return MapValueFold.ScalarValue(winningValue, w.originIndex, scalarMentions)
}

/** The projection that `projectReaches` in `ContainerFold.kt` makes, with no gate. */
private fun projectReaches(reaches: Reaches, originIndices: List<Int>): Reaches =
    { nestedRemover, nestedOrigin -> reaches(originIndices[nestedRemover], originIndices[nestedOrigin]) }

private fun dispatchNestedList(mentions: List<RefMention>, reaches: Reaches): MapValueFold.ListValue {
    val sorted = mentions.sortedBy { it.originIndex }
    val descriptors = sorted.map { (it.contribution as MapValueContribution.NestedList).descriptor }
    val originIndices = sorted.map { it.originIndex }
    return MapValueFold.ListValue(referenceFoldList(descriptors, projectReaches(reaches, originIndices)), descriptors, originIndices)
}

private fun dispatchNestedMap(mentions: List<RefMention>, reaches: Reaches): MapValueFold.MapValue {
    val sorted = mentions.sortedBy { it.originIndex }
    val descriptors = sorted.map { (it.contribution as MapValueContribution.NestedMap).descriptor }
    val originIndices = sorted.map { it.originIndex }
    return MapValueFold.MapValue(referenceFoldMap(descriptors, projectReaches(reaches, originIndices)), descriptors, originIndices)
}

/** [leaves] with only the last leaf of each name, at the position of the first. */
private fun dedupeLastWins(leaves: List<RecordLeafContribution>): List<RecordLeafContribution> {
    val byName = LinkedHashMap<String, RecordLeafContribution>()
    for (leaf in leaves) byName[leaf.name] = leaf
    return byName.values.toList()
}

/**
 * The value of a record key, as a merge leaf by leaf. It folds each leaf from the mentions that write it, in the order
 * in which the mentions first name it.
 */
private fun dispatchNestedRecord(mentions: List<RefMention>, reaches: Reaches): MapValueFold.RecordMerge {
    data class NamedMention(val name: String, val contribution: MapValueContribution, val originIndex: Int, val fromSeed: Boolean)

    val perMention: List<List<NamedMention>> = mentions.map { m ->
        val rec = m.contribution as MapValueContribution.NestedRecord
        dedupeLastWins(rec.leaves).map { leaf -> NamedMention(leaf.name, leaf.contribution, m.originIndex, m.fromSeed) }
    }

    val leafOrder = LinkedHashSet<String>()
    perMention.forEach { ms -> ms.forEach { leafOrder.add(it.name) } }

    val leaves = leafOrder.map { name ->
        val leafMentions = perMention.flatMap { ms -> ms.filter { it.name == name } }
            .map { nm -> RefMention(nm.contribution, nm.originIndex, nm.fromSeed) }
        // This function does not project `reaches`, since the mentions of a leaf keep the levels of `mentions`.
        name to dispatchMentions(leafMentions, reaches)
    }

    val w = winner(mentions)
    val type = (w.contribution as MapValueContribution.NestedRecord).type
    return MapValueFold.RecordMerge(type, leaves, w.originIndex)
}

/**
 * The value of a union key (`docs/specs/composable-defaults-spec.md` §7). It folds the inner contributions on the
 * branch of the [winner] as a value of that branch. [MapValueFold] has no case for a union.
 */
private fun dispatchUnion(mentions: List<RefMention>, reaches: Reaches): MapValueFold {
    val w = winner(mentions)
    val branch = (w.contribution as MapValueContribution.UnionValue).branch
    val sameBranch = mentions.filter { (it.contribution as MapValueContribution.UnionValue).branch == branch }
    val innerMentions = sameBranch.map { m -> RefMention((m.contribution as MapValueContribution.UnionValue).inner, m.originIndex, m.fromSeed) }
    return dispatchMentions(innerMentions, reaches)
}
// endregion

// region Structural payload equality
/**
 * Whether two map payloads are equal, as the seal window of the map fold compares two `restrict` payloads
 * (`docs/specs/composable-defaults-spec.md` §6.1). The keys compare by full V-EQ in any order, and their values by
 * [mvcEquals].
 */
private fun mapPayloadEquals(
    a: List<Pair<EffectiveValue, MapValueContribution>>,
    b: List<Pair<EffectiveValue, MapValueContribution>>,
): Boolean {
    val am = a.associate { valueKey(it.first) to it.second }
    val bm = b.associate { valueKey(it.first) to it.second }
    if (am.keys != bm.keys) return false
    return am.keys.all { k -> mvcEquals(am.getValue(k), bm.getValue(k)) }
}

/**
 * Whether two map values are equal, each kind of value by the reading of V-EQ that
 * `docs/specs/composable-defaults-spec.md` §5.2 gives it.
 * The readings apply to the ops of a nested descriptor and to the leaves of a record. This is the reading of the
 * oracle, since §5.2 does not define the equality of such a compound value, which it states as open.
 *
 * Production's `mapEntriesEqual` (`DescriptorEquality.kt`) reads it differently in three places. It compares the
 * `removeKeys` of a nested descriptor in order and with their count. It does not compare the `type` of a record. It
 * compares the sizes of two payloads first, which counts a repeated key.
 */
private fun mvcEquals(a: MapValueContribution, b: MapValueContribution): Boolean = when {
    a is MapValueContribution.Scalar && b is MapValueContribution.Scalar -> valueEquals(a.value, b.value)
    a is MapValueContribution.NestedList && b is MapValueContribution.NestedList -> listDescriptorEquals(a.descriptor, b.descriptor)
    a is MapValueContribution.NestedMap && b is MapValueContribution.NestedMap -> mapDescriptorEquals(a.descriptor, b.descriptor)
    a is MapValueContribution.NestedRecord && b is MapValueContribution.NestedRecord ->
        a.type == b.type && recordLeavesEqual(a.leaves, b.leaves)
    a is MapValueContribution.UnionValue && b is MapValueContribution.UnionValue ->
        a.branch == b.branch && mvcEquals(a.inner, b.inner)
    else -> false
}

private fun listDescriptorEquals(a: ListDescriptor, b: ListDescriptor): Boolean =
    a.seed == b.seed &&
        writtenListEquals(a.seedElements, b.seedElements) &&
        writtenListEquals(a.prepend, b.prepend) &&
        writtenListEquals(a.append, b.append) &&
        writtenListEquals(a.remove, b.remove)

private fun mapDescriptorEquals(a: MapDescriptor, b: MapDescriptor): Boolean =
    a.seed == b.seed &&
        mapPayloadEquals(a.seedEntries, b.seedEntries) &&
        mapPayloadEquals(a.put, b.put) &&
        a.removeKeys.map(::valueKey).toSet() == b.removeKeys.map(::valueKey).toSet()

private fun recordLeavesEqual(a: List<RecordLeafContribution>, b: List<RecordLeafContribution>): Boolean {
    val am = dedupeLastWinsMap(a)
    val bm = dedupeLastWinsMap(b)
    if (am.keys != bm.keys) return false
    return am.keys.all { k -> mvcEquals(am.getValue(k), bm.getValue(k)) }
}

private fun dedupeLastWinsMap(leaves: List<RecordLeafContribution>): Map<String, MapValueContribution> {
    val m = LinkedHashMap<String, MapValueContribution>()
    for (leaf in leaves) m[leaf.name] = leaf.contribution
    return m
}
// endregion
