package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlin.random.Random
import xdl.eval.ListDescriptor
import xdl.eval.MapDescriptor
import xdl.eval.MapValueFold
import xdl.eval.Provenance
import xdl.eval.Reaches
import xdl.eval.SeedOp
import xdl.eval.foldList
import xdl.eval.poisonPathKey
import xdl.eval.valueKey
import xdl.eval.writtenValueKey

/**
 * The properties of [ContainerCellComposer], the comparability, the poisons and the order that it computes above the
 * pure fold of `:xdl-eval` (`docs/specs/composable-defaults-spec.md` §5.4 and §6.4). The expectations come from the
 * spec, through the fixtures of `CompositionPropertyHarness.kt`.
 */
class CompositionPropertySpec : FunSpec({

    context("P1 — input-order irrelevance (AD3)") {
        test("P1 list: resolveList is invariant to the input points' order") {
            var presentational = 0
            // The orders of the input come from a generated seed; see `permutationsOf`.
            checkAll(500, arbListPointsBundle, Arb.long()) { bundle, permutationSeed ->
                val a = ContainerCellComposer.resolveList(bundle.points, LAYERS, bundle.authority)
                for (order in permutationsOf(bundle.points, permutationSeed)) {
                    val b = ContainerCellComposer.resolveList(order, LAYERS, bundle.authority)
                    canonListCell(a) shouldBe canonListCell(b)
                    if (a != b) presentational++
                }
            }
            if (presentational > 0) println("P1 list: $presentational comparisons: canonically equal, structurally different (see report).")
        }

        test("P1 map: resolveMap is invariant to the input points' order") {
            var presentational = 0
            // Every generated cell takes part, agreeing incomparable points included
            // (`docs/specs/composable-defaults-spec.md` §12.7). See `permutationsOf`.
            checkAll(500, arbMapPointsBundle, Arb.long()) { bundle, permutationSeed ->
                val a = ContainerCellComposer.resolveMap(bundle.points, LAYERS, bundle.authority)
                for (order in permutationsOf(bundle.points, permutationSeed)) {
                    val b = ContainerCellComposer.resolveMap(order, LAYERS, bundle.authority)
                    canonMapCell(a) shouldBe canonMapCell(b)
                    if (a != b) presentational++
                }
            }
            if (presentational > 0) println("P1 map: $presentational comparisons: canonically equal, structurally different (see report).")
        }

        test("P1 map dedupeAgreeing decision-neutrality: authority-asymmetry repro poisons deterministically, both input orders") {
            // `a` and `b` agree and are incomparable, and `c` is above `a` only. The survivor of the dedup could then
            // change the front of the mentions of `k1` (`docs/specs/composable-defaults-spec.md` §12.7).
            val a = mapPoint("a", MapDescriptor(put = scalarPut("k1", "x")), layer = PLUGIN)
            val b = mapPoint("b", MapDescriptor(put = scalarPut("k1", "x")), layer = PLUGIN)
            val c = mapPoint("c", MapDescriptor(put = scalarPut("k1", "y")), layer = PLUGIN)
            val authority = AuthorityOrder.reachability(mapOf(ContributorId("c") to setOf(ContributorId("a"))))

            val aFirst = ContainerCellComposer.resolveMap(listOf(a, b, c), LAYERS, authority)
            val bFirst = ContainerCellComposer.resolveMap(listOf(b, a, c), LAYERS, authority)

            canonMapCell(aFirst) shouldBe canonMapCell(bFirst)
            aFirst.leafPoisons.map { it.path.poisonPathKey() } shouldBe listOf(listOf(valueKey(mapKeyVal("k1"))))
            bFirst.leafPoisons.map { it.path.poisonPathKey() } shouldBe listOf(listOf(valueKey(mapKeyVal("k1"))))
        }

        test("P1 map dedupeAgreeing decision-neutrality: tiebreak-position repro — key survives with a rule-side noop, both input orders") {
            // `a` and `z` agree, and `m`, incomparable to both, removes `k1`. Their identities sort on either side of
            // `m`. The place of the survivor in the linearization could then change the reach of the `remove`
            // (`docs/specs/composable-defaults-spec.md` §12.7).
            val a = mapPoint("a", MapDescriptor(put = scalarPut("k1", "x")), layer = PLUGIN)
            val z = mapPoint("z", MapDescriptor(put = scalarPut("k1", "x")), layer = PLUGIN)
            val m = mapPoint("m", MapDescriptor(removeKeys = listOf(mapKeyVal("k1"))), layer = PLUGIN)

            val aFirst = ContainerCellComposer.resolveMap(listOf(a, z, m), LAYERS, AuthorityOrder.NONE)
            val zFirst = ContainerCellComposer.resolveMap(listOf(z, a, m), LAYERS, AuthorityOrder.NONE)

            canonMapCell(aFirst) shouldBe canonMapCell(zFirst)
            aFirst.cellPoison shouldBe null
            aFirst.fold.entries.map { valueKey(it.key) } shouldBe listOf(valueKey(mapKeyVal("k1")))
            aFirst.fold.noopRemoves.size shouldBe 1
        }

        test("P1 list dedupeAgreeing canonical grouping: agreement class is not an incomparability clique (a,c comparable)") {
            // `x`, `y` and `z` append one value. `z` is above `x`, and `y`, incomparable to both, could join a group
            // with either. The order of the pass could then change the groups (`docs/specs/composable-defaults-spec.md`
            // §12.10). The test asserts two groups in both orders, of `x` and `y` and of `z`.
            val x = listPoint("X", ListDescriptor(append = listOf(strVal("v"))), layer = PLUGIN)
            val y = listPoint("Y", ListDescriptor(append = listOf(strVal("v"))), layer = PLUGIN)
            val z = listPoint("Z", ListDescriptor(append = listOf(strVal("v"))), layer = PLUGIN)
            val authority = AuthorityOrder.reachability(mapOf(ContributorId("Z") to setOf(ContributorId("X"))))

            val xyzFirst = ContainerCellComposer.resolveList(listOf(x, y, z), LAYERS, authority)
            val yxzFirst = ContainerCellComposer.resolveList(listOf(y, x, z), LAYERS, authority)

            canonListCell(xyzFirst) shouldBe canonListCell(yxzFirst)
            xyzFirst.fold.elements.map { writtenValueKey(it.value) } shouldBe
                listOf(writtenValueKey(strVal("v")), writtenValueKey(strVal("v")))
            yxzFirst.fold.elements.map { writtenValueKey(it.value) } shouldBe
                listOf(writtenValueKey(strVal("v")), writtenValueKey(strVal("v")))
        }

        test("P1 map dedupeAgreeing canonical grouping: the group's survivor identity must not leak into the fold's tiebreak") {
            // `C` and `E` agree and are incomparable, and `D`, incomparable to both, puts another value. The survivor
            // of `C` and `E` sorts on one side of `D` or the other in the linearization. It could then change the value
            // that the fold takes under the poison of `k1` (`docs/specs/composable-defaults-spec.md` §12.7).
            val a = mapPoint("C", MapDescriptor(put = scalarPut("k1", "Y")))
            val b = mapPoint("E", MapDescriptor(put = scalarPut("k1", "Y")))
            val d = mapPoint("D", MapDescriptor(put = scalarPut("k1", "X")))

            val dFirst = ContainerCellComposer.resolveMap(listOf(d, a, b), LAYERS, AuthorityOrder.NONE)
            val bFirst = ContainerCellComposer.resolveMap(listOf(b, a, d), LAYERS, AuthorityOrder.NONE)

            canonMapCell(dFirst) shouldBe canonMapCell(bFirst)
            dFirst.leafPoisons.map { it.path.poisonPathKey() } shouldBe listOf(listOf(valueKey(mapKeyVal("k1"))))
            bFirst.leafPoisons.map { it.path.poisonPathKey() } shouldBe listOf(listOf(valueKey(mapKeyVal("k1"))))
        }

        test("P1 map seed-axis fronts: an incomparable reset/restrict poisons deterministically, both input orders") {
            // `restrictHigh` is above `reset` by rank, and `restrictOther`, of another contributor, is incomparable to
            // both. The two restricts agree on their empty seed and differ in their other ops. The front of the
            // restricts then holds both, each with another relation to `reset` (`crossKindSeedPoison` in
            // `ContainerCellComposer.kt`). `reset` and `restrictOther` are incomparable seed-setters with different
            // payloads (`docs/specs/composable-defaults-spec.md` §12.13).
            val restrictHigh = mapPoint("c1", MapDescriptor(seed = SeedOp.RESTRICT, put = scalarPut("k4", "c")), layer = PLUGIN, rank = 1, idx = 1)
            val reset = mapPoint("c1", MapDescriptor(seed = SeedOp.RESET, seedEntries = scalarPut("k1", "b")), layer = PLUGIN, rank = 2, idx = 2)
            val restrictOther = mapPoint("c4", MapDescriptor(seed = SeedOp.RESTRICT, removeKeys = listOf(mapKeyVal("k3"))), layer = PLUGIN, rank = 2, idx = 0)

            val otherFirst = ContainerCellComposer.resolveMap(listOf(restrictOther, restrictHigh, reset), LAYERS, AuthorityOrder.NONE)
            val highFirst = ContainerCellComposer.resolveMap(listOf(restrictHigh, restrictOther, reset), LAYERS, AuthorityOrder.NONE)

            canonMapCell(otherFirst) shouldBe canonMapCell(highFirst)
            otherFirst.cellPoison shouldNotBe null
            highFirst.cellPoison shouldNotBe null
            otherFirst.fold.entries.shouldBeEmpty()
            highFirst.fold.entries.shouldBeEmpty()
        }

        test("P1 list seed-axis fronts: the same incomparable reset/restrict pair, list side") {
            // The input of the map test above, for a list, with restricts that differ by an `append` and a `remove`.
            val restrictHigh = listPoint("c1", ListDescriptor(seed = SeedOp.RESTRICT, append = listOf(strVal("c"))), layer = PLUGIN, rank = 1, idx = 1)
            val reset = listPoint("c1", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal("b"))), layer = PLUGIN, rank = 2, idx = 2)
            val restrictOther = listPoint("c4", ListDescriptor(seed = SeedOp.RESTRICT, remove = listOf(strVal("z"))), layer = PLUGIN, rank = 2, idx = 0)

            val otherFirst = ContainerCellComposer.resolveList(listOf(restrictOther, restrictHigh, reset), LAYERS, AuthorityOrder.NONE)
            val highFirst = ContainerCellComposer.resolveList(listOf(restrictHigh, restrictOther, reset), LAYERS, AuthorityOrder.NONE)

            canonListCell(otherFirst) shouldBe canonListCell(highFirst)
            otherFirst.cellPoison shouldNotBe null
            highFirst.cellPoison shouldNotBe null
            otherFirst.fold.elements.shouldBeEmpty()
            highFirst.fold.elements.shouldBeEmpty()
        }

        test("§12.13 list: an incomparable same-payload reset/restrict pair is ONE seal read by reach") {
            // Each relation in the last column is that of `specRel`.
            //   reset      c1 rank 1   seed ["s"]
            //   flooredAdd c1 rank 2   append ["a"]   below the reset
            //   restrict   c2 rank 1   seed ["s"]     the payload of the reset
            //   clippedAdd c2 rank 0   append ["b"]   above the restrict
            //   freeAdd    c3 rank 0   append ["c"]   incomparable to both seals
            val reset = listPoint("c1", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal("s"))), rank = 1, idx = 0)
            val flooredAdd = listPoint("c1", ListDescriptor(append = listOf(strVal("a"))), rank = 2, idx = 1)
            val restrict = listPoint("c2", ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(strVal("s"))), rank = 1, idx = 2)
            val clippedAdd = listPoint("c2", ListDescriptor(append = listOf(strVal("b"))), rank = 0, idx = 3)
            val freeAdd = listPoint("c3", ListDescriptor(append = listOf(strVal("c"))), rank = 0, idx = 4)
            val points = listOf(reset, flooredAdd, restrict, clippedAdd, freeAdd)

            val cell = ContainerCellComposer.resolveList(points, LAYERS, AuthorityOrder.NONE)

            cell.cellPoison shouldBe null
            cell.fold.poisoned shouldBe false
            cell.fold.elements.map { writtenValueKey(it.value) } shouldBe
                listOf(writtenValueKey(strVal("s")), writtenValueKey(strVal("c")))

            // The same result in every order of the input; see `permutationsOf`.
            for (permutationSeed in listOf(1L, 20260827L)) {
                for (order in permutationsOf(points, permutationSeed)) {
                    canonListCell(ContainerCellComposer.resolveList(order, LAYERS, AuthorityOrder.NONE)) shouldBe canonListCell(cell)
                }
            }
        }

        test("§12.13 map: an incomparable same-payload reset/restrict pair is ONE seal read by reach") {
            // The points of the list test above, for a map, with `put`s in place of `append`s.
            val reset = mapPoint("c1", MapDescriptor(seed = SeedOp.RESET, seedEntries = scalarPut("s", "sv")), rank = 1, idx = 0)
            val flooredPut = mapPoint("c1", MapDescriptor(put = scalarPut("a", "av")), rank = 2, idx = 1)
            val restrict = mapPoint("c2", MapDescriptor(seed = SeedOp.RESTRICT, seedEntries = scalarPut("s", "sv")), rank = 1, idx = 2)
            val clippedPut = mapPoint("c2", MapDescriptor(put = scalarPut("b", "bv")), rank = 0, idx = 3)
            val freePut = mapPoint("c3", MapDescriptor(put = scalarPut("c", "cv")), rank = 0, idx = 4)
            val points = listOf(reset, flooredPut, restrict, clippedPut, freePut)

            val cell = ContainerCellComposer.resolveMap(points, LAYERS, AuthorityOrder.NONE)

            cell.cellPoison shouldBe null
            cell.leafPoisons shouldBe emptyList()
            cell.fold.poisoned shouldBe false
            cell.fold.entries.map { valueKey(it.key) to (it.value as MapValueFold.ScalarValue).value }.toSet() shouldBe
                setOf(valueKey(mapKeyVal("s")) to strVal("sv"), valueKey(mapKeyVal("c")) to strVal("cv"))

            for (permutationSeed in listOf(1L, 20260827L)) {
                for (order in permutationsOf(points, permutationSeed)) {
                    canonMapCell(ContainerCellComposer.resolveMap(order, LAYERS, AuthorityOrder.NONE)) shouldBe canonMapCell(cell)
                }
            }
        }

        test("§12.13 list: two incomparable same-payload `restrict`s each keep their own sticky ops") {
            //   lockA    c1 rank 1   restrict, seed ["s"], append ["a"]
            //   lockB    c2 rank 1   restrict, seed ["s"], prepend ["b"]   incomparable to `lockA`
            //   clipped  c1 rank 0   append ["z"]                          above `lockA`
            //   free     c3 rank 0   append ["a"]                          incomparable to both locks
            // `lockB` prepends, since two incomparable points with different appends poison
            // (`docs/specs/composable-defaults-spec.md` §5.4). See `elementTrace`.
            val lockA = listPoint("c1", ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(strVal("s")), append = listOf(strVal("a"))), rank = 1, idx = 0)
            val lockB = listPoint("c2", ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(strVal("s")), prepend = listOf(strVal("b"))), rank = 1, idx = 1)
            val clipped = listPoint("c1", ListDescriptor(append = listOf(strVal("z"))), rank = 0, idx = 2)
            val free = listPoint("c3", ListDescriptor(append = listOf(strVal("a"))), rank = 0, idx = 3)
            val points = listOf(lockA, lockB, clipped, free)

            val cell = ContainerCellComposer.resolveList(points, LAYERS, AuthorityOrder.NONE)

            cell.cellPoison shouldBe null
            cell.fold.poisoned shouldBe false
            cell.elementTrace() shouldBe listOf(
                "doc-c2-1" to writtenValueKey(strVal("b")), // the prepend of `lockB`, which no seal reaches
                "doc-c2-1" to writtenValueKey(strVal("s")),
                "doc-c3-3" to writtenValueKey(strVal("a")),
                "doc-c1-0" to writtenValueKey(strVal("a")),
            )

            for (permutationSeed in listOf(1L, 20260827L)) {
                for (order in permutationsOf(points, permutationSeed)) {
                    canonListCell(ContainerCellComposer.resolveList(order, LAYERS, AuthorityOrder.NONE)) shouldBe canonListCell(cell)
                }
            }
        }

        test("§12.13 list: two incomparable same-payload `reset`s each keep their own sticky ops") {
            //   floorA   c1 rank 1   reset, seed ["s"], append ["a"]
            //   floorB   c2 rank 1   reset, seed ["s"], prepend ["b"]      incomparable to `floorA`
            //   floored  c1 rank 2   append ["z"]                          below `floorA`
            //   free     c3 rank 0   append ["a"]                          incomparable to both floors
            val floorA = listPoint("c1", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal("s")), append = listOf(strVal("a"))), rank = 1, idx = 0)
            val floorB = listPoint("c2", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal("s")), prepend = listOf(strVal("b"))), rank = 1, idx = 1)
            val floored = listPoint("c1", ListDescriptor(append = listOf(strVal("z"))), rank = 2, idx = 2)
            val free = listPoint("c3", ListDescriptor(append = listOf(strVal("a"))), rank = 0, idx = 3)
            val points = listOf(floorA, floorB, floored, free)

            val cell = ContainerCellComposer.resolveList(points, LAYERS, AuthorityOrder.NONE)

            cell.cellPoison shouldBe null
            cell.fold.poisoned shouldBe false
            cell.elementTrace() shouldBe listOf(
                "doc-c2-1" to writtenValueKey(strVal("b")), // the prepend of `floorB`, which no seal reaches
                "doc-c1-0" to writtenValueKey(strVal("s")),
                "doc-c1-0" to writtenValueKey(strVal("a")),
                "doc-c3-3" to writtenValueKey(strVal("a")),
            )

            for (permutationSeed in listOf(1L, 20260827L)) {
                for (order in permutationsOf(points, permutationSeed)) {
                    canonListCell(ContainerCellComposer.resolveList(order, LAYERS, AuthorityOrder.NONE)) shouldBe canonListCell(cell)
                }
            }
        }

        test("§12.13 map: two incomparable same-payload `restrict`s each keep their own sticky ops") {
            // The test above, for a map. `put`s of disjoint keys compose, so each point puts a key of its own
            // (`docs/specs/composable-defaults-spec.md` §6.4). The set of entries then shows which points take part.
            val lockA = mapPoint("c1", MapDescriptor(seed = SeedOp.RESTRICT, seedEntries = scalarPut("s", "sv"), put = scalarPut("a", "av")), rank = 1, idx = 0)
            val lockB = mapPoint("c2", MapDescriptor(seed = SeedOp.RESTRICT, seedEntries = scalarPut("s", "sv"), put = scalarPut("b", "bv")), rank = 1, idx = 1)
            val clipped = mapPoint("c1", MapDescriptor(put = scalarPut("z", "zv")), rank = 0, idx = 2)
            val free = mapPoint("c3", MapDescriptor(put = scalarPut("c", "cv")), rank = 0, idx = 3)
            val points = listOf(lockA, lockB, clipped, free)

            val cell = ContainerCellComposer.resolveMap(points, LAYERS, AuthorityOrder.NONE)

            cell.cellPoison shouldBe null
            cell.leafPoisons shouldBe emptyList()
            cell.fold.poisoned shouldBe false
            cell.entryTrace() shouldBe setOf(
                valueKey(mapKeyVal("c")) to strVal("cv"),
                valueKey(mapKeyVal("a")) to strVal("av"),
                valueKey(mapKeyVal("s")) to strVal("sv"),
                valueKey(mapKeyVal("b")) to strVal("bv"), // the put of `lockB`, which no seal reaches
            )

            for (permutationSeed in listOf(1L, 20260827L)) {
                for (order in permutationsOf(points, permutationSeed)) {
                    canonMapCell(ContainerCellComposer.resolveMap(order, LAYERS, AuthorityOrder.NONE)) shouldBe canonMapCell(cell)
                }
            }
        }

        test("§12.13 map: two incomparable same-payload `reset`s each keep their own sticky ops") {
            val floorA = mapPoint("c1", MapDescriptor(seed = SeedOp.RESET, seedEntries = scalarPut("s", "sv"), put = scalarPut("a", "av")), rank = 1, idx = 0)
            val floorB = mapPoint("c2", MapDescriptor(seed = SeedOp.RESET, seedEntries = scalarPut("s", "sv"), put = scalarPut("b", "bv")), rank = 1, idx = 1)
            val floored = mapPoint("c1", MapDescriptor(put = scalarPut("z", "zv")), rank = 2, idx = 2)
            val free = mapPoint("c3", MapDescriptor(put = scalarPut("c", "cv")), rank = 0, idx = 3)
            val points = listOf(floorA, floorB, floored, free)

            val cell = ContainerCellComposer.resolveMap(points, LAYERS, AuthorityOrder.NONE)

            cell.cellPoison shouldBe null
            cell.leafPoisons shouldBe emptyList()
            cell.fold.poisoned shouldBe false
            cell.entryTrace() shouldBe setOf(
                valueKey(mapKeyVal("b")) to strVal("bv"), // the put of `floorB`, which no seal reaches
                valueKey(mapKeyVal("s")) to strVal("sv"),
                valueKey(mapKeyVal("a")) to strVal("av"),
                valueKey(mapKeyVal("c")) to strVal("cv"),
            )

            for (permutationSeed in listOf(1L, 20260827L)) {
                for (order in permutationsOf(points, permutationSeed)) {
                    canonMapCell(ContainerCellComposer.resolveMap(order, LAYERS, AuthorityOrder.NONE)) shouldBe canonMapCell(cell)
                }
            }
        }

        test("§12.13 list: a COMPARABLE same-payload seal pair still floors / clips its peer") {
            // Two seals of one contributor with one payload, which their ranks order, so that one seal reaches the
            // other with its sticky op (`docs/specs/composable-defaults-spec.md` §12.13).
            val lockLow = listPoint("c1", ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(strVal("s"))), rank = 1, idx = 0)
            val lockHigh = listPoint("c1", ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(strVal("s")), append = listOf(strVal("hi"))), rank = 0, idx = 1)
            val below = listPoint("c1", ListDescriptor(append = listOf(strVal("lo"))), rank = 2, idx = 2)

            val locked = ContainerCellComposer.resolveList(listOf(lockLow, lockHigh, below), LAYERS, AuthorityOrder.NONE)

            locked.cellPoison shouldBe null
            locked.elementTrace() shouldBe listOf(
                "doc-c1-0" to writtenValueKey(strVal("s")),
                "doc-c1-2" to writtenValueKey(strVal("lo")),
            )

            val resetHigh = listPoint("c1", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal("s"))), rank = 1, idx = 0)
            val resetLow = listPoint("c1", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal("s")), append = listOf(strVal("lo"))), rank = 2, idx = 1)
            val above = listPoint("c1", ListDescriptor(append = listOf(strVal("hi"))), rank = 0, idx = 2)

            val floored = ContainerCellComposer.resolveList(listOf(resetHigh, resetLow, above), LAYERS, AuthorityOrder.NONE)

            floored.cellPoison shouldBe null
            floored.elementTrace() shouldBe listOf(
                "doc-c1-0" to writtenValueKey(strVal("s")),
                "doc-c1-2" to writtenValueKey(strVal("hi")),
            )
        }

        test("§12.13 map: a COMPARABLE same-payload seal pair still floors / clips its peer") {
            val lockLow = mapPoint("c1", MapDescriptor(seed = SeedOp.RESTRICT, seedEntries = scalarPut("s", "sv")), rank = 1, idx = 0)
            val lockHigh = mapPoint("c1", MapDescriptor(seed = SeedOp.RESTRICT, seedEntries = scalarPut("s", "sv"), put = scalarPut("hi", "hiv")), rank = 0, idx = 1)
            val below = mapPoint("c1", MapDescriptor(put = scalarPut("lo", "lov")), rank = 2, idx = 2)

            val locked = ContainerCellComposer.resolveMap(listOf(lockLow, lockHigh, below), LAYERS, AuthorityOrder.NONE)

            locked.cellPoison shouldBe null
            locked.entryTrace() shouldBe setOf(
                valueKey(mapKeyVal("lo")) to strVal("lov"),
                valueKey(mapKeyVal("s")) to strVal("sv"),
            )

            val resetHigh = mapPoint("c1", MapDescriptor(seed = SeedOp.RESET, seedEntries = scalarPut("s", "sv")), rank = 1, idx = 0)
            val resetLow = mapPoint("c1", MapDescriptor(seed = SeedOp.RESET, seedEntries = scalarPut("s", "sv"), put = scalarPut("lo", "lov")), rank = 2, idx = 1)
            val above = mapPoint("c1", MapDescriptor(put = scalarPut("hi", "hiv")), rank = 0, idx = 2)

            val floored = ContainerCellComposer.resolveMap(listOf(resetHigh, resetLow, above), LAYERS, AuthorityOrder.NONE)

            floored.cellPoison shouldBe null
            floored.entryTrace() shouldBe setOf(
                valueKey(mapKeyVal("s")) to strVal("sv"),
                valueKey(mapKeyVal("hi")) to strVal("hiv"),
            )
        }

        test(
            "P1 pinned (owner ruling 2026-07-21, §12.11): a plain SEED/SEED poison's " +
                "ContainerPoison.contributors order / anchorDocumentName is now CANONICAL — identical " +
                "regardless of input-argument order, closing the presentational gap a P1 counterexample found",
        ) {
            // See `pairPoison` in `ContainerCellComposer.kt` (`docs/specs/composable-defaults-spec.md` §12.11).
            val x = listPoint("x", ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal("p"))), layer = PLUGIN)
            val y = listPoint("y", ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal("q"))), layer = PLUGIN)
            val a = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, AuthorityOrder.NONE)
            val b = ContainerCellComposer.resolveList(listOf(y, x), LAYERS, AuthorityOrder.NONE)

            canonListCell(a) shouldBe canonListCell(b)
            a.cellPoison?.contributors?.map { it.label } shouldBe listOf("x", "y")
            b.cellPoison?.contributors?.map { it.label } shouldBe listOf("x", "y")
            a.cellPoison?.anchorDocumentName shouldBe b.cellPoison?.anchorDocumentName
        }
    }

    context("P2 — linearization invariance") {
        test("P2: every valid linear extension of specRel folds identically for a clean cell, removes included") {
            // Each sampled extension folds with the reach of `specRel` over its own indices, as a fold reads the fold
            // order for a `remove` (`docs/specs/composable-defaults-spec.md` §12.7). The extensions come from a
            // generated seed, as the orders of `permutationsOf` do.
            checkAll(300, arbUniquePayloadListBundle, Arb.long()) { bundle, extensionSeed ->
                val rnd = Random(extensionSeed)
                val cell = ContainerCellComposer.resolveList(bundle.points, LAYERS, bundle.authority)
                if (cell.cellPoison == null && !cell.fold.poisoned) {
                    val expectedElements = cell.fold.elements.map { writtenValueKey(it.value) }
                    val expectedRemoved = multiset(cell.fold.removed.map { writtenValueKey(it.value) })
                    repeat(4) {
                        val ext = randomLinearExtension(bundle.points, LAYERS, bundle.authority, rnd)
                        val reaches: Reaches = { r, o -> specRel(ext[o], ext[r], LAYERS, bundle.authority) == SpecRel.BELOW }
                        val folded = foldList(ext.map { it.descriptor }, reaches)
                        folded.poisoned shouldBe false
                        folded.elements.map { writtenValueKey(it.value) } shouldBe expectedElements
                        multiset(folded.removed.map { writtenValueKey(it.value) }) shouldBe expectedRemoved
                    }
                }
            }
        }
    }

    context("P3 — escape metamorphics") {
        test("P3 XC6: append/append distinct payload poisons; escapes (a)/(b)/(c) restore clean") {
            checkAll(60, arbDistinctPair) { (p, q) ->
                val x = listPoint("x", ListDescriptor(append = listOf(strVal(p))), layer = PLUGIN)
                val y = listPoint("y", ListDescriptor(append = listOf(strVal(q))), layer = PLUGIN)
                val base = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, AuthorityOrder.NONE)
                base.cellPoison shouldNotBe null

                // (a) A `reset` at a higher layer.
                val z = listPoint("z", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal("floor"))), layer = CONFIG)
                val withReset = ContainerCellComposer.resolveList(listOf(x, y, z), LAYERS, AuthorityOrder.NONE)
                withReset.cellPoison shouldBe null
                val resetElements = withReset.fold.elements.map { writtenValueKey(it.value) }
                resetElements shouldNotContain writtenValueKey(strVal(p))
                resetElements shouldNotContain writtenValueKey(strVal(q))

                // (b) An authority edge, by which `y` depends on `x`. See `docs/specs/composable-defaults-spec.md`
                // §5.1 for the order of the appends.
                val authority = AuthorityOrder.reachability(mapOf(ContributorId("y") to setOf(ContributorId("x"))))
                val withAuthority = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, authority)
                withAuthority.cellPoison shouldBe null
                withAuthority.fold.elements.map { writtenValueKey(it.value) } shouldBe
                    listOf(writtenValueKey(strVal(p)), writtenValueKey(strVal(q)))

                // (c) Equal payloads, which agree (`docs/specs/composable-defaults-spec.md` §5.4).
                val y2 = listPoint("y", ListDescriptor(append = listOf(strVal(p))), layer = PLUGIN)
                val withAgreement = ContainerCellComposer.resolveList(listOf(x, y2), LAYERS, AuthorityOrder.NONE)
                withAgreement.cellPoison shouldBe null
                withAgreement.fold.elements.map { writtenValueKey(it.value) } shouldBe listOf(writtenValueKey(strVal(p)))
            }
        }

        test("P3 XC6 (c): record payloads differing only in a SchemaDefault leaf still agree (written-V-EQ, §5.2)") {
            val recA = recordValue(leafProp("p", "v", Provenance.Config), leafProp("extra", "defA", Provenance.SchemaDefault))
            val recB = recordValue(leafProp("p", "v", Provenance.Config), leafProp("extra", "defB", Provenance.SchemaDefault))
            val x = listPoint("x", ListDescriptor(append = listOf(recA)))
            val y = listPoint("y", ListDescriptor(append = listOf(recB)))
            val result = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, AuthorityOrder.NONE)
            result.cellPoison shouldBe null
            result.fold.elements.size shouldBe 1
        }

        test("P3 XC4: seed/seed distinct payload poisons; escapes (a) reset / (c) agreement restore clean") {
            checkAll(60, arbDistinctPair) { (p, q) ->
                val x = listPoint("x", ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal(p))), layer = PLUGIN)
                val y = listPoint("y", ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal(q))), layer = PLUGIN)
                val base = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, AuthorityOrder.NONE)
                base.cellPoison shouldNotBe null

                // (a) A `reset` at a higher layer.
                val z = listPoint("z", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal("floor"))), layer = CONFIG)
                val withReset = ContainerCellComposer.resolveList(listOf(x, y, z), LAYERS, AuthorityOrder.NONE)
                withReset.cellPoison shouldBe null
                withReset.fold.elements.map { writtenValueKey(it.value) } shouldBe listOf(writtenValueKey(strVal("floor")))

                // (c) Equal payloads.
                val y2 = listPoint("y", ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal(p))), layer = PLUGIN)
                val withAgreement = ContainerCellComposer.resolveList(listOf(x, y2), LAYERS, AuthorityOrder.NONE)
                withAgreement.cellPoison shouldBe null
                withAgreement.fold.elements.map { writtenValueKey(it.value) } shouldBe listOf(writtenValueKey(strVal(p)))

                // The first test of the context below asserts escape (b), an authority edge.
            }
        }

        context("XC4 (plain SeedOp.SEED vs SeedOp.SEED, NEITHER point a reset/restrict)") {
            // Pairs of plain seeds that the fold order relates. See the front of the live seeds in
            // `findSeedConflictBy` in `ContainerCellComposer.kt`.

            test("XC4 escape (2): an authority edge orders a plain SEED/SEED pair — highest wins, no poison") {
                val x = listPoint("x", ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal("p"))), layer = PLUGIN)
                val y = listPoint("y", ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal("q"))), layer = PLUGIN)
                val authority = AuthorityOrder.reachability(mapOf(ContributorId("y") to setOf(ContributorId("x"))))
                val result = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, authority)
                result.cellPoison shouldBe null
                result.fold.elements.map { writtenValueKey(it.value) } shouldBe listOf(writtenValueKey(strVal("q")))
            }

            test("XC4 escape (3): a differentiating rank orders a same-contributor plain SEED/SEED tie — highest wins, no poison") {
                val x0 = listPoint("x", ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal("p"))), layer = PLUGIN, rank = 0)
                val x1 = listPoint("x", ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal("q"))), layer = PLUGIN, rank = 1)
                val result = ContainerCellComposer.resolveList(listOf(x0, x1), LAYERS, AuthorityOrder.NONE)
                result.cellPoison shouldBe null
                result.fold.elements.map { writtenValueKey(it.value) } shouldBe listOf(writtenValueKey(strVal("p")))
            }

            test("XC4: a plain LAYER separation orders a SEED/SEED pair — highest wins, no poison (the strongest form of comparability)") {
                val x = listPoint("x", ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal("p"))), layer = PLUGIN)
                val y = listPoint("y", ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal("q"))), layer = SETTINGS)
                val result = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, AuthorityOrder.NONE)
                result.cellPoison shouldBe null
                result.fold.elements.map { writtenValueKey(it.value) } shouldBe listOf(writtenValueKey(strVal("q")))
            }
        }

        test("P3 XC7: reset/reset distinct payload (incomparable) poisons; escapes (a)/(b)/(c) restore clean") {
            checkAll(60, arbDistinctPair) { (p, q) ->
                val x = listPoint("x", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal(p))), layer = PLUGIN)
                val y = listPoint("y", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal(q))), layer = PLUGIN)
                val base = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, AuthorityOrder.NONE)
                base.cellPoison shouldNotBe null

                // (a) A `reset` at a higher layer.
                val z = listPoint("z", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal("floor2"))), layer = CONFIG)
                val withReset = ContainerCellComposer.resolveList(listOf(x, y, z), LAYERS, AuthorityOrder.NONE)
                withReset.cellPoison shouldBe null
                withReset.fold.elements.map { writtenValueKey(it.value) } shouldBe listOf(writtenValueKey(strVal("floor2")))

                // (b) An authority edge, by which `y` depends on `x`. Two ordered resets nest
                // (`docs/specs/composable-defaults-spec.md` §5.4).
                val authority = AuthorityOrder.reachability(mapOf(ContributorId("y") to setOf(ContributorId("x"))))
                val withAuthority = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, authority)
                withAuthority.cellPoison shouldBe null
                withAuthority.fold.elements.map { writtenValueKey(it.value) } shouldBe listOf(writtenValueKey(strVal(q)))

                // (c) Equal payloads.
                val y2 = listPoint("y", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal(p))), layer = PLUGIN)
                val withAgreement = ContainerCellComposer.resolveList(listOf(x, y2), LAYERS, AuthorityOrder.NONE)
                withAgreement.cellPoison shouldBe null
                withAgreement.fold.elements.map { writtenValueKey(it.value) } shouldBe listOf(writtenValueKey(strVal(p)))
            }
        }

        test("P3 XC5: prepend/prepend distinct payload poisons; escape (b) — higher-priority prepend frontmost") {
            checkAll(60, arbDistinctPair) { (p, q) ->
                val x = listPoint("x", ListDescriptor(prepend = listOf(strVal(p))), layer = PLUGIN)
                val y = listPoint("y", ListDescriptor(prepend = listOf(strVal(q))), layer = PLUGIN)
                val base = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, AuthorityOrder.NONE)
                base.cellPoison shouldNotBe null

                // An authority edge, by which `y` depends on `x`. See `docs/specs/composable-defaults-spec.md` §5.1
                // for the order of the prepends.
                val authority = AuthorityOrder.reachability(mapOf(ContributorId("y") to setOf(ContributorId("x"))))
                val withAuthority = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, authority)
                withAuthority.cellPoison shouldBe null
                withAuthority.fold.elements.map { writtenValueKey(it.value) } shouldBe
                    listOf(writtenValueKey(strVal(q)), writtenValueKey(strVal(p)))
            }
        }
    }

    context("P4 — XC8/XC9 no-escape carve-out") {
        test("P4 XC8 (comparable via layers): differing restricts poison; a higher reset does NOT dissolve it (XC9 conversion)") {
            checkAll(60, arbDistinctPair) { (p, q) ->
                val x = listPoint("x", ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(strVal(p))), layer = PLUGIN)
                val y = listPoint("y", ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(strVal(q))), layer = SETTINGS)
                val base = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, AuthorityOrder.NONE)
                base.cellPoison shouldNotBe null

                val z = listPoint("z", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal("floor"))), layer = CONFIG)
                val withReset = ContainerCellComposer.resolveList(listOf(x, y, z), LAYERS, AuthorityOrder.NONE)
                // The poison is the restrict collision, which takes precedence over the window inversion of the reset
                // (`docs/specs/composable-defaults-spec.md` §12.8).
                withReset.cellPoison shouldNotBe null
            }
        }

        test("P4 XC8 (comparable via authority): differing same-layer restricts poison; a higher reset does NOT dissolve it") {
            checkAll(60, arbDistinctPair) { (p, q) ->
                val x = listPoint("x", ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(strVal(p))), layer = PLUGIN)
                val y = listPoint("y", ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(strVal(q))), layer = PLUGIN)
                val authority = AuthorityOrder.reachability(mapOf(ContributorId("y") to setOf(ContributorId("x"))))
                val base = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, authority)
                base.cellPoison shouldNotBe null

                val z = listPoint("z", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal("floor"))), layer = CONFIG)
                val withReset = ContainerCellComposer.resolveList(listOf(x, y, z), LAYERS, authority)
                withReset.cellPoison shouldNotBe null
            }
        }

        test("P4 XC8 agreement exemption: identical restrict payloads are clean") {
            val x = listPoint("x", ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(strVal("p"))), layer = PLUGIN)
            val y = listPoint("y", ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(strVal("p"))), layer = SETTINGS)
            val result = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, AuthorityOrder.NONE)
            result.cellPoison shouldBe null
        }

        test("P4 XC9: a reset strictly above a differently-valued restrict poisons (no escape)") {
            checkAll(60, arbDistinctPair) { (p, q) ->
                val x = listPoint("x", ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(strVal(p))), layer = PLUGIN)
                val y = listPoint("y", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal(q))), layer = SETTINGS)
                val result = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, AuthorityOrder.NONE)
                result.cellPoison shouldNotBe null
            }
        }

        test("P4 clean seal: a restrict above a reset wins on priority (not a conflict)") {
            val x = listPoint("x", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal("r"))), layer = PLUGIN)
            val y = listPoint("y", ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(strVal("t"))), layer = SETTINGS)
            val result = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, AuthorityOrder.NONE)
            result.cellPoison shouldBe null
            result.fold.elements.map { writtenValueKey(it.value) } shouldBe listOf(writtenValueKey(strVal("t")))
        }

        test("P4 clean seal: two resets at different layers — the higher wins (not a conflict)") {
            val x = listPoint("x", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal("low"))), layer = PLUGIN)
            val y = listPoint("y", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal("high"))), layer = SETTINGS)
            val result = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, AuthorityOrder.NONE)
            result.cellPoison shouldBe null
            result.fold.elements.map { writtenValueKey(it.value) } shouldBe listOf(writtenValueKey(strVal("high")))
        }
    }

    context("P5 — map properties") {
        test("P5 XM2: disjoint keys commute cleanly") {
            val x = mapPoint("x", MapDescriptor(put = scalarPut("k1", "v")))
            val y = mapPoint("y", MapDescriptor(put = scalarPut("k2", "w")))
            val result = ContainerCellComposer.resolveMap(listOf(x, y), LAYERS, AuthorityOrder.NONE)
            result.cellPoison shouldBe null
            result.leafPoisons shouldBe emptyList()
            val keys = result.fold.entries.map { valueKey(it.key) }.toSet()
            keys shouldBe setOf(valueKey(mapKeyVal("k1")), valueKey(mapKeyVal("k2")))
        }

        test("P5 XM3 scalar: same-key incomparable puts poison only that key; fold stays intact; siblings compose") {
            checkAll(60, arbDistinctPair) { (v, w) ->
                val x = mapPoint("x", MapDescriptor(put = scalarPut("k1", v) + scalarPut("k3", "shared")))
                val y = mapPoint("y", MapDescriptor(put = scalarPut("k1", w) + scalarPut("k2", "disjoint")))
                val result = ContainerCellComposer.resolveMap(listOf(x, y), LAYERS, AuthorityOrder.NONE)
                result.cellPoison shouldBe null
                result.leafPoisons.map { it.path.poisonPathKey() } shouldBe listOf(listOf(valueKey(mapKeyVal("k1"))))
                val keys = result.fold.entries.map { valueKey(it.key) }.toSet()
                keys shouldBe setOf(valueKey(mapKeyVal("k1")), valueKey(mapKeyVal("k2")), valueKey(mapKeyVal("k3")))
            }
        }

        test("P5 XM3 record (B9.2 locality): only disagreeing leaves poison; agreeing leaves + siblings still compose") {
            checkAll(200, arbRecordLocalityCase) { case ->
                val xLeaves = case.agree.associateWith { "shared-$it" } + case.disagree.associateWith { "x-$it" }
                val yLeaves = case.agree.associateWith { "shared-$it" } + case.disagree.associateWith { "y-$it" }
                val x = mapPoint("x", MapDescriptor(put = listOf(recordPut("k", xLeaves))))
                val y = mapPoint("y", MapDescriptor(put = listOf(recordPut("k", yLeaves))))
                val z = mapPoint("z", MapDescriptor(put = scalarPut("sibling", "zval")))
                val result = ContainerCellComposer.resolveMap(listOf(x, y, z), LAYERS, AuthorityOrder.NONE)

                result.cellPoison shouldBe null
                val expectedPaths = case.disagree.map { listOf(valueKey(mapKeyVal("k")), it) }.toSet()
                result.leafPoisons.map { it.path.poisonPathKey() }.toSet() shouldBe expectedPaths

                val kEntry = result.fold.entries.first { valueKey(it.key) == valueKey(mapKeyVal("k")) }.value as MapValueFold.RecordMerge
                kEntry.leaves.map { it.first }.toSet() shouldBe (case.agree + case.disagree).toSet()

                result.fold.entries.any { valueKey(it.key) == valueKey(mapKeyVal("sibling")) } shouldBe true
            }
        }

        test("P5 XM1: identical puts from incomparable contributors agree; no leafPoisons") {
            val x = mapPoint("x", MapDescriptor(put = scalarPut("k1", "same")))
            val y = mapPoint("y", MapDescriptor(put = scalarPut("k1", "same")))
            val result = ContainerCellComposer.resolveMap(listOf(x, y), LAYERS, AuthorityOrder.NONE)
            result.cellPoison shouldBe null
            result.leafPoisons shouldBe emptyList()
            result.fold.entries.size shouldBe 1
        }
    }

    context("P5b — a mention struck by a valid directional remove must not leaf-conflict with a surviving mention") {
        // See `docs/specs/composable-defaults-spec.md` §12.12, and `scanKeyConflicts` in `ContainerCellComposer.kt`.

        test(
            "P5b (owner ruling 2026-07-31): a mention struck by a valid directional remove does not " +
                "leaf-conflict with a surviving mention",
        ) {
            // `a` puts `k1`, and `b`, which depends on `a`, removes it, so the `remove` strikes the mention of `a`.
            // `c`, incomparable to both, puts another value at `k1`, which the `remove` does not reach.
            val a = mapPoint("a", MapDescriptor(put = scalarPut("k1", "1")), layer = PLUGIN)
            val b = mapPoint("b", MapDescriptor(removeKeys = listOf(mapKeyVal("k1"))), layer = PLUGIN)
            val c = mapPoint("c", MapDescriptor(put = scalarPut("k1", "2")), layer = PLUGIN)
            val authority = AuthorityOrder.reachability(mapOf(ContributorId("b") to setOf(ContributorId("a"))))

            val result = ContainerCellComposer.resolveMap(listOf(a, b, c), LAYERS, authority)

            result.cellPoison shouldBe null
            result.leafPoisons shouldBe emptyList()
            result.fold.entries.map { valueKey(it.key) } shouldBe listOf(valueKey(mapKeyVal("k1")))
            val kEntry = result.fold.entries.single().value as MapValueFold.ScalarValue
            kEntry.value shouldBe strVal("2")
            result.fold.removed.map { valueKey(it.key) } shouldBe listOf(valueKey(mapKeyVal("k1")))
            result.fold.noopRemoves shouldBe emptyList()
        }

        test(
            "P5b guard: a NOOP remove (nothing struck — the remover is incomparable to every mentioner) " +
                "must NOT suppress a genuine leaf conflict",
        ) {
            // `a` and `c` put two values at `k1` and are incomparable. `b`, incomparable to both, removes `k1` and
            // reaches neither, so it strikes no mention.
            val a = mapPoint("a", MapDescriptor(put = scalarPut("k1", "1")), layer = PLUGIN)
            val b = mapPoint("b", MapDescriptor(removeKeys = listOf(mapKeyVal("k1"))), layer = PLUGIN)
            val c = mapPoint("c", MapDescriptor(put = scalarPut("k1", "2")), layer = PLUGIN)

            val result = ContainerCellComposer.resolveMap(listOf(a, b, c), LAYERS, AuthorityOrder.NONE)

            result.cellPoison shouldBe null
            result.leafPoisons.map { it.path.poisonPathKey() } shouldBe listOf(listOf(valueKey(mapKeyVal("k1"))))
            result.fold.noopRemoves.size shouldBe 1
        }
    }

    context("P6 — XC3 directionality") {
        // See `docs/specs/composable-defaults-spec.md` §12.7.

        test("P6: append vs. remove from incomparable same-level contributors — the remove no-ops, the element survives") {
            val x = listPoint("x", ListDescriptor(append = listOf(strVal("p"))), layer = PLUGIN)
            val y = listPoint("y", ListDescriptor(remove = listOf(strVal("p"))), layer = PLUGIN)
            val result = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, AuthorityOrder.NONE)

            result.cellPoison shouldBe null
            result.fold.elements.map { writtenValueKey(it.value) } shouldBe listOf(writtenValueKey(strVal("p")))
            result.fold.removed shouldBe emptyList()
            result.fold.noopRemoves.map { writtenValueKey(it.target) } shouldBe listOf(writtenValueKey(strVal("p")))
        }

        test("P6: identity-swap — the outcome is identical regardless of which literal identity plays which role") {
            val x = listPoint("x", ListDescriptor(append = listOf(strVal("p"))), layer = PLUGIN)
            val y = listPoint("y", ListDescriptor(remove = listOf(strVal("p"))), layer = PLUGIN)
            val original = ContainerCellComposer.resolveList(listOf(x, y), LAYERS, AuthorityOrder.NONE)

            val xRemoves = listPoint("x", ListDescriptor(remove = listOf(strVal("p"))), layer = PLUGIN)
            val yAppends = listPoint("y", ListDescriptor(append = listOf(strVal("p"))), layer = PLUGIN)
            val roleSwapped = ContainerCellComposer.resolveList(listOf(xRemoves, yAppends), LAYERS, AuthorityOrder.NONE)

            canonListCell(original) shouldBe canonListCell(roleSwapped)
            original.fold.elements.map { writtenValueKey(it.value) } shouldBe listOf(writtenValueKey(strVal("p")))
            roleSwapped.fold.elements.map { writtenValueKey(it.value) } shouldBe listOf(writtenValueKey(strVal("p")))
        }
    }

    context("P7 — determinism") {
        test("P7 list: resolveList is deterministic") {
            checkAll(200, arbListPointsBundle) { bundle ->
                ContainerCellComposer.resolveList(bundle.points, LAYERS, bundle.authority) shouldBe
                    ContainerCellComposer.resolveList(bundle.points, LAYERS, bundle.authority)
            }
        }

        test("P7 map: resolveMap is deterministic") {
            checkAll(200, arbMapPointsBundle) { bundle ->
                ContainerCellComposer.resolveMap(bundle.points, LAYERS, bundle.authority) shouldBe
                    ContainerCellComposer.resolveMap(bundle.points, LAYERS, bundle.authority)
            }
        }
    }
})
