package xdl.schema

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.text.SourceLocation
import xdl.schema.TokenKind.AMP
import xdl.schema.TokenKind.BOOL_KW
import xdl.schema.TokenKind.CLOSED
import xdl.schema.TokenKind.COLON
import xdl.schema.TokenKind.DOC_COMMENT
import xdl.schema.TokenKind.DOT
import xdl.schema.TokenKind.EOF
import xdl.schema.TokenKind.EQUALS
import xdl.schema.TokenKind.EXTENSION
import xdl.schema.TokenKind.FALSE
import xdl.schema.TokenKind.FLOAT_KW
import xdl.schema.TokenKind.FLOAT_LIT
import xdl.schema.TokenKind.FOR
import xdl.schema.TokenKind.IDENT
import xdl.schema.TokenKind.IMPORT
import xdl.schema.TokenKind.INT_KW
import xdl.schema.TokenKind.INT_LIT
import xdl.schema.TokenKind.INVALID
import xdl.schema.TokenKind.LBRACE
import xdl.schema.TokenKind.LBRACKET
import xdl.schema.TokenKind.PACKAGE
import xdl.schema.TokenKind.PIPE
import xdl.schema.TokenKind.QUESTION
import xdl.schema.TokenKind.RBRACE
import xdl.schema.TokenKind.RBRACKET
import xdl.schema.TokenKind.RECORD
import xdl.schema.TokenKind.STRING_KW
import xdl.schema.TokenKind.STRING_LIT
import xdl.schema.TokenKind.SYMBOL_KW
import xdl.schema.TokenKind.SYMBOL_LIT
import xdl.schema.TokenKind.ROOT
import xdl.schema.TokenKind.TRAIT
import xdl.schema.TokenKind.TRUE
import xdl.schema.TokenKind.TYPE
import xdl.schema.TokenKind.WITH
import xdl.schema.TokenKind.EQ_EQ
import xdl.schema.TokenKind.NOT_EQ
import xdl.schema.TokenKind.LT
import xdl.schema.TokenKind.LE
import xdl.schema.TokenKind.GT
import xdl.schema.TokenKind.GE
import xdl.schema.TokenKind.DOT_DOT

/**
 * The tokens [Lexer] emits for small sources, and the [xdl.text.SourceMap] of [Lexer.lex].
 */
