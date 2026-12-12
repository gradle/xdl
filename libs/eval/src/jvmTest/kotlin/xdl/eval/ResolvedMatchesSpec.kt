package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

/** The compiled pattern of [ResolvedMatches], [ResolvedMatches.compiled]. */
class ResolvedMatchesSpec : FunSpec({

    test("compiled pattern does not affect data-class equality or hashCode") {
        val a = ResolvedMatches("[a-z][a-z0-9-]*")
        val b = ResolvedMatches("[a-z][a-z0-9-]*")
        a shouldBe b
        a.hashCode() shouldBe b.hashCode()
        a shouldNotBe ResolvedMatches("[A-Z]+")
    }

    test("compiled pattern is the compiled form of the source pattern") {
        val r = ResolvedMatches("[a-z][a-z0-9-]*")
        r.compiled.matches("groovy-core") shouldBe true
        r.compiled.matches("Uppercase") shouldBe false
    }
})
