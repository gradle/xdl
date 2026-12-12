package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The authority order of a dependency graph ([AuthorityOrder.reachability]) and the witness of a cycle
 * ([AuthorityOrder.findCycle]), over graphs with a cycle and without one.
 */
class AuthorityOrderSpec : FunSpec({

    fun id(s: String) = ContributorId(s)

    test("reachability orders by transitive dependency (A depends on B ⇒ A above B)") {
        val order = AuthorityOrder.reachability(mapOf(id("a") to setOf(id("base"))))
        order.compare(id("a"), id("base")) shouldBe Authority.ABOVE
        order.compare(id("base"), id("a")) shouldBe Authority.BELOW
    }

    test("peers are incomparable; reachability is transitive (the convention diamond)") {
        val order = AuthorityOrder.reachability(
            mapOf(id("conv") to setOf(id("a"), id("b")), id("a") to setOf(id("base")), id("b") to setOf(id("base"))),
        )
        order.compare(id("a"), id("b")) shouldBe Authority.INCOMPARABLE
        order.compare(id("conv"), id("base")) shouldBe Authority.ABOVE
    }

    test("a cycle is cycle-SAFE and its members compare as peers (no StackOverflow, antisymmetry restored)") {
        val order = AuthorityOrder.reachability(mapOf(id("a") to setOf(id("b")), id("b") to setOf(id("a"))))
        order.compare(id("a"), id("b")) shouldBe Authority.INCOMPARABLE
        order.compare(id("b"), id("a")) shouldBe Authority.INCOMPARABLE
    }

    test("a node outside a cycle still orders against the cycle's members") {
        val order = AuthorityOrder.reachability(
            mapOf(id("top") to setOf(id("a")), id("a") to setOf(id("b")), id("b") to setOf(id("a"))),
        )
        order.compare(id("top"), id("a")) shouldBe Authority.ABOVE
        order.compare(id("top"), id("b")) shouldBe Authority.ABOVE // transitive through the cycle
        order.compare(id("a"), id("b")) shouldBe Authority.INCOMPARABLE
    }

    test("findCycle returns a witness path closing the loop; null on a DAG") {
        AuthorityOrder.findCycle(mapOf(id("a") to setOf(id("b")), id("b") to setOf(id("a")))) shouldBe
            listOf(id("a"), id("b"), id("a"))
        AuthorityOrder.findCycle(mapOf(id("a") to setOf(id("base")), id("b") to setOf(id("base")))) shouldBe null
    }
})
