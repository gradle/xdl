package xdl.eval

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.set
import io.kotest.property.checkAll
import kotlin.random.Random

/** The key of a trait-headed rule, [ScopeKey.Trait], and its [TraitMembers]; see [ScopeKey.Trait] for the rule. */
class TraitIntersectionKeySpec : FunSpec({

    fun q(text: String) = QName(text.split("."))

    val arbQName = Arb.bind(Arb.element("a", "b", "c"), Arb.element("Dup", "Named", "Tagged", "X")) { p, n ->
        QName(listOf(p, n))
    }

    test("a repeated trait is an internal error, not a key") {
        shouldThrow<IllegalArgumentException> { TraitMembers.of(q("a.Dup"), q("b.Named"), q("a.Dup")) }
            .message shouldContain "internal error: trait 'a.Dup' is repeated"
    }

    test("the members keep the order they were written in, and the label reads it") {
        TraitMembers.of(q("b.Named"), q("a.Dup")).qnames shouldBe listOf(q("b.Named"), q("a.Dup"))
        renderScopeLabel(ScopeKey.Trait(TraitMembers.of(q("b.Named"), q("a.Dup")))) shouldBe "trait Named & Dup"
        renderScopeLabel(ScopeKey.Trait(TraitMembers.of(q("a.Dup"), q("b.Named")))) shouldBe "trait Dup & Named"
    }

    test("different member sets are different keys") {
        ScopeKey.Trait(TraitMembers.of(q("a.Dup"))) shouldNotBe ScopeKey.Trait(TraitMembers.of(q("a.Dup"), q("b.Dup")))
        ScopeKey.Trait(TraitMembers.of(q("a.Dup"))) shouldNotBe ScopeKey.Trait(TraitMembers.of(q("b.Dup")))
        ScopeKey.Trait(TraitMembers.of(q("a.Dup"))) shouldNotBe ScopeKey.Record(q("a.Dup"))
    }

    test("a permutation is the same key with the same hash, spelled in its own order") {
        checkAll(500, Arb.set(arbQName, 1..5), Arb.long()) { members, seed ->
            val written = members.toList()
            val permuted = written.shuffled(Random(seed))
            val key = ScopeKey.Trait(TraitMembers.of(written))
            val other = ScopeKey.Trait(TraitMembers.of(permuted))

            key shouldBe other
            other shouldBe key
            key.hashCode() shouldBe other.hashCode()
            key.hashCode() shouldBe members.hashCode()
            other.members.qnames shouldBe permuted
            (key.members == other.members) shouldBe (written == permuted)
        }
    }
})
