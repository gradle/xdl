package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.flatMap
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlin.random.Random

/**
 * Properties of [foldList] and [foldMap] (`docs/specs/composable-defaults-spec.md` §5.1 and §6.1). The fold and the
 * oracle of `ReferenceContainerFold.kt`, [referenceFoldList] and [referenceFoldMap], fold each generated input, and
 * their results must be equal. Structural laws, which the tests compute only from the input, check what the two could
 * misread alike.
 */
class ContainerFoldPropertySpec : FunSpec({

    context("pinned examples") {
        // The worked examples of `docs/specs/composable-defaults-spec.md` §5.3 and §6.5, and the tie of §12.9.

        test("§5.3 worked example folds exactly as specified") {
            val pluginA = ListDescriptor(prepend = listOf(str("1"), str("2")), append = listOf(str("max")))
            val pluginB = ListDescriptor(remove = listOf(str("max"), str("one")), isConfigDescriptor = false)
            val settings = ListDescriptor(prepend = listOf(str("one")), append = listOf(str("3")))
            val config = ListDescriptor(
                remove = listOf(str("1")),
                prepend = listOf(str("zero")),
                append = listOf(str("four")),
                isConfigDescriptor = true,
            )
            val descriptors = listOf(pluginA, pluginB, settings, config)

            val expectedValues = listOf("zero", "one", "2", "3", "four")
            val expectedRemoved = listOf(
                RemovedListElement(str("max"), addedByIndex = 0, removedByIndex = 1),
                RemovedListElement(str("1"), addedByIndex = 0, removedByIndex = 3),
            )
            val expectedNoop = listOf(NoopRemove(removerIndex = 1, target = str("one")))

            val result = foldList(descriptors)
            result.poisoned shouldBe false
            result.elements.map { strOf(it.value) } shouldBe expectedValues
            result.removed shouldBe expectedRemoved
            result.noopRemoves shouldBe expectedNoop

            val reference = referenceFoldList(descriptors)
            reference.poisoned shouldBe false
            reference.elements.map { strOf(it.value) } shouldBe expectedValues
            reference.removed shouldBe expectedRemoved
            reference.noopRemoves shouldBe expectedNoop
        }

        test("§6.5 recursive example (deps: [String: [String]]) folds exactly as specified") {
            fun listContribution(descriptor: ListDescriptor) = MapValueContribution.NestedList(descriptor)

            val core = MapDescriptor(
                put = listOf(str("groovy") to listContribution(ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(str("core"))))),
            )
            val conv = MapDescriptor(
                put = listOf(
                    str("groovy") to listContribution(ListDescriptor(append = listOf(str("conv")))),
                    str("kotlin") to listContribution(ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(str("k")))),
                ),
            )
            val config = MapDescriptor(
                put = listOf(str("groovy") to listContribution(ListDescriptor(append = listOf(str("cfg"))))),
                isConfigDescriptor = true,
            )
            val descriptors = listOf(core, conv, config)

            fun assertResult(result: MapFoldResult) {
                result.poisoned shouldBe false
                result.entries.map { strOf(it.key) } shouldBe listOf("groovy", "kotlin")
                val groovy = result.entries.first { strOf(it.key) == "groovy" }.value as MapValueFold.ListValue
                groovy.fold.elements.map { strOf(it.value) } shouldBe listOf("core", "conv", "cfg")
                val kotlin = result.entries.first { strOf(it.key) == "kotlin" }.value as MapValueFold.ListValue
                kotlin.fold.elements.map { strOf(it.value) } shouldBe listOf("k")
            }

            assertResult(foldMap(descriptors))
            assertResult(referenceFoldMap(descriptors))
        }

        test(
            "§12.9: a same-descriptor seed+put mentioning one key is unreachable from valid config/rule " +
                "input (a located C-error upstream), but the pure fold stays TOTAL — seed wins the tie " +
                "(first-occurrence under maxByOrNull, since both mentions share one originIndex and the " +
                "seed's mention is recorded before the put's at that level)",
        ) {
            val ds = listOf(
                MapDescriptor(
                    seed = SeedOp.SEED,
                    seedEntries = listOf(str("k") to MapValueContribution.Scalar(str("seed-value"))),
                    put = listOf(str("k") to MapValueContribution.Scalar(str("put-value"))),
                ),
            )

            val result = foldMap(ds)
            val reference = referenceFoldMap(ds)

            result shouldBe reference
            result.poisoned shouldBe false
            val entry = result.entries.single()
            strOf(entry.key) shouldBe "k"
            strOf((entry.value as MapValueFold.ScalarValue).value) shouldBe "seed-value"
        }
    }

    context("map entry order") {
        // The entry order of `docs/specs/map-ordering-spec.md` §1 and §2. Unless a test passes a `Reaches`, every pair
        // of descriptors is comparable by index.
        fun scalar(value: String) = MapValueContribution.Scalar(str(value))

        test("map-ordering §1: a higher-priority put sequence reorders a lower one (higher wins)") {
            val low = MapDescriptor(put = listOf(str("a") to scalar("1"), str("b") to scalar("2")))
            val high = MapDescriptor(put = listOf(str("b") to scalar("2"), str("a") to scalar("1")))
            val ds = listOf(low, high)
            foldMap(ds).entries.map { strOf(it.key) } shouldBe listOf("b", "a")
            foldMap(ds) shouldBe referenceFoldMap(ds)
        }

        test("map-ordering §2 Case C: cross-layer conflict with unrelated keys resolves to c, a, b, d") {
            // The input of the cross-layer conflict with unrelated keys of `docs/specs/map-ordering-spec.md` §2, with
            // `high` in the place of `config`.
            val low = MapDescriptor(put = listOf(str("a") to scalar("1"), str("b") to scalar("2"), str("c") to scalar("3")))
            val high = MapDescriptor(put = listOf(str("c") to scalar("30"), str("a") to scalar("10"), str("d") to scalar("40")))
            val ds = listOf(low, high)
            foldMap(ds).entries.map { strOf(it.key) } shouldBe listOf("c", "a", "b", "d")
            foldMap(ds) shouldBe referenceFoldMap(ds)
        }

        test("map-ordering §1: incomparable contributors with contradicting order set an orderConflict") {
            val pluginA = MapDescriptor(put = listOf(str("a") to scalar("1"), str("b") to scalar("2")))
            val pluginB = MapDescriptor(put = listOf(str("b") to scalar("2"), str("a") to scalar("1")))
            val ds = listOf(pluginA, pluginB)
            val incomparable: Reaches = { _, _ -> false }
            val result = foldMap(ds, incomparable)
            (result.orderConflict != null) shouldBe true
            // The entries are in a fallback order (see `MapFoldResult.orderConflict`).
            result.entries.map { strOf(it.key) }.toSet() shouldBe setOf("a", "b")
            foldMap(ds, incomparable) shouldBe referenceFoldMap(ds, incomparable)
        }

        test("map-ordering §1: a higher-priority sort reorders a lower seed (ordering-only)") {
            val low = MapDescriptor(seed = SeedOp.SEED, seedEntries = listOf(str("a") to scalar("1"), str("b") to scalar("2")))
            val high = MapDescriptor(sortKeys = listOf(str("b"), str("a")))
            val ds = listOf(low, high)
            foldMap(ds).entries.map { strOf(it.key) } shouldBe listOf("b", "a")
            foldMap(ds) shouldBe referenceFoldMap(ds)
        }

        test("map-ordering §1: a sort naming a never-put key is a no-op") {
            val seed = MapDescriptor(seed = SeedOp.SEED, seedEntries = listOf(str("a") to scalar("1"), str("b") to scalar("2")))
            val sorter = MapDescriptor(sortKeys = listOf(str("z")))
            val ds = listOf(seed, sorter)
            val result = foldMap(ds)
            result.noopSorts.map { strOf(it.key) } shouldBe listOf("z")
            result.entries.map { strOf(it.key) } shouldBe listOf("a", "b")
            result shouldBe referenceFoldMap(ds)
        }

        test("map-ordering §1: comparable contributors resolve by higher-wins with no orderConflict") {
            val low = MapDescriptor(put = listOf(str("a") to scalar("1"), str("b") to scalar("2")))
            val high = MapDescriptor(put = listOf(str("b") to scalar("2"), str("a") to scalar("1")))
            val ds = listOf(low, high)
            foldMap(ds).orderConflict shouldBe null
            foldMap(ds).entries.map { strOf(it.key) } shouldBe listOf("b", "a")
        }

        test("map-ordering §1: a struck intermediate key leaves the transitive edge (all-pairs)") {
            // TODO: Add a contribution below `low` that orders c before a, so that the test fails when the fold loses
            // the edge `a<c`. Today the order is a, c with or without the edge, and the test passes without it.
            val low = MapDescriptor(put = listOf(str("a") to scalar("1"), str("b") to scalar("2"), str("c") to scalar("3")))
            val high = MapDescriptor(removeKeys = listOf(str("b")))
            val ds = listOf(low, high)
            foldMap(ds).entries.map { strOf(it.key) } shouldBe listOf("a", "c")
            foldMap(ds) shouldBe referenceFoldMap(ds)
        }
    }

    context("XC8-vs-XC9 diagnostic precedence") {
        // Inputs that meet the conditions of both a restrict collision and a window inversion; see
        // `docs/specs/composable-defaults-spec.md` §12.8.

        test(
            "§12.8: a reset strictly above the lowest restrict, with a second restrict also strictly " +
                "above it and disagreeing in payload, reports XC8 (restrictCollision) — the more " +
                "specific diagnosis wins over the generic window inversion",
        ) {
            val ds = listOf(
                ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(str("x"))),
                ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(str("y"))),
                ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(str("z"))),
            )

            val result = foldList(ds)
            val reference = referenceFoldList(ds)

            result shouldBe reference
            result.poisoned shouldBe true
            result.restrictCollision shouldBe true
        }

        test(
            "§12.8 (§6.1 map recursion): the same XC8-vs-XC9 disagreement recurs one level down, " +
                "through a map key's nested [T] value-cell — foldMap/referenceFoldMap dispatch that " +
                "cell's own ListDescriptor sequence to foldList/referenceFoldList UNCHANGED (§6.1 step " +
                "3: \"[T] → §5\"), so the identical both-conditions-hold input resolves to XC8 there too.",
        ) {
            val k = str("k")
            val ds = listOf(
                MapDescriptor(put = listOf(k to MapValueContribution.NestedList(ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(str("a")))))),
                MapDescriptor(put = listOf(k to MapValueContribution.NestedList(ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(str("z")))))),
                MapDescriptor(put = listOf(k to MapValueContribution.NestedList(ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(str("b")))))),
            )

            val result = foldMap(ds)
            val reference = referenceFoldMap(ds)

            result shouldBe reference
            // See `docs/specs/composable-defaults-spec.md` §6.5.
            result.poisoned shouldBe false

            val resultList = (result.entries.single().value as MapValueFold.ListValue).fold
            resultList.poisoned shouldBe true
            resultList.restrictCollision shouldBe true
        }
    }

    context("model-based: production vs. the independent reference") {
        test("foldList matches the §5.1 reference model (scalar elements)") {
            checkAll(1000, arbScalarListDescriptors) { ds ->
                foldList(ds) shouldBe referenceFoldList(ds)
            }
        }

        test("foldList matches the §5.1 reference model (record elements mixed in)") {
            checkAll(1000, arbMixedListDescriptors) { ds ->
                foldList(ds) shouldBe referenceFoldList(ds)
            }
        }

        test("foldMap matches the §6.1 reference model") {
            checkAll(500, arbMapDescriptors()) { ds ->
                foldMap(ds) shouldBe referenceFoldMap(ds)
            }
        }
    }

    context("model-based, under a genuine partial-order relation") {
        // The comparisons of the context above under a random relation (`docs/specs/composable-defaults-spec.md`
        // §12.7), where the context above uses only the index order.

        test("foldList matches the reference model under a random partial-order-consistent relation (§12.7)") {
            checkAll(500, arbMixedListDescriptors) { ds ->
                val reaches = randomPartialOrderMask(ds.size, Random)
                foldList(ds, reaches) shouldBe referenceFoldList(ds, reaches)
            }
        }

        test("foldMap matches the reference model under a random partial-order-consistent relation (§12.7)") {
            checkAll(300, arbMapDescriptors()) { ds ->
                val reaches = randomPartialOrderMask(ds.size, Random)
                foldMap(ds, reaches) shouldBe referenceFoldMap(ds, reaches)
            }
        }
    }

    context("structural laws") {
        test("poison shape: a poisoned list result carries no elements/removed/noopRemoves, restrictCollision implies poisoned") {
            checkAll(1000, arbMixedListDescriptors) { ds ->
                val result = foldList(ds)
                if (result.poisoned) {
                    result.elements shouldBe emptyList()
                    result.removed shouldBe emptyList()
                    result.noopRemoves shouldBe emptyList()
                }
                if (result.restrictCollision) result.poisoned shouldBe true
            }
        }

        test("poison shape: a poisoned map result carries no entries/removed/noopRemoves, restrictCollision implies poisoned") {
            checkAll(500, arbMapDescriptors()) { ds ->
                val result = foldMap(ds)
                if (result.poisoned) {
                    result.entries shouldBe emptyList()
                    result.removed shouldBe emptyList()
                    result.noopRemoves shouldBe emptyList()
                }
                if (result.restrictCollision) result.poisoned shouldBe true
            }
        }

        test("conservation (§5.1): kept + removed values equal the windowed contribution multiset") {
            checkAll(1000, arbScalarListDescriptors) { ds ->
                val result = foldList(ds)
                if (!result.poisoned && ds.isNotEmpty()) {
                    val window = independentWindow(ds) { it.seed }
                    val windowed = mutableListOf<EffectiveValue>()
                    for (level in window.r..window.t) windowed += ds[level].prepend
                    window.seedSetter?.let { windowed += ds[it].seedElements }
                    for (level in window.r..window.t) windowed += ds[level].append

                    val kept = result.elements.map { it.value }
                    val removed = result.removed.map { it.value }
                    multiset(kept + removed) shouldBe multiset(windowed)
                }
            }
        }

        test("remove directionality (§5.1): removed elements are added strictly below and removed within the window; no config-side no-ops") {
            checkAll(1000, arbScalarListDescriptors) { ds ->
                val result = foldList(ds)
                if (!result.poisoned) {
                    val window = independentWindow(ds) { it.seed }
                    for (removed in result.removed) {
                        (removed.addedByIndex < removed.removedByIndex) shouldBe true
                        (removed.addedByIndex in window.r..window.t) shouldBe true
                        (removed.removedByIndex in window.r..window.t) shouldBe true
                    }
                    for (noop in result.noopRemoves) {
                        ds[noop.removerIndex].isConfigDescriptor shouldBe false
                    }
                }
            }
        }

        test("remove directionality (§6.1 map twin): removed mentions are added strictly below and removed within the window; no config-side no-ops") {
            checkAll(500, arbMapDescriptors()) { ds ->
                val result = foldMap(ds)
                if (!result.poisoned) {
                    val window = independentWindow(ds) { it.seed }
                    for (removed in result.removed) {
                        (removed.addedByIndex < removed.removedByIndex) shouldBe true
                        (removed.addedByIndex in window.r..window.t) shouldBe true
                        (removed.removedByIndex in window.r..window.t) shouldBe true
                    }
                    for (noop in result.noopRemoves) {
                        ds[noop.removerIndex].isConfigDescriptor shouldBe false
                    }
                }
            }
        }

        test("plane order (§5.1): elements are PREPEND* SEED* APPEND*, prepend origins non-increasing, append origins non-decreasing") {
            checkAll(1000, arbMixedListDescriptors) { ds ->
                val result = foldList(ds)
                if (!result.poisoned) {
                    val ops = result.elements.map { it.op }
                    val lastPrepend = ops.indexOfLast { it == ListFoldOp.PREPEND }
                    val firstSeed = ops.indexOfFirst { it == ListFoldOp.SEED }
                    val lastSeed = ops.indexOfLast { it == ListFoldOp.SEED }
                    val firstAppend = ops.indexOfFirst { it == ListFoldOp.APPEND }

                    if (firstSeed >= 0) (lastPrepend < firstSeed) shouldBe true
                    if (firstAppend >= 0) {
                        (lastPrepend < firstAppend) shouldBe true
                        if (firstSeed >= 0) (lastSeed < firstAppend) shouldBe true
                    }

                    val prepends = result.elements.filter { it.op == ListFoldOp.PREPEND }
                    for (i in 0 until prepends.size - 1) (prepends[i].originIndex >= prepends[i + 1].originIndex) shouldBe true

                    val seeds = result.elements.filter { it.op == ListFoldOp.SEED }
                    if (seeds.isNotEmpty()) seeds.map { it.originIndex }.toSet().size shouldBe 1

                    val appends = result.elements.filter { it.op == ListFoldOp.APPEND }
                    for (i in 0 until appends.size - 1) (appends[i].originIndex <= appends[i + 1].originIndex) shouldBe true
                }
            }
        }

        test("location insensitivity (§5.1): re-stamping every value's loc/endLoc doesn't change fold decisions") {
            checkAll(1000, arbMixedListDescriptors) { ds ->
                val a = foldList(ds)
                val b = foldList(ds.map { restampList(it, 7) })
                canonList(a) shouldBe canonList(b)
            }
        }

        test("location insensitivity (§6.1): re-stamping every value's loc/endLoc doesn't change fold decisions") {
            checkAll(500, arbMapDescriptors()) { ds ->
                val a = foldMap(ds)
                val b = foldMap(ds.map { restampMap(it, 7) })
                canonMap(a) shouldBe canonMap(b)
            }
        }

        test("duality (§5.1): mirroring prepend/append/seed per descriptor (same priority order) reverses a remove- and seal-free fold with at most one seed") {
            // Deliberate: the test does not reverse the order as well. That would reverse the priorities a second time,
            // and the mirrored fold would not be the reverse of the forward fold.
            checkAll(500, arbDualityInput) { ds ->
                fun mirror(d: ListDescriptor): ListDescriptor = ListDescriptor(
                    seed = when (d.seed) {
                        SeedOp.RESET -> SeedOp.RESTRICT
                        SeedOp.RESTRICT -> SeedOp.RESET
                        else -> d.seed
                    },
                    seedElements = d.seedElements.reversed(),
                    prepend = d.append.reversed(),
                    append = d.prepend.reversed(),
                )

                val forward = foldList(ds)
                val mirrored = foldList(ds.map(::mirror))

                mirrored.poisoned shouldBe forward.poisoned
                if (!forward.poisoned) {
                    mirrored.elements.map { writtenValueKey(it.value) } shouldBe
                        forward.elements.map { writtenValueKey(it.value) }.reversed()
                }
            }
        }

        test("determinism: folding the same list input twice yields equal results") {
            checkAll(1000, arbMixedListDescriptors) { ds ->
                foldList(ds) shouldBe foldList(ds)
            }
        }

        test("determinism: folding the same map input twice yields equal results") {
            checkAll(500, arbMapDescriptors()) { ds ->
                foldMap(ds) shouldBe foldMap(ds)
            }
        }
    }

    test(
        "foldMap honors the outer Reaches at a remove-free intermediate NestedMap level " +
            "that nests a deeper one WITH removeKeys",
    ) {
        // See `consultsReachesMap`.
        val reaches: Reaches = { r, o -> indexOrderReaches(r, o) && !(r == 1 && o == 0) }

        val n0 = MapDescriptor(put = listOf(str("x") to MapValueContribution.Scalar(str("v0"))))
        val n1 = MapDescriptor(
            put = listOf(str("x") to MapValueContribution.Scalar(str("v1"))),
            removeKeys = listOf(str("x")),
        )
        val m0 = MapDescriptor(put = listOf(str("nk1") to MapValueContribution.NestedMap(n0)))
        val m1 = MapDescriptor(put = listOf(str("nk1") to MapValueContribution.NestedMap(n1)))
        val d0 = MapDescriptor(put = listOf(str("k1") to MapValueContribution.NestedMap(m0)))
        val d1 = MapDescriptor(put = listOf(str("k1") to MapValueContribution.NestedMap(m1)))
        val ds = listOf(d0, d1)

        // The `remove` of level 1 reaches nothing.
        val ref = referenceFoldMap(ds, reaches)
        ref.entries.single { strOf(it.key) == "k1" }
            .let { (it.value as MapValueFold.MapValue).fold.entries.single { e -> strOf(e.key) == "nk1" } }
            .let { (it.value as MapValueFold.MapValue).fold }
            .let { nested ->
                nested.removed shouldBe emptyList()
                nested.noopRemoves.map { it.removerIndex } shouldBe listOf(1)
                val x = nested.entries.single { strOf(it.key) == "x" }.value as MapValueFold.ScalarValue
                x.mentions.map { it.originIndex } shouldBe listOf(0, 1)
            }

        foldMap(ds, reaches) shouldBe ref
    }
})

