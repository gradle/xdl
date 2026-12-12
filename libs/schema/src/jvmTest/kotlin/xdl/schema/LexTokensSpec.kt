package xdl.schema

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.text.TextToken
import xdl.text.TextTokenKind

/**
 * The surface tokenization [lexTokens]. The tests cover its merge of the `//` comments with the tokens. They also
 * cover its reading of a [structural keyword][isStructuralKeyword] as a name or a keyword, `closed` included. The rule
 * of that reading is at `namesSomething` in `PublicLexer.kt`.
 */
class LexTokensSpec : FunSpec({

    context("line-comment merge") {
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
            // See `skipString` in `:xdl-text`.
            val source = "p \"oops\nq // real comment\n"
            lexTokens(source) shouldBe listOf(
                TextToken(TextTokenKind.Identifier, 0, 1),
                TextToken(TextTokenKind.Identifier, 8, 1),
                TextToken(TextTokenKind.LineComment, 10, "// real comment".length),
            )
        }
    }

    context("structural-keyword reclassification") {
        test("a keyword after a real keyword is a name") {
            kinds("root type {") shouldBe listOf(
                TextTokenKind.Keyword,      // root
                TextTokenKind.Identifier,   // type, the declaration's name
                TextTokenKind.Punctuation,
            )
        }

        test("the with clause keyword survives a keyword-named declaration") {
            kinds("root with with A {") shouldBe listOf(
                TextTokenKind.Keyword,      // root
                TextTokenKind.Identifier,   // with, the root's name
                TextTokenKind.Keyword,      // with, the keyword of the clause
                TextTokenKind.Identifier,   // A
                TextTokenKind.Punctuation,
            )
        }

        test("only the name slot right after a declaration keyword reclassifies") {
            kinds("extension for with A for T {") shouldBe listOf(
                TextTokenKind.Keyword,      // extension
                TextTokenKind.Identifier,   // for, the extension's name
                TextTokenKind.Keyword,      // with, the keyword of the clause
                TextTokenKind.Identifier,   // A
                TextTokenKind.Keyword,      // for, the keyword of the target clause
                TextTokenKind.Identifier,   // T
                TextTokenKind.Punctuation,
            )
        }

        test("a keyword after a qualified-name dot is a name") {
            kinds("import for.type") shouldBe listOf(
                TextTokenKind.Keyword,      // import
                TextTokenKind.Identifier,   // for
                TextTokenKind.Punctuation,  // .
                TextTokenKind.Identifier,   // type
            )
        }

        test("a keyword after ':' '=' '[' or '&', or after '{' before '{' or ':', is a name") {
            // TODO: Lex a keyword right after a `:`, as in `x: type`. Today no input of this test has one, so the test
            // does not check the `:` case of `namesSomething`.
            kinds("root T {\n  type {\n    for: [type]\n  }\n}") shouldBe listOf(
                TextTokenKind.Keyword,      // root
                TextTokenKind.Identifier,   // T
                TextTokenKind.Punctuation,  // {
                TextTokenKind.Identifier,   // type, a block name after '{'
                TextTokenKind.Punctuation,  // {
                TextTokenKind.Identifier,   // for, a property name before ':'
                TextTokenKind.Punctuation,  // :
                TextTokenKind.Punctuation,  // [
                TextTokenKind.Identifier,   // type, after '['
                TextTokenKind.Punctuation,  // ]
                TextTokenKind.Punctuation,  // }
                TextTokenKind.Punctuation,  // }
            )
            kinds("type X = record") shouldBe listOf(
                TextTokenKind.Keyword,      // type
                TextTokenKind.Identifier,   // X
                TextTokenKind.Operator,     // =
                TextTokenKind.Identifier,   // record, after '='
            )
            kinds("root T with A & with {") shouldBe listOf(
                TextTokenKind.Keyword,      // root
                TextTokenKind.Identifier,   // T
                TextTokenKind.Keyword,      // with
                TextTokenKind.Identifier,   // A
                TextTokenKind.Operator,     // &
                TextTokenKind.Identifier,   // with, after '&'
                TextTokenKind.Punctuation,
            )
        }

        test("a property named by a keyword reclassifies on the ':' that follows") {
            kinds("record R {\n  a: Int\n  type: String\n}") shouldBe listOf(
                TextTokenKind.Keyword,        // record
                TextTokenKind.Identifier,     // R
                TextTokenKind.Punctuation,    // {
                TextTokenKind.Identifier,     // a
                TextTokenKind.Punctuation,    // :
                TextTokenKind.PrimitiveType,  // Int
                TextTokenKind.Identifier,     // type, before ':'
                TextTokenKind.Punctuation,    // :
                TextTokenKind.PrimitiveType,  // String
                TextTokenKind.Punctuation,    // }
            )
        }

        test("a keyword after '|' is a branch name unless a name token follows it") {
            kinds("type X = A | record | B") shouldBe listOf(
                TextTokenKind.Keyword,      // type
                TextTokenKind.Identifier,   // X
                TextTokenKind.Operator,     // =
                TextTokenKind.Identifier,   // A
                TextTokenKind.Operator,     // |
                TextTokenKind.Identifier,   // record, a branch before '|'
                TextTokenKind.Operator,     // |
                TextTokenKind.Identifier,   // B
            )
            kinds("type X = A |\nrecord R {\n}") shouldBe listOf(
                TextTokenKind.Keyword,      // type
                TextTokenKind.Identifier,   // X
                TextTokenKind.Operator,     // =
                TextTokenKind.Identifier,   // A
                TextTokenKind.Operator,     // |
                TextTokenKind.Keyword,      // record, a declaration before 'R'
                TextTokenKind.Identifier,   // R
                TextTokenKind.Punctuation,  // {
                TextTokenKind.Punctuation,  // }
            )
        }

        test("a stray declaration inside a body stays a keyword") {
            kinds("root T {\n  t {\n    x: Int\n    record R {\n    }\n  }\n}") shouldBe listOf(
                TextTokenKind.Keyword,        // root
                TextTokenKind.Identifier,     // T
                TextTokenKind.Punctuation,    // {
                TextTokenKind.Identifier,     // t
                TextTokenKind.Punctuation,    // {
                TextTokenKind.Identifier,     // x
                TextTokenKind.Punctuation,    // :
                TextTokenKind.PrimitiveType,  // Int
                TextTokenKind.Keyword,        // record, not in a name position
                TextTokenKind.Identifier,     // R
                TextTokenKind.Punctuation,    // {
                TextTokenKind.Punctuation,    // }
                TextTokenKind.Punctuation,    // }
                TextTokenKind.Punctuation,    // }
            )
        }

        test("a stray declaration directly after '{' stays a keyword") {
            // The parser reads `record` the same way; see `canStartProperty` in `ParserImpl.kt`.
            kinds("root T {\n  t {\n    record R {\n    }\n  }\n}") shouldBe listOf(
                TextTokenKind.Keyword,        // root
                TextTokenKind.Identifier,     // T
                TextTokenKind.Punctuation,    // {
                TextTokenKind.Identifier,     // t, a block name before '{'
                TextTokenKind.Punctuation,    // {
                TextTokenKind.Keyword,        // record, not in a name position
                TextTokenKind.Identifier,     // R
                TextTokenKind.Punctuation,    // {
                TextTokenKind.Punctuation,    // }
                TextTokenKind.Punctuation,    // }
                TextTokenKind.Punctuation,    // }
            )
        }

        test("an invalid character is invisible to the reclassification") {
            // See `reclassifyStructuralKeywords`.
            kinds("root @ type {") shouldBe listOf(
                TextTokenKind.Keyword,      // root
                TextTokenKind.Identifier,   // type, the declaration's name
                TextTokenKind.Punctuation,
            )
        }

        test("reserved names are never reclassified") {
            kinds("root true {") shouldBe listOf(
                TextTokenKind.Keyword,       // root
                TextTokenKind.BoolLiteral,   // true
                TextTokenKind.Punctuation,
            )
            kinds("record String {") shouldBe listOf(
                TextTokenKind.Keyword,         // record
                TextTokenKind.PrimitiveType,   // String
                TextTokenKind.Punctuation,
            )
        }
    }

    context("the closed modifier") {
        test("the closed modifier and the declaration keyword it modifies both stay keywords") {
            kinds("closed root T {}") shouldBe listOf(
                TextTokenKind.Keyword,      // closed, the modifier
                TextTokenKind.Keyword,      // root, a keyword after the modifier
                TextTokenKind.Identifier,   // T
                TextTokenKind.Punctuation,
                TextTokenKind.Punctuation,
            )
            kinds("closed extension E for T {}") shouldBe listOf(
                TextTokenKind.Keyword,      // closed
                TextTokenKind.Keyword,      // extension
                TextTokenKind.Identifier,   // E
                TextTokenKind.Keyword,      // for, the keyword of the target clause
                TextTokenKind.Identifier,   // T
                TextTokenKind.Punctuation,
                TextTokenKind.Punctuation,
            )
        }

        test("closed names a declaration, a property and a trait") {
            kinds("root closed {}") shouldBe listOf(
                TextTokenKind.Keyword,      // root
                TextTokenKind.Identifier,   // closed, the declaration's name
                TextTokenKind.Punctuation,
                TextTokenKind.Punctuation,
            )
            kinds("record R { closed: Int }") shouldBe listOf(
                TextTokenKind.Keyword,        // record
                TextTokenKind.Identifier,     // R
                TextTokenKind.Punctuation,    // {
                TextTokenKind.Identifier,     // closed, a property name before ':'
                TextTokenKind.Punctuation,    // :
                TextTokenKind.PrimitiveType,  // Int
                TextTokenKind.Punctuation,    // }
            )
            kinds("trait closed") shouldBe listOf(
                TextTokenKind.Keyword,      // trait
                TextTokenKind.Identifier,   // closed, the trait's name
            )
        }
    }
})

private fun kinds(source: String): List<TextTokenKind> = lexTokens(source).map { it.kind }
