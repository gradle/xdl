package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.eval.DiagnosticEscapes
import xdl.eval.ListDescriptor
import xdl.eval.MapDescriptor
import xdl.eval.MapValueContribution
import xdl.eval.PoisonContributor
import xdl.eval.SeedOp

/**
 * The data that a container poison carries beside its message (`docs/specs/composable-defaults-spec.md` §14),
 * [PoisonContributor.valueLiteral] and [xdl.eval.ContainerPoison.escapes], as [ContainerCellComposer] fills them. The
 * tests build the points with [listPoint] and [mapPoint], with no parse and no registry.
 */
class ContainerCellComposerSpec : FunSpec({

    val layers = Layers.single(PLUGIN)
    val authority = AuthorityOrder.NONE

    fun contributors(poison: xdl.eval.ContainerPoison?): Map<String, PoisonContributor> =
        (poison ?: error("expected a poisoned cell")).contributors.associateBy { it.label }

    context("PoisonContributor.valueLiteral") {
        test("resolveList: a bare-literal seed conflict fills the pure-seed side's literal, leaves the op-record side null") {
            val bare = listPoint("pluginA", ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal("x"), strVal("y"))))
            val opRecord = listPoint(
                "pluginB",
                // A seed with an `append`, which conflicts on its seed and is not a lone seed.
                ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal("z")), append = listOf(strVal("w"))),
            )

            val cell = ContainerCellComposer.resolveList(listOf(bare, opRecord), layers, authority)

            val byId = contributors(cell.cellPoison)
            byId.getValue("pluginA").valueLiteral shouldBe "[\"x\", \"y\"]"
            byId.getValue("pluginB").valueLiteral shouldBe null
        }

        test("resolveList: an explicit '{ reset [...] }' contribution is NOT a bare literal — its literal stays null") {
            val bare = listPoint("pluginA", ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal("x"))))
            val reset = listPoint("pluginB", ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strVal("y"))))

            val cell = ContainerCellComposer.resolveList(listOf(bare, reset), layers, authority)

            val byId = contributors(cell.cellPoison)
            byId.getValue("pluginA").valueLiteral shouldBe "[\"x\"]"
            byId.getValue("pluginB").valueLiteral shouldBe null
        }

        test("resolveMap: a bare-literal seed conflict fills the pure-seed side's literal, leaves the put-carrying side null") {
            val bare = mapPoint(
                "pluginA",
                MapDescriptor(seed = SeedOp.SEED, seedEntries = scalarPut("k1", "v1")),
            )
            val opRecord = mapPoint(
                "pluginB",
                MapDescriptor(seed = SeedOp.SEED, seedEntries = scalarPut("k1", "v2"), put = scalarPut("k2", "v3")),
            )

            val cell = ContainerCellComposer.resolveMap(listOf(bare, opRecord), layers, authority)

            val byId = contributors(cell.cellPoison)
            byId.getValue("pluginA").valueLiteral shouldBe "[\"k1\": \"v1\"]"
            byId.getValue("pluginB").valueLiteral shouldBe null
        }

        test("resolveMap: a per-(key,leaf) poison fills a scalar contribution's literal via poisonFromKeyValue") {
            val a = mapPoint("pluginA", MapDescriptor(put = listOf(mapKeyVal("k") to MapValueContribution.Scalar(strVal("a-value")))))
            val b = mapPoint("pluginB", MapDescriptor(put = listOf(mapKeyVal("k") to MapValueContribution.Scalar(strVal("b-value")))))

            val cell = ContainerCellComposer.resolveMap(listOf(a, b), layers, authority)

            cell.cellPoison shouldBe null
            cell.leafPoisons.size shouldBe 1
            val byId = cell.leafPoisons.single().poison.contributors.associateBy { it.label.substringBefore(" = ") }
            byId.getValue("pluginA").valueLiteral shouldBe "\"a-value\""
            byId.getValue("pluginB").valueLiteral shouldBe "\"b-value\""
        }
    }

    context("ContainerPoison.escapes") {
        // See `detailFor` in `ContainerCellComposer.kt`.

        test("resolveList: a cross-contributor SAME-PLANE (sticky) conflict names reset-above, authority-edge, AND opposite-plane") {
            val a = listPoint("pluginA", ListDescriptor(append = listOf(strVal("x"))))
            val b = listPoint("pluginB", ListDescriptor(append = listOf(strVal("y"))))

            val cell = ContainerCellComposer.resolveList(listOf(a, b), layers, authority)

            cell.cellPoison!!.escapes shouldBe listOf(
                DiagnosticEscapes.RESET_ABOVE, DiagnosticEscapes.AUTHORITY_EDGE, DiagnosticEscapes.OPPOSITE_PLANE,
            )
        }

        test("resolveList: a cross-contributor SEED conflict names only reset-above and authority-edge (no opposite-plane)") {
            val a = listPoint("pluginA", ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal("x"))))
            val b = listPoint("pluginB", ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal("y"))))

            val cell = ContainerCellComposer.resolveList(listOf(a, b), layers, authority)

            cell.cellPoison!!.escapes shouldBe listOf(DiagnosticEscapes.RESET_ABOVE, DiagnosticEscapes.AUTHORITY_EDGE)
        }

        test("resolveList: a SAME-CONTRIBUTOR same-specificity tie names only specificity-rank") {
            // TODO: Expect `RESET_ABOVE` beside `SPECIFICITY_RANK` when `detailFor` in `ContainerCellComposer.kt` names
            // every escape of a tie. Today it names only the rank.
            val a = listPoint("pluginA", ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal("x"))), rank = 0)
            val b = listPoint("pluginA", ListDescriptor(seed = SeedOp.SEED, seedElements = listOf(strVal("y"))), rank = 0)

            val cell = ContainerCellComposer.resolveList(listOf(a, b), layers, authority)

            cell.cellPoison!!.escapes shouldBe listOf(DiagnosticEscapes.SPECIFICITY_RANK)
        }

        test("resolveList: a comparable-restrict COLLISION (XC8) names NO escapes (a structural conflict, not one of the spec's escapes)") {
            val lower = listPoint("pluginA", ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(strVal("x"))), rank = 1)
            val higher = listPoint("pluginA", ListDescriptor(seed = SeedOp.RESTRICT, seedElements = listOf(strVal("y"))), rank = 0)

            val cell = ContainerCellComposer.resolveList(listOf(lower, higher), layers, authority)

            cell.cellPoison!!.escapes shouldBe emptyList()
        }

        test("resolveMap: a per-(key,leaf) STICKY poison (nested list plane) also carries opposite-plane") {
            val a = mapPoint(
                "pluginA",
                MapDescriptor(put = listOf(mapKeyVal("k") to MapValueContribution.NestedList(ListDescriptor(append = listOf(strVal("x")))))),
            )
            val b = mapPoint(
                "pluginB",
                MapDescriptor(put = listOf(mapKeyVal("k") to MapValueContribution.NestedList(ListDescriptor(append = listOf(strVal("y")))))),
            )

            val cell = ContainerCellComposer.resolveMap(listOf(a, b), layers, authority)

            cell.leafPoisons.single().poison.escapes shouldBe listOf(
                DiagnosticEscapes.RESET_ABOVE, DiagnosticEscapes.AUTHORITY_EDGE, DiagnosticEscapes.OPPOSITE_PLANE,
            )
        }
    }
})