// region Test-local helpers
/**
 * A random relation over [size] levels inside the index order. This function drops each pair with probability 0.4,
 * which makes the two levels incomparable. The relation is not always transitive.
 */
private fun randomPartialOrderMask(size: Int, rnd: Random): Reaches {
    val below = Array(size) { BooleanArray(size) }
    for (i in 0 until size) for (j in 0 until i) below[i][j] = rnd.nextDouble() >= 0.4
    return { r, o -> r in 0 until size && o in 0 until size && o < r && below[r][o] }
}

private fun str(s: String): EffectiveValue = strValue(s)

private fun strOf(v: EffectiveValue): String = ((v as EffectivePrimitive).value as PrimitiveValue.Str).v

private fun multiset(values: List<EffectiveValue>): Map<Any, Int> = values.groupingBy { writtenValueKey(it) }.eachCount()

/** A window from [independentWindow]: the levels [r] to [t], and the highest seed-setting level in it, if any. */
private data class IndependentWindow(val r: Int, val t: Int, val seedSetter: Int?)

/**
 * The seal window of `docs/specs/composable-defaults-spec.md` §5.1 and §6.1, from the highest `reset` to the
 * lowest `restrict`. It computes the window with no code of the fold or of the oracle. The laws that read it fold
 * under the index order, the default relation.
 */
