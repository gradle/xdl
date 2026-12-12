package xdl.data

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.TokenKind.AMP
import xdl.data.TokenKind.COLON
import xdl.data.TokenKind.COMMA
import xdl.data.TokenKind.DOC_COMMENT
import xdl.data.TokenKind.DOT
import xdl.data.TokenKind.EOF
import xdl.data.TokenKind.EQUALS
import xdl.data.TokenKind.FALSE
import xdl.data.TokenKind.FLOAT_LIT
import xdl.data.TokenKind.IDENT
import xdl.data.TokenKind.INT_LIT
import xdl.data.TokenKind.INVALID
import xdl.data.TokenKind.LBRACE
import xdl.data.TokenKind.LBRACKET
import xdl.data.TokenKind.NEWLINE
import xdl.data.TokenKind.RBRACE
import xdl.data.TokenKind.RBRACKET
import xdl.data.TokenKind.STRING_LIT
import xdl.data.TokenKind.SYMBOL_LIT
import xdl.data.TokenKind.TRUE

/**
 * The tokens [Lexer] emits for small sources.
 */
class LexerSpec : FunSpec({

    fun kinds(source: String): List<TokenKind> = Lexer.lex(source).tokens.toList().map { it.kind }
    fun tokens(source: String): List<Token> = Lexer.lex(source).tokens.toList()

    test("empty source emits only EOF") {
        kinds("") shouldBe listOf(EOF)
    }

    test("non-newline whitespace is skipped without producing NEWLINE") {
        kinds(" \t\r ") shouldBe listOf(EOF)
    }

    test("a single newline produces one NEWLINE token") {
        kinds("\n") shouldBe listOf(NEWLINE, EOF)
    }

    test("consecutive newlines coalesce into one NEWLINE token") {
        val ts = tokens("\n\n\n")
        ts.map { it.kind } shouldBe listOf(NEWLINE, EOF)
        ts[0].length shouldBe 3
    }

    test("newline run absorbs interspersed spaces and tabs") {
        val ts = tokens("\n  \n\tx")
        ts.map { it.kind } shouldBe listOf(NEWLINE, IDENT, EOF)
        ts[0].loc shouldBe 0
    }

    test("non-whitespace between newlines breaks coalescing") {
        kinds("\n a \n") shouldBe listOf(NEWLINE, IDENT, NEWLINE, EOF)
    }

    test("punctuation tokens — note COMMA and AMP (AMP joins the components of compound block heads)") {
        kinds("{ } [ ] : = , . &") shouldBe listOf(
            LBRACE, RBRACE, LBRACKET, RBRACKET, COLON, EQUALS, COMMA, DOT, AMP, EOF,
        )
    }

    test("question/pipe lex as INVALID in config context") {
        kinds("?") shouldBe listOf(INVALID, EOF)
        kinds("|") shouldBe listOf(INVALID, EOF)
    }

    test("only true/false are reserved keywords; schema keywords are plain idents") {
        // See `README.md`, "Names And Keywords".
        //
        // TODO: Add `closed`, and assert one `IDENT` per word. Today the test leaves `closed` out, and the comparison
        // of a set of kinds passes whatever the number of tokens.
        val ts = tokens("root record trait extension type with for Bool Int Float String Symbol package import")
        ts.dropLast(1).map { it.kind }.toSet() shouldBe setOf(IDENT)
    }

    test("bool literal keywords") {
        kinds("true false") shouldBe listOf(TRUE, FALSE, EOF)
    }

    test("identifier maximal munch with internal dash") {
        val ts = tokens("groovy-core")
        ts[0].kind shouldBe IDENT
        ts[0].payload shouldBe "groovy-core"
        ts[0].length shouldBe 11
    }

    test("`true-foo` lexes as one IDENT, not TRUE then dash-foo") {
        val ts = tokens("true-foo")
        ts.map { it.kind } shouldBe listOf(IDENT, EOF)
        ts[0].payload shouldBe "true-foo"
    }

    test("`truefoo` lexes as one IDENT, not TRUE then foo") {
        val ts = tokens("truefoo")
        ts.map { it.kind } shouldBe listOf(IDENT, EOF)
        ts[0].payload shouldBe "truefoo"
    }

    test("`true ` (trailing space) is the TRUE keyword") {
        kinds("true ") shouldBe listOf(TRUE, EOF)
    }

    test("identifier may not start with a dash") {
        kinds("-foo") shouldBe listOf(INVALID, IDENT, EOF)
    }

    test("int literal") {
        val t = tokens("42")[0]
        t.kind shouldBe INT_LIT
        t.payload shouldBe 42L
        t.length shouldBe 2
    }

    test("float literal") {
        val t = tokens("1.5")[0]
        t.kind shouldBe FLOAT_LIT
        t.payload shouldBe 1.5
    }

    test("out-of-range integer literal lexes as INVALID, not a thrown NumberFormatException") {
        // Why this is a token and not an exception is in `LiteralScanners.scanNumber`.
        val ts = tokens("99999999999999999999")
        ts[0].kind shouldBe INVALID
        ts[0].payload shouldBe "integer literal out of range"
        ts[0].loc shouldBe 0
        ts[0].length shouldBe 20
    }

    test("string literal with escapes") {
        val t = tokens("\"a\\nb\"")[0]
        t.kind shouldBe STRING_LIT
        t.payload shouldBe "a\nb"
    }

    test("string literal without escapes (fast path, no decoding)") {
        val t = tokens("\"plain text\"")[0]
        t.kind shouldBe STRING_LIT
        t.payload shouldBe "plain text"
        t.loc shouldBe 0
        t.length shouldBe 12
    }

    test("empty string literal") {
        val t = tokens("\"\"")[0]
        t.kind shouldBe STRING_LIT
        t.payload shouldBe ""
        t.length shouldBe 2
    }

    test("unterminated string at end of input") {
        val ts = tokens("\"abc")
        ts[0].kind shouldBe INVALID
        ts[0].payload shouldBe "unterminated string literal"
        ts[0].loc shouldBe 0
        ts[0].length shouldBe 4
    }

    test("unterminated string at end of line") {
        val ts = tokens("\"hi\nx")
        ts[0].kind shouldBe INVALID
        ts[0].payload shouldBe "unterminated string literal"
        ts[0].loc shouldBe 0
    }

    test("raw string literal preserves backslashes literally") {
        val t = tokens("r\"C:\\\\projects\\\\foo\"")[0]
        t.kind shouldBe STRING_LIT
        t.payload shouldBe "C:\\\\projects\\\\foo"
    }

    test("`r` followed by space is plain IDENT, not raw-string") {
        val ts = tokens("r \"hi\"")
        ts.map { it.kind } shouldBe listOf(IDENT, STRING_LIT, EOF)
        ts[0].payload shouldBe "r"
    }

    test("unterminated raw string") {
        val ts = tokens("r\"abc")
        ts[0].kind shouldBe INVALID
        ts[0].payload shouldBe "unterminated raw string literal"
    }

    test("empty raw string") {
        val t = tokens("r\"\"")[0]
        t.kind shouldBe STRING_LIT
        t.payload shouldBe ""
    }

    test("raw string allows embedded newlines") {
        val t = tokens("r\"line1\nline2\"")[0]
        t.kind shouldBe STRING_LIT
        t.payload shouldBe "line1\nline2"
    }

    test("symbol literal basics") {
        val t = tokens(":foo")[0]
        t.kind shouldBe SYMBOL_LIT
        t.payload shouldBe "foo"
        t.length shouldBe 4
    }

    test("symbol literal followed by colon: greedy munch stops at the second colon") {
        // A symbol as a map key, followed by the `:` of its entry.
        val ts = tokens(":cold:")
        ts.map { it.kind } shouldBe listOf(SYMBOL_LIT, COLON, EOF)
        ts[0].payload shouldBe "cold"
        ts[0].length shouldBe 5
        ts[1].loc shouldBe 5
    }

    test("bare colon is COLON, not a symbol") {
        kinds(": ") shouldBe listOf(COLON, EOF)
    }

    test("comma between values") {
        kinds("[1, 2, 3]") shouldBe listOf(
            LBRACKET, INT_LIT, COMMA, INT_LIT, COMMA, INT_LIT, RBRACKET, EOF,
        )
    }

    test("line comment skipped to end of line") {
        kinds("a // ignore me\nb") shouldBe listOf(IDENT, NEWLINE, IDENT, EOF)
    }

    test("doc comment single line") {
        val t = tokens("/// hello")[0]
        t.kind shouldBe DOC_COMMENT
        t.payload shouldBe "hello"
    }

    test("doc comment coalesces consecutive lines") {
        val t = tokens("/// one\n/// two")[0]
        t.kind shouldBe DOC_COMMENT
        t.payload shouldBe "one\ntwo"
    }

    test("token locations are source offsets") {
        val ts = tokens("a b\nc")
        ts[0].loc shouldBe 0  // `a`
        ts[1].loc shouldBe 2  // `b`
        ts[2].loc shouldBe 3  // the `NEWLINE`
        ts[3].loc shouldBe 4  // `c`
        ts[4].loc shouldBe 5  // the `EOF`
    }
})
