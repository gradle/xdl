package xdl.format

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** The format of a raw string (`r"…"`) that spans lines, which the printers write as a [Doc.Verbatim]. */
class RawStringNewlineSpec : FunSpec({

    test("a multi-line raw string in xdl round-trips, newline preserved") {
        val src = "t {\n  path r\"a\nb\"\n}\n"
        Formatter.format(src, Formatter.Language.Xdl) shouldBe src
    }

    test("a multi-line raw string in xdls round-trips, newline preserved") {
        val src = "root T {\n  t {\n    path: String = r\"a\nb\"\n  }\n}\n"
        Formatter.format(src, Formatter.Language.Xdls) shouldBe src
    }

    test("trailing whitespace INSIDE a multi-line raw string is preserved exactly") {
        // See `breakLine` in `Renderer.kt`.
        val src = "t {\n  path r\"a   \nb\"\n}\n"
        Formatter.format(src, Formatter.Language.Xdl) shouldBe src
    }

    test("the record around a multi-line raw string is still reformatted (indentation normalized)") {
        val messy = "t {\n        path r\"a\nb\"\n}\n"
        Formatter.format(messy, Formatter.Language.Xdl) shouldBe "t {\n  path r\"a\nb\"\n}\n"
    }

    test("a single-line record holding a multi-line raw string stays inline (newline is inside the value)") {
        val src = "t { path r\"a\nb\" }\n"
        Formatter.format(src, Formatter.Language.Xdl) shouldBe src
    }

    test("a width-fitting list containing a multi-line raw string is forced multi-line and is idempotent") {
        // See `fits` in `Renderer.kt`.
        val src = "t {\n  xs [r\"a\nb\"]\n}\n"
        val once = Formatter.format(src, Formatter.Language.Xdl)
        once shouldContain "xs [\n"
        once shouldContain "r\"a\nb\""
        Formatter.format(once, Formatter.Language.Xdl) shouldBe once
    }

    test("formatting a multi-line raw string is idempotent") {
        for ((src, lang) in listOf(
            "t {\n  path r\"a   \nb\"\n}\n" to Formatter.Language.Xdl,
            "t { path r\"a\nb\" }\n" to Formatter.Language.Xdl,
            "root T {\n  t {\n    p: String = r\"x\ny\nz\"\n  }\n}\n" to Formatter.Language.Xdls,
        )) {
            val once = Formatter.format(src, lang)
            Formatter.format(once, lang) shouldBe once
        }
    }
})