private fun <D> independentWindow(ds: List<D>, seedOf: (D) -> SeedOp?): IndependentWindow {
    val r = ds.indices.filter { seedOf(ds[it]) == SeedOp.RESET }.maxOrNull() ?: 0
    val t = ds.indices.filter { seedOf(ds[it]) == SeedOp.RESTRICT }.minOrNull() ?: ds.lastIndex
    val seedSetter = (t downTo r).firstOrNull { seedOf(ds[it]) != null }
    return IndependentWindow(r, t, seedSetter)
}
// endregion

// region Location re-stamping
private fun restampValue(value: EffectiveValue, delta: Int): EffectiveValue = when (value) {
    is EffectivePrimitive -> value.copy(loc = value.loc + delta, endLoc = value.endLoc + delta)
    is EffectiveRecord -> value.copy(
        properties = value.properties.map { p -> p.copy(value = restampValue(p.value, delta)) },
        loc = value.loc + delta,
        endLoc = value.endLoc + delta,
    )
    is EffectiveList -> value.copy(
        elements = value.elements.map { restampValue(it, delta) },
        loc = value.loc + delta,
        endLoc = value.endLoc + delta,
    )
    is EffectiveMap -> value.copy(
        entries = value.entries.map { e -> e.copy(key = restampValue(e.key, delta), value = restampValue(e.value, delta)) },
        loc = value.loc + delta,
        endLoc = value.endLoc + delta,
    )
    else -> value
}

