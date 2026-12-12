package xdl.data

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The nesting limit of the parser, [ParserImpl.MAX_NESTING_DEPTH], on nested lists and on nested anonymous records.
 * The tests at the limit and one past it catch an off-by-one in `nested`, which the tests of a deep nesting do not.
 *
 * Deliberate: these are Kotlin tests and not golden scenarios, because the limit is the Kotlin parser's and not a
 * rule of the language. Other modules read the valid golden scenarios as sources of the language.
 */
class ParserLimitsSpec : FunSpec({

    test("deeply nested lists fail with a located error instead of StackOverflowError") {
        // TODO: Assert the location of the error, the first `[` past `MAX_NESTING_DEPTH`. Today the test asserts only
        // the count and the message.
        val result = Parser.parse("config", nestedLists(depth = 50_000))
        check(result is ParseResult.Invalid) { "expected Invalid, got $result" }
        result.errors.size shouldBe 1
        result.errors.first().message shouldBe "nesting too deep"
    }

    test("deeply nested anonymous records fail with a located error instead of StackOverflowError") {
        // TODO: Assert the location of the error, the `{` of the first record past `MAX_NESTING_DEPTH`. Today the test
        // asserts only the count and the message.
        val result = Parser.parse("config", nestedRecords(depth = 50_000))
        check(result is ParseResult.Invalid) { "expected Invalid, got $result" }
        result.errors.size shouldBe 1
        result.errors.first().message shouldBe "nesting too deep"
    }

    context("the exact boundary") {
        test("nesting of lists at exactly the maximum depth parses without error") {
            val result = Parser.parse("config", nestedLists(ParserImpl.MAX_NESTING_DEPTH))
            check(result is ParseResult.Valid) { "expected Valid, got $result" }
        }

        test("nesting of lists one level past the maximum depth fails with a single located error") {
            // TODO: Assert the location of the error, the first `[` past `MAX_NESTING_DEPTH`. Today the test asserts
            // only the count and the message.
            val result = Parser.parse("config", nestedLists(ParserImpl.MAX_NESTING_DEPTH + 1))
            check(result is ParseResult.Invalid) { "expected Invalid, got $result" }
            result.errors.size shouldBe 1
            result.errors.first().message shouldBe "nesting too deep"
        }

        test("nesting of anonymous records at exactly the maximum depth parses without error") {
            val result = Parser.parse("config", nestedRecords(ParserImpl.MAX_NESTING_DEPTH))
            check(result is ParseResult.Valid) { "expected Valid, got $result" }
        }

        test("nesting of anonymous records one level past the maximum depth fails with a single located error") {
            // TODO: Assert the location of the error, the `{` of the first record past `MAX_NESTING_DEPTH`. Today the
            // test asserts only the count and the message.
            val result = Parser.parse("config", nestedRecords(ParserImpl.MAX_NESTING_DEPTH + 1))
            check(result is ParseResult.Invalid) { "expected Invalid, got $result" }
            result.errors.size shouldBe 1
            result.errors.first().message shouldBe "nesting too deep"
        }
    }

    test("many sibling containers parse fine — depth counter decrements, no false positive") {
        val count = 1000
        val sb = StringBuilder("foo {\n")
        for (i in 0 until count) sb.append("  p$i [1]\n")
        sb.append("}\n")
        val result = Parser.parse("config", sb.toString())
        check(result is ParseResult.Valid) { "expected Valid, got $result" }
    }
})

private fun nestedLists(depth: Int): String = "foo {\n  x " + "[".repeat(depth) + "1" + "]".repeat(depth) + "\n}\n"

private fun nestedRecords(depth: Int): String = "foo {\n" + "  p {\n".repeat(depth) + "}\n".repeat(depth) + "}\n"
