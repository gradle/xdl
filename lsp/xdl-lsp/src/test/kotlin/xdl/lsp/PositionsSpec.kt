package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.Codepoint
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.printableAscii
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import org.eclipse.lsp4j.Position
import xdl.text.SourceMap

/**
 * [Positions.rangeFor] over every `Int` offset, which it clamps into the text, and the round trip of
 * [SourceMap.resolve] and [SourceMap.offsetOf] within the text.
 */
class PositionsSpec : FunSpec({

    test("rangeFor clamps a start offset past end-of-file instead of throwing") {
        val sm = SourceMap.build("a\nbb")
        val range = Positions.rangeFor(100, 200, sm)
        // The text is 4 characters long, and offset 4 is line 1, character 2, after the last `b`.
        range.start shouldBe Position(1, 2)
        range.end shouldBe Position(1, 2)
    }

    test("rangeFor clamps a negative start offset to document start") {
        val sm = SourceMap.build("a\nbb")
        val range = Positions.rangeFor(-5, 2, sm)
        range.start shouldBe Position(0, 0)
        range.end shouldBe Positions.toLspPosition(sm.resolve(2))
    }

    test("rangeFor keeps end at-or-after start when endLoc < loc") {
        val sm = SourceMap.build("a\nbb")
        val range = Positions.rangeFor(3, 1, sm)
        val expected = Positions.toLspPosition(sm.resolve(3))
        range.start shouldBe expected
        range.end shouldBe expected
    }

    // The fragments are joined with newlines, so that a text has several entries in the line table of `SourceMap`.
    val textArb: Arb<String> =
        Arb.list(Arb.string(0..8, Codepoint.printableAscii()), 0..8).map { it.joinToString("\n") }
    val offsetArb: Arb<Int> = Arb.int(-10_000..10_000)

    test("rangeFor is total for any (loc, endLoc) against any text") {
        checkAll(300, textArb, offsetArb, offsetArb) { text, loc, endLoc ->
            val sm = SourceMap.build(text)
            val range = Positions.rangeFor(loc, endLoc, sm)
            val ordered = compareValuesBy(range.start, range.end, { it.line }, { it.character }) <= 0
            ordered shouldBe true
        }
    }

    test("resolve/offsetOf round-trip for in-range offsets") {
        checkAll(300, textArb, Arb.int(0..2000)) { text, rawLoc ->
            val sm = SourceMap.build(text)
            val loc = rawLoc.coerceAtMost(text.length)
            val resolved = sm.resolve(loc)
            sm.offsetOf(resolved.line, resolved.column) shouldBe loc
        }
    }
})
