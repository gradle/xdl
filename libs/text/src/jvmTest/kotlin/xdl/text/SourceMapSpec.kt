package xdl.text

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The clamping of [SourceMap.offsetOf] at each edge of a small source, and its inverse relation with
 * [SourceMap.resolve]. Also the line table [SourceMap.build] derives from the newlines, for an empty source and
 * a source with no newline too.
 */
class SourceMapSpec : FunSpec({

    // Three lines of two characters: line 1 starts at 0, line 2 at 3, line 3 at 6, with no trailing newline.
    val source = "ab\ncd\nef"
    val sm = SourceMap.build(source)

    test("offsetOf — first line, first column maps to offset 0") {
        sm.offsetOf(1, 1) shouldBe 0
    }

    test("offsetOf — mid-line offset on first line") {
        sm.offsetOf(1, 2) shouldBe 1
    }

    test("offsetOf — first column of subsequent line") {
        sm.offsetOf(2, 1) shouldBe 3
        sm.offsetOf(3, 1) shouldBe 6
    }

    test("offsetOf — column past end of line clamps to next line start") {
        sm.offsetOf(1, 99) shouldBe 3
        sm.offsetOf(2, 99) shouldBe 6
    }

    test("offsetOf — column past end of last line clamps to sourceLength") {
        sm.offsetOf(3, 99) shouldBe source.length
    }

    test("offsetOf — line past last line clamps to sourceLength") {
        sm.offsetOf(99, 1) shouldBe source.length
    }

    test("offsetOf — line below 1 clamps to 0") {
        sm.offsetOf(0, 5) shouldBe 0
        sm.offsetOf(-3, 5) shouldBe 0
    }

    test("offsetOf — column below 1 clamps to start of line") {
        sm.offsetOf(2, 0) shouldBe 3
        sm.offsetOf(2, -5) shouldBe 3
    }

    test("offsetOf is the inverse of resolve for every valid offset") {
        for (offset in 0..source.length) {
            val loc = sm.resolve(offset)
            sm.offsetOf(loc.line, loc.column) shouldBe offset
        }
    }

    test("resolve(offsetOf(line, column)) round-trips for in-range coordinates") {
        for ((line, max) in listOf(1 to 2, 2 to 2, 3 to 2)) {
            for (col in 1..max) {
                val offset = sm.offsetOf(line, col)
                sm.resolve(offset) shouldBe SourceLocation(line, col)
            }
        }
    }

    test("offsetOf on empty source maps everything to 0") {
        val empty = SourceMap.build("")
        empty.offsetOf(1, 1) shouldBe 0
        empty.offsetOf(99, 99) shouldBe 0
        empty.offsetOf(0, 0) shouldBe 0
    }

    test("offsetOf treats trailing newline as a real line start") {
        val withNl = SourceMap.build("a\n")
        withNl.offsetOf(2, 1) shouldBe 2
        withNl.offsetOf(2, 99) shouldBe 2
    }

    test("build treats consecutive newlines as separate line starts") {
        val sm = SourceMap.build("\n\n\n")
        sm.resolve(0) shouldBe SourceLocation(1, 1)
        sm.resolve(1) shouldBe SourceLocation(2, 1)
        sm.resolve(2) shouldBe SourceLocation(3, 1)
        sm.resolve(3) shouldBe SourceLocation(4, 1)
    }

    test("build handles a long single line with no newlines") {
        val sm = SourceMap.build("x".repeat(100))
        sm.resolve(0) shouldBe SourceLocation(1, 1)
        sm.resolve(50) shouldBe SourceLocation(1, 51)
        sm.resolve(100) shouldBe SourceLocation(1, 101)
    }
})