class LexerSpec : FunSpec({

    fun kinds(source: String): List<TokenKind> = Lexer.lex(source).tokens.toList().map { it.kind }
    fun tokens(source: String): List<Token> = Lexer.lex(source).tokens.toList()

    test("empty source emits only EOF") {
        kinds("") shouldBe listOf(EOF)
    }

    test("whitespace is skipped") {
        kinds(" \t\n\r ") shouldBe listOf(EOF)
    }

    test("punctuation tokens") {
        // TODO: Lex a `,` here too. Today no test of this class lexes one; only the parser's golden scenarios do.
        kinds("{ } [ ] : ? = | & .") shouldBe listOf(
            LBRACE, RBRACE, LBRACKET, RBRACKET, COLON, QUESTION, EQUALS, PIPE, AMP, DOT, EOF,
        )
    }

    test("structural keywords") {
        kinds("package import root record trait extension type with for closed") shouldBe listOf(
            PACKAGE, IMPORT, ROOT, RECORD, TRAIT, EXTENSION, TYPE, WITH, FOR, CLOSED, EOF,
        )
    }

    test("primitive type keywords") {
        kinds("Bool Int Float String Symbol") shouldBe listOf(
            BOOL_KW, INT_KW, FLOAT_KW, STRING_KW, SYMBOL_KW, EOF,
        )
    }

    test("bool literal keywords") {
        kinds("true false") shouldBe listOf(TRUE, FALSE, EOF)
    }

    test("identifier vs keyword disambiguation") {
        // A keyword with a suffix or in another case is an identifier.
        val ts = tokens("roots Roots _foo foo123")
        ts.map { it.kind } shouldBe listOf(IDENT, IDENT, IDENT, IDENT, EOF)
        ts.dropLast(1).map { it.payload as String } shouldBe listOf("roots", "Roots", "_foo", "foo123")
    }

    test("int literal") {
        val t = tokens("42")[0]
        t.kind shouldBe INT_LIT
        t.payload shouldBe 42L
        t.loc shouldBe 0
        t.length shouldBe 2
    }

    test("float literal") {
        val t = tokens("1.5")[0]
        t.kind shouldBe FLOAT_LIT
        t.payload shouldBe 1.5
        t.length shouldBe 3
    }

    test("out-of-range integer literal lexes as INVALID, not a thrown NumberFormatException") {
        // Why this is a token and not an exception is in `LiteralScanners.scanNumber`.
        val ts = tokens("99999999999999999999")
        ts[0].kind shouldBe INVALID
        ts[0].payload shouldBe "integer literal out of range"
        ts[0].loc shouldBe 0
        ts[0].length shouldBe 20
    }

    test("trailing dot is not part of int literal") {
        kinds("1. ") shouldBe listOf(INT_LIT, DOT, EOF)
    }

    test("leading dot is not part of float literal") {
        kinds(".5") shouldBe listOf(DOT, INT_LIT, EOF)
    }

    test("string literal basic") {
        val t = tokens("\"hello\"")[0]
        t.kind shouldBe STRING_LIT
        t.payload shouldBe "hello"
        t.loc shouldBe 0
        t.length shouldBe 7
    }

    test("string literal escape sequences") {
        val t = tokens("\"a\\nb\\tc\\rd\\\"e\\\\f\"")[0]
        t.kind shouldBe STRING_LIT
        t.payload shouldBe "a\nb\tc\rd\"e\\f"
    }

    test("empty string literal") {
        val t = tokens("\"\"")[0]
        t.kind shouldBe STRING_LIT
        t.payload shouldBe ""
        t.length shouldBe 2
    }

    test("unterminated string at end of line") {
        val ts = tokens("\"hi\nx")
        ts[0].kind shouldBe INVALID
        ts[0].payload shouldBe "unterminated string literal"
        ts[0].loc shouldBe 0
        // See `LiteralScanners.scanString`.
        //
        // TODO: Assert the text and the offset of the token after the literal. Today the test asserts only its kind.
        ts[1].kind shouldBe IDENT
    }

    test("unterminated string at end of input") {
        val ts = tokens("\"hi")
        ts[0].kind shouldBe INVALID
        ts[0].payload shouldBe "unterminated string literal"
        ts[0].loc shouldBe 0
    }

    test("raw string literal preserves backslashes literally") {
        // The source `r"\d+"`, whose payload is the three characters `\d+`.
        val t = tokens("r\"\\d+\"")[0]
        t.kind shouldBe STRING_LIT
        t.payload shouldBe "\\d+"
        t.loc shouldBe 0
        t.length shouldBe 6
    }

    test("raw string literal with two backslashes") {
        val t = tokens("r\"\\\\\"")[0]   // the source `r"\\"`
        t.kind shouldBe STRING_LIT
        t.payload shouldBe "\\\\"        // two backslashes
    }

    test("raw string does not process \\n escape") {
        val t = tokens("r\"\\n\"")[0]    // the source `r"\n"`
        t.kind shouldBe STRING_LIT
        t.payload shouldBe "\\n"         // a backslash and an `n`, not a newline
    }

    test("raw string allows embedded newlines") {
        val t = tokens("r\"line1\nline2\"")[0]
        t.kind shouldBe STRING_LIT
        t.payload shouldBe "line1\nline2"
    }

    test("empty raw string") {
        val t = tokens("r\"\"")[0]
        t.kind shouldBe STRING_LIT
        t.payload shouldBe ""
        t.length shouldBe 3
    }

    test("`r` followed by space is plain IDENT, not raw-string") {
        val ts = tokens("r \"hi\"")
        ts.map { it.kind } shouldBe listOf(IDENT, STRING_LIT, EOF)
        ts[0].payload shouldBe "r"
    }

    test("`rabc` is plain IDENT, not raw-string") {
        val ts = tokens("rabc 42")
        ts[0].kind shouldBe IDENT
        ts[0].payload shouldBe "rabc"
    }

    test("`r` followed by `\"abc\"` at end of input does trigger raw mode") {
        val t = tokens("r\"abc\"")[0]
        t.kind shouldBe STRING_LIT
        t.payload shouldBe "abc"
    }

    test("unterminated raw string") {
        val ts = tokens("r\"abc")
        ts[0].kind shouldBe INVALID
        ts[0].payload shouldBe "unterminated raw string literal"
        ts[0].loc shouldBe 0
    }

    test("raw string token loc/length cover the leading `r\"`") {
        val ts = tokens("foo r\"\\d\"")
        ts[0].kind shouldBe IDENT
        ts[1].kind shouldBe STRING_LIT
        ts[1].loc shouldBe 4
        ts[1].length shouldBe 5  // `r"\d"`
    }

    test("comparison and range operators") {
        kinds("== != < <= > >= ..") shouldBe listOf(
            EQ_EQ, NOT_EQ, LT, LE, GT, GE, DOT_DOT, EOF,
        )
    }

    test("`=` followed by space is EQUALS, not EQ_EQ") {
        kinds("= 8") shouldBe listOf(EQUALS, INT_LIT, EOF)
    }

    test("`==` is one EQ_EQ token, not two EQUALS") {
        val ts = tokens("==")
        ts.map { it.kind } shouldBe listOf(EQ_EQ, EOF)
        ts[0].length shouldBe 2
    }

    test("`<=` is one LE token, not LT then EQUALS") {
        val ts = tokens("<=")
        ts.map { it.kind } shouldBe listOf(LE, EOF)
        ts[0].length shouldBe 2
    }

    test("`!` alone is INVALID") {
        val ts = tokens("!")
        ts[0].kind shouldBe INVALID
    }

    test("`!=` is NOT_EQ") {
        val ts = tokens("!=")
        ts.map { it.kind } shouldBe listOf(NOT_EQ, EOF)
        ts[0].length shouldBe 2
    }

    test("`1..5` lexes as INT_LIT DOT_DOT INT_LIT") {
        val ts = tokens("1..5")
        ts.map { it.kind } shouldBe listOf(INT_LIT, DOT_DOT, INT_LIT, EOF)
        ts[1].loc shouldBe 1
        ts[1].length shouldBe 2
    }

    test("`1.5` is still FLOAT_LIT, not INT_LIT DOT_DOT") {
        val ts = tokens("1.5")
        ts.map { it.kind } shouldBe listOf(FLOAT_LIT, EOF)
    }

    test("symbol literal positives") {
        val cases = listOf(":foo" to "foo", ":foo.bar" to "foo.bar", ":a-b_c" to "a-b_c", ":_under" to "_under")
        for ((src, expected) in cases) {
            val t = tokens(src)[0]
            t.kind shouldBe SYMBOL_LIT
            t.payload shouldBe expected
            t.loc shouldBe 0
            t.length shouldBe src.length
        }
    }

    test("bare colon is COLON not symbol") {
        kinds(": ") shouldBe listOf(COLON, EOF)
    }

    test("colon followed by digit is COLON plus int") {
        kinds(":1") shouldBe listOf(COLON, INT_LIT, EOF)
    }

    test("colon followed by dot is COLON plus dot") {
        kinds(":.x") shouldBe listOf(COLON, DOT, IDENT, EOF)
    }

    test("colon followed by space is COLON not symbol") {
        kinds(": foo") shouldBe listOf(COLON, IDENT, EOF)
    }

    test("colon followed by dash is COLON not symbol") {
        // See `README.md`, "Symbol", for the first character of a symbol's payload.
        kinds(":-foo") shouldBe listOf(COLON, INVALID, IDENT, EOF)
    }

    test("line comment skipped to end of line") {
        kinds("a // ignore me\nb") shouldBe listOf(IDENT, IDENT, EOF)
    }

    test("doc comment single line") {
        val t = tokens("/// hello")[0]
        t.kind shouldBe DOC_COMMENT
        t.payload shouldBe "hello"
        t.loc shouldBe 0
    }

    test("doc comment without leading space") {
        val t = tokens("///hello")[0]
        t.kind shouldBe DOC_COMMENT
        t.payload shouldBe "hello"
    }

    test("doc comment preserves additional leading spaces after the first") {
        val t = tokens("///   bar")[0]
        t.kind shouldBe DOC_COMMENT
        t.payload shouldBe "  bar"
    }

    test("doc comment coalesces consecutive lines") {
        val t = tokens("/// one\n/// two\n/// three")[0]
        t.kind shouldBe DOC_COMMENT
        t.payload shouldBe "one\ntwo\nthree"
        t.loc shouldBe 0
    }

    test("doc comment coalesces across leading whitespace on continuation") {
        val t = tokens("/// one\n  /// two")[0]
        t.kind shouldBe DOC_COMMENT
        t.payload shouldBe "one\ntwo"
    }

    test("blank line breaks doc-comment coalescing") {
        val ts = tokens("/// one\n\n/// two")
        ts[0].kind shouldBe DOC_COMMENT
        ts[0].payload shouldBe "one"
        ts[1].kind shouldBe DOC_COMMENT
        ts[1].payload shouldBe "two"
    }

    test("doc comment is not a regular line comment") {
        val ts = tokens("// regular\n/// doc\nx")
        ts.map { it.kind } shouldBe listOf(DOC_COMMENT, IDENT, EOF)
        ts[0].payload shouldBe "doc"
    }

    test("token locations are source offsets") {
        val ts = tokens("a b\nc")
        ts[0].loc shouldBe 0  // 'a'
        ts[1].loc shouldBe 2  // 'b'
        ts[2].loc shouldBe 4  // 'c'
        ts[3].loc shouldBe 5  // the end of input, after 'c'
    }

    test("source map resolves multi-line offsets correctly") {
        val source = "ab\ncde\nf"
        val sm = Lexer.lex(source).sourceMap
        sm.resolve(0) shouldBe SourceLocation(1, 1)   // 'a'
        sm.resolve(1) shouldBe SourceLocation(1, 2)   // 'b'
        sm.resolve(2) shouldBe SourceLocation(1, 3)   // '\n'
        sm.resolve(3) shouldBe SourceLocation(2, 1)   // 'c'
        sm.resolve(6) shouldBe SourceLocation(2, 4)   // '\n'
        sm.resolve(7) shouldBe SourceLocation(3, 1)   // 'f'
        sm.resolve(8) shouldBe SourceLocation(3, 2)   // the end of input
    }
})
