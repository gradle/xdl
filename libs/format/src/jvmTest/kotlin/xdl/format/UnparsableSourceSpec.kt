package xdl.format

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * The results of [Formatter.format] and [Formatter.formatOrFailure] for a source that does not parse
 * (`docs/specs/canonical-format.md` §1.1), and of [Formatter.formatOrFailure] for a source that parses.
 */
class UnparsableSourceSpec : FunSpec({

    context("format") {

        test("returns a configuration that does not parse unchanged") {
            val src = "javaLib {version 17  \n"
            Formatter.format(src, Formatter.Language.Xdl) shouldBe src
        }

        test("returns a schema that does not parse unchanged") {
            val src = "record A {\n  x: \n}\n"
            Formatter.format(src, Formatter.Language.Xdls) shouldBe src
        }
    }

    context("formatOrFailure") {

        test("gives the first parse error of a configuration, with its line and column") {
            Formatter.formatOrFailure("javaLib {version 17  \n", Formatter.Language.Xdl) shouldBe
                Formatter.Outcome.Unparsable(line = 2, column = 1, message = "unexpected end of input; expected '}'")
        }

        test("gives the first parse error of a schema, with its line and column") {
            Formatter.formatOrFailure("record A {\n  x: \n}\n", Formatter.Language.Xdls) shouldBe
                Formatter.Outcome.Unparsable(line = 3, column = 1, message = "expected a type, got '}'")
        }

        test("gives the canonical form of a source that parses") {
            Formatter.formatOrFailure("javaLib {version 17  }\n", Formatter.Language.Xdl) shouldBe
                Formatter.Outcome.Formatted("javaLib { version 17 }\n")
        }

        test("lays out for the given width, as format does") {
            val src = "javaLib {\n  xs [1, 2, 3, 4, 5, 6, 7, 8, 9, 10]\n}\n"
            val narrow = Formatter.format(src, Formatter.Language.Xdl, width = 20)
            narrow shouldContain "xs [\n"
            Formatter.formatOrFailure(src, Formatter.Language.Xdl, width = 20) shouldBe
                Formatter.Outcome.Formatted(narrow)
        }
    }
})
