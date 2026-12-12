package xdl.schema

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The nesting limit of the parser, [ParserImpl.MAX_NESTING_DEPTH], on nested list types. The tests at the limit and
 * one past it catch an off-by-one in `nested`, which the test of a deep nesting does not.
 *
 * Deliberate: these are Kotlin tests and not golden scenarios, because the limit is the Kotlin parser's and not a
 * rule of the language. Other modules read the valid golden scenarios as sources of the language.
 */
class ParserLimitsSpec : FunSpec({

    test("deeply nested list types fail with a located error instead of StackOverflowError") {
        // TODO: Assert the location of the error, the first `[` past `MAX_NESTING_DEPTH`. Today the test asserts only
        // the count and the message.
        val result = Parser.parse("schema", nestedListAlias(depth = 50_000))
        check(result is ParseResult.Invalid) { "expected Invalid, got $result" }
        result.errors.size shouldBe 1
        result.errors.first().message shouldBe "nesting too deep"
    }

    test("nesting of list types at exactly the maximum depth parses without error") {
        val result = Parser.parse("schema", nestedListAlias(ParserImpl.MAX_NESTING_DEPTH))
        check(result is ParseResult.Valid) { "expected Valid, got $result" }
    }

    test("nesting of list types one level past the maximum depth fails with a single located error") {
        // TODO: Assert the location of the error, the first `[` past `MAX_NESTING_DEPTH`. Today the test asserts only
        // the count and the message.
        val result = Parser.parse("schema", nestedListAlias(ParserImpl.MAX_NESTING_DEPTH + 1))
        check(result is ParseResult.Invalid) { "expected Invalid, got $result" }
        result.errors.size shouldBe 1
        result.errors.first().message shouldBe "nesting too deep"
    }

    test("many sibling list-typed properties parse fine — depth counter decrements, no false positive") {
        val count = 1000
        val sb = StringBuilder("record R {\n")
        for (i in 0 until count) sb.append("  p$i: [Int]\n")
        sb.append("}\n")
        val result = Parser.parse("schema", sb.toString())
        check(result is ParseResult.Valid) { "expected Valid, got $result" }
    }
})

private fun nestedListAlias(depth: Int): String = "type X = " + "[".repeat(depth) + "Int" + "]".repeat(depth) + "\n"
