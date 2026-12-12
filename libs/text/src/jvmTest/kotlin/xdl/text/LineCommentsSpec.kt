package xdl.text

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The string skipping of [scanLineComments], through [skipStringLiteral] and [skipString]: the raw-string and
 * glued-`r` cases, and the newline rule of a regular string.
 */
class LineCommentsSpec : FunSpec({
    context("raw strings are skipped as the lexers read them: no escapes, and an `r` glued to an identifier opens none") {
        test("a line comment after a backslash-ending raw string is still found") {
            val q = "\""
            val bs = "\\"
            val source = "p r$q" + "end$bs$q" + "\n// real comment\n"
            val commentStart = source.indexOf("// real comment")
            scanLineComments(source) shouldBe listOf(
                TextToken(TextTokenKind.LineComment, commentStart, "// real comment".length),
            )
        }

        test("a // inside a raw string is not a comment") {
            val q = "\""
            val source = "p r$q" + "a // b$q" + "\n"
            scanLineComments(source) shouldBe emptyList()
        }

        test("an r that is the tail of an identifier does not start a raw string") {
            val q = "\""
            val bs = "\\"
            // `var` ends in `r`, so the quote opens a regular string whose body is `a" // x`, with the `//` inside
            // it; see `rIsGluedToIdent` in `LineComments.kt`.
            val source = "var$q" + "a$bs$q // x$q"
            scanLineComments(source) shouldBe emptyList()
        }

        test("a digit run before r does not glue onto it — the quote is still raw") {
            val q = "\""
            val bs = "\\"
            // See `rIsGluedToIdent` in `LineComments.kt` for the digit run.
            val source = "5r$q" + "end$bs$q" + "\n// real comment\n"
            val commentStart = source.indexOf("// real comment")
            scanLineComments(source) shouldBe listOf(
                TextToken(TextTokenKind.LineComment, commentStart, "// real comment".length),
            )
        }

        test("a multi-digit run before r does not glue onto it — the quote is still raw") {
            val q = "\""
            val bs = "\\"
            val source = "12r$q" + "end$bs$q" + "\n// real comment\n"
            val commentStart = source.indexOf("// real comment")
            scanLineComments(source) shouldBe listOf(
                TextToken(TextTokenKind.LineComment, commentStart, "// real comment".length),
            )
        }

        test("a letter-led run before r still glues onto it — the quote stays ordinary") {
            val q = "\""
            val bs = "\\"
            val source = "x5r$q" + "a$bs$q // not a comment$q"
            scanLineComments(source) shouldBe emptyList()
        }

        test("an underscore before r still glues onto it — the quote stays ordinary") {
            val q = "\""
            val bs = "\\"
            val source = "_r$q" + "a$bs$q // not a comment$q"
            scanLineComments(source) shouldBe emptyList()
        }
    }

    context("unterminated ordinary strings end at the end of their line") {
        test("an unterminated string ends at the newline — the next line's comment survives") {
            val q = "\""
            // See `skipString` for the newline rule and what a skip running past it would cost.
            val source = "p ${q}oops\n// real comment\n"
            val commentStart = source.indexOf("// real comment")
            scanLineComments(source) shouldBe listOf(
                TextToken(TextTokenKind.LineComment, commentStart, "// real comment".length),
            )
        }

        test("only the FIRST line after an unterminated string is affected — later lines still lex") {
            val q = "\""
            val source = "p ${q}oops\nq 1 // first\nr 2 // second\n"
            scanLineComments(source) shouldBe listOf(
                TextToken(TextTokenKind.LineComment, source.indexOf("// first"), "// first".length),
                TextToken(TextTokenKind.LineComment, source.indexOf("// second"), "// second".length),
            )
        }

        test("a backslash-escaped newline keeps an ordinary string open — the next line's // is inside it") {
            val q = "\""
            val bs = "\\"
            // See `skipString` for the escaped newline.
            val source = "p $q" + "oops$bs" + "\n// not a comment$q\n"
            scanLineComments(source) shouldBe emptyList()
        }

        test("a raw string may still span lines — an embedded // on a later line is not a comment") {
            val q = "\""
            // See `skipStringLiteral` for a raw string's lines.
            val source = "p r${q}a\n// inside$q\n// real comment\n"
            val commentStart = source.indexOf("// real comment")
            scanLineComments(source) shouldBe listOf(
                TextToken(TextTokenKind.LineComment, commentStart, "// real comment".length),
            )
        }

        test("a trailing backslash at end of input escapes nothing") {
            val q = "\""
            val bs = "\\"
            // See `skipString`; a skip advancing by two here would return an offset past the end of the source.
            val source = "p $q" + "oops$bs"
            scanLineComments(source) shouldBe emptyList()
            skipString(source, source.indexOf(q)) shouldBe source.length
        }
    }
})
