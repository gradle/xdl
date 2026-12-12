package xdl.format

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** The layout of a [Doc] by [render]. */
class DocSpec : FunSpec({

    test("text concatenation produces a single line") {
        render(text("hello") + text(" ") + text("world")) shouldBe "hello world"
    }

    test("hard line breaks with indent") {
        val doc = text("a") + nest(2, line + text("b") + line + text("c"))
        render(doc) shouldBe "a\n  b\n  c"
    }

    test("softline collapses to a space when group fits") {
        val doc = group(text("a") + softline + text("b"))
        render(doc, width = 80) shouldBe "a b"
    }

    test("softline becomes a newline when group doesn't fit") {
        val doc = group(text("aaa") + softline + text("bbb"))
        render(doc, width = 5) shouldBe "aaa\nbbb"
    }

    test("group decision propagates to all softlines inside") {
        val doc = group(text("a") + softline + text("b") + softline + text("c"))
        render(doc, width = 80) shouldBe "a b c"
        render(doc, width = 3) shouldBe "a\nb\nc"
    }

    test("nested group uses its own width budget") {
        val outer = group(text("[") + nest(2, softline + group(text("a") + softline + text("b"))) + softline + text("]"))
        // TODO: Render it also at a width where the outer group breaks and the inner one fits, such as 5. Assert `[`,
        // `  a b` and `]` there, on three lines. Today the test renders it only at 80, where every group fits.
        render(outer, width = 80) shouldBe "[ a b ]"
    }

    test("nest applies to soft-break newlines too") {
        val doc = text("[") + nest(2, softline + text("x") + softline + text("y")) + softline + text("]")
        render(group(doc), width = 5) shouldBe "[\n  x\n  y\n]"
    }

    test("empty doc renders as empty string") {
        render(Doc.Empty) shouldBe ""
    }

    test("plus is empty-doc-aware (no leftover concat with empty)") {
        val a: Doc = Doc.Empty
        val b = text("x")
        (a + b) shouldBe b
        (b + a) shouldBe b
    }

    test("join concatenates with separator between adjacent items") {
        val parts = listOf(text("a"), text("b"), text("c"))
        render(join(parts, text(", "))) shouldBe "a, b, c"
    }

    test("join with empty list returns empty doc") {
        join(emptyList(), text(", ")) shouldBe Doc.Empty
    }

    test("Text rejects embedded newlines") {
        shouldThrow<IllegalArgumentException> { text("a\nb") }
    }

    test("forced Line ignores group-flat decision") {
        val doc = group(text("a") + line + text("b"))
        render(doc, width = 80) shouldBe "a\nb"
    }

    test("softbreak is empty when group fits") {
        val doc = group(text("a") + softbreak + text("b"))
        render(doc, width = 80) shouldBe "ab"
    }

    test("softbreak becomes a newline+indent when group breaks") {
        val doc = group(text("[") + nest(2, softbreak + text("a") + softbreak + text("b")) + softbreak + text("]"))
        render(doc, width = 3) shouldBe "[\n  a\n  b\n]"
    }

    test("flatAlt picks the flat side when group fits") {
        val doc = group(text("[") + flatAlt(text("flat"), text("BROKEN")) + text("]"))
        render(doc, width = 80) shouldBe "[flat]"
    }

    test("flatAlt picks the broken side when group breaks") {
        val doc = group(text("[") + softline + flatAlt(text("flat"), text("BROKEN")) + softline + text("]"))
        render(doc, width = 4) shouldBe "[\nBROKEN\n]"
    }

    test("trailing-comma idiom: comma only in broken mode") {
        val items = listOf(text("a"), text("b"), text("c"))
        val sep = text(",") + softline
        val trailing = flatAlt(Doc.Empty, text(","))
        val doc = group(text("[") + nest(2, softbreak + join(items, sep) + trailing) + softbreak + text("]"))
        render(doc, width = 80) shouldBe "[a, b, c]"
        render(doc, width = 5) shouldBe "[\n  a,\n  b,\n  c,\n]"
    }
})
