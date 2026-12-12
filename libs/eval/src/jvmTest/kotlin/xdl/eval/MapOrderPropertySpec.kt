package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll

/**
 * The merge of the entry orders in [foldMap], and the comparison of the key sequences in the dedup of map descriptors
 * (`docs/specs/map-ordering-spec.md` §1 and §3). The tests of the fold do not compare it with the oracle
 * [referenceFoldMap], whose merge of the entry orders mirrors the fold's.
 */
class MapOrderPropertySpec : FunSpec({

    fun scalar(value: String) = MapValueContribution.Scalar(strValue(value))
    fun keyOf(v: EffectiveValue): String = ((v as EffectivePrimitive).value as PrimitiveValue.Str).v

    context("dedup order-sensitivity") {
        // See `docs/specs/map-ordering-spec.md` §3.

        test("dedup: value-equal puts in CONTRADICTING key order are NOT descriptor-equal") {
            val ab = MapDescriptor(put = listOf(strValue("a") to scalar("1"), strValue("b") to scalar("2")))
            val ba = MapDescriptor(put = listOf(strValue("b") to scalar("2"), strValue("a") to scalar("1")))
            sameFullDescriptor(ab, ba) shouldBe false
            imagesEqual(mapImageFor(ab), mapImageFor(ba)) shouldBe false
        }

        test("dedup: value-equal puts in the SAME key order still dedup (agreement stays free)") {
            val first = MapDescriptor(put = listOf(strValue("a") to scalar("1"), strValue("b") to scalar("2")))
            val second = MapDescriptor(put = listOf(strValue("a") to scalar("1"), strValue("b") to scalar("2")))
            sameFullDescriptor(first, second) shouldBe true
            imagesEqual(mapImageFor(first), mapImageFor(second)) shouldBe true
        }

        test("dedup: a sort distinguishes two otherwise-identical descriptors") {
            val plain = MapDescriptor(put = listOf(strValue("a") to scalar("1"), strValue("b") to scalar("2")))
            val sorted = MapDescriptor(
                put = listOf(strValue("a") to scalar("1"), strValue("b") to scalar("2")),
                sortKeys = listOf(strValue("b"), strValue("a")),
            )
            sameFullDescriptor(plain, sorted) shouldBe false
            imagesEqual(mapImageFor(plain), mapImageFor(sorted)) shouldBe false
        }

        test("dedup: value-equal SEEDS in CONTRADICTING key order are NOT descriptor-equal") {
            val ab = MapDescriptor(seed = SeedOp.SEED, seedEntries = listOf(strValue("a") to scalar("1"), strValue("b") to scalar("2")))
            val ba = MapDescriptor(seed = SeedOp.SEED, seedEntries = listOf(strValue("b") to scalar("2"), strValue("a") to scalar("1")))
            sameFullDescriptor(ab, ba) shouldBe false
            imagesEqual(mapImageFor(ab), mapImageFor(ba)) shouldBe false
        }
    }

    context("seeds carry order") {
        // See `docs/specs/map-ordering-spec.md` §1.

        test("two incomparable seeds in CONTRADICTING order poison on order (not just puts)") {
            val ab = MapDescriptor(seed = SeedOp.SEED, seedEntries = listOf(strValue("a") to scalar("1"), strValue("b") to scalar("2")))
            val ba = MapDescriptor(seed = SeedOp.SEED, seedEntries = listOf(strValue("b") to scalar("2"), strValue("a") to scalar("1")))
            val incomparable: Reaches = { _, _ -> false }
            val result = foldMap(listOf(ab, ba), incomparable)
            (result.orderConflict != null) shouldBe true
            result.entries.map { keyOf(it.key) }.toSet() shouldBe setOf("a", "b")
        }

        test("two seeds in contradicting order but COMPARABLE resolve higher-wins (no poison)") {
            val low = MapDescriptor(seed = SeedOp.SEED, seedEntries = listOf(strValue("a") to scalar("1"), strValue("b") to scalar("2")))
            val high = MapDescriptor(seed = SeedOp.SEED, seedEntries = listOf(strValue("b") to scalar("2"), strValue("a") to scalar("1")))
            // Comparable by index, `high` above `low`.
            val result = foldMap(listOf(low, high))
            result.orderConflict shouldBe null
            result.entries.map { keyOf(it.key) } shouldBe listOf("b", "a")
        }
    }

    test("a higher-priority sort RESOLVES what two incomparable contributors would poison (§2 Case B)") {
        // See the incomparable conflict of `docs/specs/map-ordering-spec.md` §2, which a higher `sort` resolves.
        val putAB = MapDescriptor(put = listOf(strValue("a") to scalar("1"), strValue("b") to scalar("2")))
        val putBA = MapDescriptor(put = listOf(strValue("b") to scalar("2"), strValue("a") to scalar("1")))
        val sortAB = MapDescriptor(sortKeys = listOf(strValue("a"), strValue("b")))
        val sortAbove: Reaches = { remover, origin -> remover == 2 && (origin == 0 || origin == 1) }
        val result = foldMap(listOf(putAB, putBA, sortAB), sortAbove)
        result.orderConflict shouldBe null
        result.entries.map { keyOf(it.key) } shouldBe listOf("a", "b")
    }

    context("cycle dichotomy") {
        // Cycles of order edges, and the order conflicts that some of them make
        // (`docs/specs/composable-defaults-spec.md` §6.1).

        /** The cycle `a<b`, `b<c` and `c<a`, one edge for each descriptor. */
        val cycle = listOf(
            MapDescriptor(put = listOf(strValue("c") to scalar("3"), strValue("a") to scalar("1"))),
            MapDescriptor(put = listOf(strValue("b") to scalar("2"), strValue("c") to scalar("3"))),
            MapDescriptor(put = listOf(strValue("a") to scalar("1"), strValue("b") to scalar("2"))),
        )

        test("cycle dichotomy (i): a closing edge INCOMPARABLE to the highers poisons the order") {
            val allIncomparable: Reaches = { _, _ -> false }
            val result = foldMap(cycle, allIncomparable)
            (result.orderConflict != null) shouldBe true
            // The entries are in a fallback order (see `MapFoldResult.orderConflict`).
            result.entries.map { keyOf(it.key) }.toSet() shouldBe setOf("a", "b", "c")
        }

        test("cycle dichotomy (ii): the same cycle, closing edge COMPARABLE-BELOW both highers, drops cleanly") {
            // Origin 0 is strictly below origins 1 and 2, which are incomparable.
            val dropReaches: Reaches = { remover, origin -> origin == 0 && (remover == 1 || remover == 2) }
            val result = foldMap(cycle, dropReaches)
            result.orderConflict shouldBe null
            result.entries.map { keyOf(it.key) } shouldBe listOf("a", "b", "c")
        }

        test("a transitive 3-contributor cycle names EVERY contributor as a closed loop (not just two)") {
            val allIncomparable: Reaches = { _, _ -> false }
            val conflict = foldMap(cycle, allIncomparable).orderConflict!!
            conflict.cycle.map { it.origin }.toSet() shouldBe setOf(0, 1, 2)
            // The edges chain into a loop (see `MapOrderConflict`).
            val befores = conflict.cycle.map { keyOf(it.before) }
            val afters = conflict.cycle.map { keyOf(it.after) }
            afters.indices.all { afters[it] == befores[(it + 1) % afters.size] } shouldBe true
        }

        test("a 4-contributor cycle names all four") {
            // The cycle `a<b`, `b<c`, `c<d` and `d<a`, of origins 3 to 0, all incomparable.
            val c4 = listOf(
                MapDescriptor(put = listOf(strValue("d") to scalar("4"), strValue("a") to scalar("1"))),
                MapDescriptor(put = listOf(strValue("c") to scalar("3"), strValue("d") to scalar("4"))),
                MapDescriptor(put = listOf(strValue("b") to scalar("2"), strValue("c") to scalar("3"))),
                MapDescriptor(put = listOf(strValue("a") to scalar("1"), strValue("b") to scalar("2"))),
            )
            foldMap(c4, { _, _ -> false }).orderConflict!!.cycle.map { it.origin }.toSet() shouldBe setOf(0, 1, 2, 3)
        }

        test("all-pairs transitivity closes the cycle through the DIRECT a<c edge, so its origin appears once") {
            val multi = MapDescriptor(put = listOf(strValue("a") to scalar("1"), strValue("b") to scalar("2"), strValue("c") to scalar("3")))
            val closer = MapDescriptor(put = listOf(strValue("c") to scalar("3"), strValue("a") to scalar("1")))
            val conflict = foldMap(listOf(multi, closer), { _, _ -> false }).orderConflict!!
            conflict.cycle.map { it.origin } shouldBe listOf(0, 1)
        }
    }

    context("permutation invariance") {
        // Reversing the descriptors can change the cycle of an order conflict.
        //
        // The descriptors hold no seed, since among incomparable seeds the seed of highest index wins, and the keys
        // that survive depend on it.

        test("poison PRESENCE is invariant under reversing incomparable put contributors") {
            // TODO: Generate `sort`s beside the `put`s. Today `arbMapDescriptors` writes no `sort`, and the descriptors
            // hold only `put`s.
            val allIncomparable: Reaches = { _, _ -> false }
            val orderingOnly = arbMapDescriptors().map { descriptors ->
                descriptors.map { MapDescriptor(put = it.put, sortKeys = it.sortKeys) }
            }
            checkAll(500, orderingOnly) { descriptors ->
                val forward = foldMap(descriptors, allIncomparable).orderConflict != null
                val reversed = foldMap(descriptors.reversed(), allIncomparable).orderConflict != null
                reversed shouldBe forward
            }
        }
    }
})