private fun restampList(d: ListDescriptor, delta: Int): ListDescriptor = d.copy(
    seedElements = d.seedElements.map { restampValue(it, delta) },
    prepend = d.prepend.map { restampValue(it, delta) },
    append = d.append.map { restampValue(it, delta) },
    remove = d.remove.map { restampValue(it, delta) },
)

private fun restampContribution(c: MapValueContribution, delta: Int): MapValueContribution = when (c) {
    is MapValueContribution.Scalar -> c.copy(value = restampValue(c.value, delta))
    is MapValueContribution.NestedList -> c.copy(descriptor = restampList(c.descriptor, delta))
    is MapValueContribution.NestedMap -> c.copy(descriptor = restampMap(c.descriptor, delta))
    is MapValueContribution.NestedRecord -> c.copy(leaves = c.leaves.map { it.copy(contribution = restampContribution(it.contribution, delta)) })
    is MapValueContribution.UnionValue -> c.copy(inner = restampContribution(c.inner, delta))
}

private fun restampMap(d: MapDescriptor, delta: Int): MapDescriptor = d.copy(
    seedEntries = d.seedEntries.map { (k, v) -> restampValue(k, delta) to restampContribution(v, delta) },
    put = d.put.map { (k, v) -> restampValue(k, delta) to restampContribution(v, delta) },
    removeKeys = d.removeKeys.map { restampValue(it, delta) },
)
// endregion

