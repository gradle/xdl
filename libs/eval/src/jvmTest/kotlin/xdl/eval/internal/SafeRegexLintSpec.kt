package xdl.eval.internal

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.eval.EffectivePrimitive
import xdl.eval.PrimitiveKind
import xdl.eval.PrimitiveValue
import xdl.eval.ResolvedMatches
import xdl.eval.ResolvedPrimitive

/**
 * The two defenses against a pattern whose match takes a time that grows fast with the input
 * (`docs/specs/schema-registry.md` §6.2 and §6.3). They are [SafeRegexLint.problem] and the cap on the input of a
 * match, [MAX_MATCH_INPUT_LENGTH]. This spec checks them outside the registry build that the golden scenarios run.
 */
class SafeRegexLintSpec : FunSpec({

    test("rejects nested unbounded quantifiers (star height >= 2)") {
        val nested = listOf(
            "(a+)+", "(a*)*", "(a+)*", "(a*)+",
            "([a-z]+)*", "(\\d+)+", "(.*)*", "(\\w+)*",
            "(a+)+\$", "(a+)+!", "((a+))+", "(a|bc(d+)+)*",
        )
        for (pattern in nested) {
            withClue(pattern) {
                SafeRegexLint.problem(pattern) shouldBe SafeRegexLint.NESTED_QUANTIFIER
            }
        }
    }

    test("rejects quantified alternations whose branches overlap") {
        val overlapping = listOf("(a|a)*", "(a|ab)+", "(.|a)+", "(ab|ac)*", "([0-9]|[0-9a-f])+")
        for (pattern in overlapping) {
            withClue(pattern) {
                SafeRegexLint.problem(pattern) shouldBe SafeRegexLint.OVERLAPPING_ALTERNATION
            }
        }
    }

    test("rejects an unbounded quantifier over a possibly-empty group") {
        val nullable = listOf("(a?)*", "(a|)+", "(a?b?)*")
        for (pattern in nullable) {
            withClue(pattern) {
                SafeRegexLint.problem(pattern) shouldBe SafeRegexLint.NULLABLE_QUANTIFIED
            }
        }
    }

    test("rejects an over-deep pattern rather than accepting it unverified") {
        val deep = "(".repeat(200) + "a" + ")".repeat(200)
        SafeRegexLint.problem(deep) shouldBe SafeRegexLint.TOO_DEEP
    }

    test("accepts common benign patterns (no false-positive regression)") {
        val benign = listOf(
            "[a-z][a-z0-9-]*",                 // the pattern of `PackageName` in `refinements.yaml`
            "[A-Za-z_][A-Za-z0-9_]*",          // an identifier
            "\\d{4}-\\d{2}-\\d{2}",            // a date
            "(foo|bar)+",                      // a group of disjoint alternatives under `+`
            "(ab)+",                           // a group with no inner quantifier
            // TODO: Move `(a|b|c)*` to the rejected patterns if the fix of the TODO of `SafeRegexLint` rejects it.
            // Today `SafeRegexLint` accepts it, and on JDK 17 its match against 4,000 `a` overflows the stack, under
            // the cap.
            "(a|b|c)*",                        // an alternation of distinct characters
            "https?://.*",                     // a bounded `?` and one unbounded `.*`
            "a+b+c+",                          // several unbounded quantifiers, one after the other
            "(a+)?",                           // a bounded `?` over an unbounded quantifier
            "^[A-Z]",                          // the pattern of `CapStart` in `refinements.yaml`
        )
        for (pattern in benign) {
            withClue(pattern) {
                SafeRegexLint.problem(pattern) shouldBe null
            }
        }
    }

    context("match-time input-length bound") {
        val over = EffectivePrimitive(
            PrimitiveValue.Str("a".repeat(MAX_MATCH_INPUT_LENGTH + 1)),
            ResolvedPrimitive(PrimitiveKind.String), 0, 0,
        )
        val under = EffectivePrimitive(
            PrimitiveValue.Str("a".repeat(16)),
            ResolvedPrimitive(PrimitiveKind.String), 0, 0,
        )
        // Only the cap can make the result false, since `.*` matches any input.
        val matchAny = ResolvedMatches(".*")

        test("an over-cap input is a refinement violation, not a match") {
            RefinementChecker.satisfies(over, matchAny) shouldBe false
        }

        test("an in-bounds input still matches") {
            RefinementChecker.satisfies(under, matchAny) shouldBe true
        }
    }
})
