package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.FoldingRange
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.schema.ParseResult as SchemaParseResult
import xdl.schema.Parser as SchemaParser
import xdl.text.SourceMap

/** The folding ranges that [FoldingRanges] reads from the brackets of the lexer's tokens, in both languages. */
class FoldingRangesSpec : FunSpec({

    fun xdls(text: String): List<FoldingRange> {
        val parsed = SchemaParser.parse("file:///s.xdls", text) as SchemaParseResult.Valid
        return FoldingRanges.forXdls(text, parsed.sourceMap)
    }

    fun xdl(text: String): List<FoldingRange> {
        val parsed = DataParser.parse("file:///s.xdl", text) as DataParseResult.Valid
        return FoldingRanges.forXdl(text, parsed.sourceMap)
    }

    test("xdls: nested decl bodies each fold from opener line to closer line") {
        val ranges = xdls("root T {\n  t {\n    foo: Int\n  }\n}\n")
        // The inner `t { … }` closes on line 3, then the root's body on line 4.
        ranges shouldBe listOf(FoldingRange(1, 3), FoldingRange(0, 4))
    }

    test("xdl: record blocks and list brackets both fold") {
        val ranges = xdl("javaLib {\n  deps [\n    :a\n    :b\n  ]\n}\n")
        ranges shouldBe listOf(FoldingRange(1, 4), FoldingRange(0, 5))
    }

    test("single-line block produces no fold") {
        xdls("record R { x: String }\n") shouldBe emptyList()
        xdl("javaLib { version 9 }\n") shouldBe emptyList()
    }

    test("a map block folds like any bracket region") {
        val ranges = xdl("cfg {\n  versions [\n    a: \"1\"\n    b: \"2\"\n  ]\n}\n")
        ranges shouldBe listOf(FoldingRange(1, 4), FoldingRange(0, 5))
    }

    test("brackets inside strings and comments are not treated as fold delimiters") {
        // The `{` in the string and the `}` in the comment are not brackets, and only `cfg { … }`, on lines 0 to 3,
        // folds.
        val ranges = xdl("cfg {\n  name \"a { b\"\n  // } not real\n}\n")
        ranges shouldBe listOf(FoldingRange(0, 3))
    }

    test("E7: a closer pops whatever opener is on top of the stack, even of the other kind") {
        // See `compute` in `FoldingRanges.kt`. The text does not parse, so the test builds its source map itself and
        // does not call the helpers above, which take a valid parse.
        //
        // The `}` closes first and pops the `[`, then the `]` pops the `{`.
        val text = "t {\n  items [\n    a\n  }\n]\n"
        val sourceMap = SourceMap.build(text)
        val ranges = FoldingRanges.forXdl(text, sourceMap)
        ranges shouldBe listOf(
            FoldingRange(1, 3), // the `[` of line 1, closed by the `}` of line 3
            FoldingRange(0, 4), // the `{` of line 0, closed by the `]` of line 4
        )
    }
})