// region Canonicalization for location-insensitivity comparisons
/**
 * [f] with each value replaced by its key of V-EQ, which holds no source range.
 *
 * TODO: Keep the `window` of [f], here and in `canonMap`. Today both leave it out, so the location-insensitivity laws
 * do not compare the seal windows of the two folds.
 */
private fun canonList(f: ListFoldResult): Any = listOf(
    f.poisoned,
    f.restrictCollision,
    f.elements.map { Triple(writtenValueKey(it.value), it.originIndex, it.op) },
    f.removed.map { Triple(writtenValueKey(it.value), it.addedByIndex, it.removedByIndex) },
    f.noopRemoves.map { it.removerIndex to writtenValueKey(it.target) },
)

private fun canonMap(f: MapFoldResult): Any = listOf(
    f.poisoned,
    f.restrictCollision,
    f.entries.map { valueKey(it.key) to canonValueFold(it.value) },
    f.removed.map { Triple(valueKey(it.key), it.addedByIndex, it.removedByIndex) },
    f.noopRemoves.map { it.removerIndex to valueKey(it.target) },
)

private fun canonValueFold(v: MapValueFold): Any = when (v) {
    is MapValueFold.ScalarValue -> listOf(
        "scalar",
        writtenValueKey(v.value),
        v.originIndex,
        v.mentions.map { Triple(writtenValueKey(it.value), it.originIndex, it.fromSeed) },
    )
    is MapValueFold.ListValue -> listOf("list", canonList(v.fold), v.originIndices)
    is MapValueFold.MapValue -> listOf("map", canonMap(v.fold), v.originIndices)
    is MapValueFold.RecordMerge -> listOf(
        "record",
        v.originIndex,
        v.leaves.map { (name, fold) -> name to canonValueFold(fold) },
    )
}
// endregion

// region Duality-law generator
private val arbNoSeedDescriptor: Arb<ListDescriptor> =
    Arb.bind(Arb.list(arbScalarValue, 0..2), Arb.list(arbScalarValue, 0..2)) { prepend, append ->
        ListDescriptor(prepend = prepend, append = append)
    }

/**
 * The inputs of the duality law.
 *
 * It leaves out a seal, since the mirror swaps `reset` and `restrict` at one level, and the two cut opposite sides of
 * the window. A `reset` at index 0 excludes nothing, while the `restrict` that it becomes there excludes every other
 * descriptor. It keeps a `seed`, since a `seed` excludes nothing.
 */
private val arbDualityInput: Arb<List<ListDescriptor>> =
    Arb.list(arbNoSeedDescriptor, 0..6).flatMap { base ->
        if (base.isEmpty()) {
            Arb.constant(base)
        } else {
            Arb.bind(
                Arb.int(0..base.size),
                Arb.list(arbScalarValue, 0..2),
            ) { pick, seedElements ->
                if (pick == 0) base else base.mapIndexed { i, d -> if (i == pick - 1) d.copy(seed = SeedOp.SEED, seedElements = seedElements) else d }
            }
        }
    }
// endregion
