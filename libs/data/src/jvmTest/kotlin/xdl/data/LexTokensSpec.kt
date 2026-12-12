package xdl.data

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.text.TextToken
import xdl.text.TextTokenKind

/**
 * The surface tokenization [lexTokens] of small sources: the merge of the `//` comments with the tokens of [Lexer],
 * in offset order, that [xdl.text.buildTextTokens] makes.
 */
class LexTokensSpec : FunSpec({

    test("comment between two tokens is interleaved by offset") {
        lexTokens("a // c\nb") shouldBe listOf(
            TextToken(TextTokenKind.Identifier, 0, 1),
            TextToken(TextTokenKind.LineComment, 2, 4),
            TextToken(TextTokenKind.Identifier, 7, 1),
        )
    }

    test("leading comment precedes the first token") {
        lexTokens("// lead\nx") shouldBe listOf(
            TextToken(TextTokenKind.LineComment, 0, 7),
            TextToken(TextTokenKind.Identifier, 8, 1),
        )
    }

    test("trailing comment with no newline follows the last token") {
        lexTokens("x // t") shouldBe listOf(
            TextToken(TextTokenKind.Identifier, 0, 1),
            TextToken(TextTokenKind.LineComment, 2, 4),
        )
    }

    test("doc comment comes from the lexer stream, not the line-comment scanner") {
        lexTokens("/// d\nx") shouldBe listOf(
            TextToken(TextTokenKind.DocComment, 0, 5),
            TextToken(TextTokenKind.Identifier, 6, 1),
        )
    }

    test("an unterminated string does not swallow the next line's comment") {
        // See `skipString` in `:xdl-text` and `mapKind` in `PublicLexer.kt`.
        val source = "p \"oops\nq // real comment\n"
        lexTokens(source) shouldBe listOf(
            TextToken(TextTokenKind.Identifier, 0, 1),
            TextToken(TextTokenKind.Identifier, 8, 1),
            TextToken(TextTokenKind.LineComment, 10, "// real comment".length),
        )
    }
})
