package xdl.schema

import xdl.text.LiteralScanners
import xdl.text.SourceMap
import xdl.text.TokenList
import xdl.text.TokenListBuilder

/**
 * The lexer of the schema language, which turns a source into a [TokenList] of [TokenKind]s. [Parser] parses the
 * result of [lex], and the surface tokenization [lexTokens] maps the result of [tokenize]. [LiteralScanners] scans
 * the strings, the numbers and the [`///` runs][xdl.schema.ast.DocComment], and this lexer the other tokens. A `//`
 * comment yields no token.
 */
internal object Lexer {
    private val keywords: Map<String, TokenKind> = mapOf(
        "package" to TokenKind.PACKAGE,
        "import" to TokenKind.IMPORT,
        "root" to TokenKind.ROOT,
        "record" to TokenKind.RECORD,
        "trait" to TokenKind.TRAIT,
        "extension" to TokenKind.EXTENSION,
        "type" to TokenKind.TYPE,
        "with" to TokenKind.WITH,
        "for" to TokenKind.FOR,
        "closed" to TokenKind.CLOSED,
        "Bool" to TokenKind.BOOL_KW,
        "Int" to TokenKind.INT_KW,
        "Float" to TokenKind.FLOAT_KW,
        "String" to TokenKind.STRING_KW,
        "Symbol" to TokenKind.SYMBOL_KW,
        "true" to TokenKind.TRUE,
        "false" to TokenKind.FALSE,
    )

    private val minKeywordLen = keywords.keys.minOf { it.length }
    private val maxKeywordLen = keywords.keys.maxOf { it.length }

    /**
     * For each ASCII code, whether a keyword starts with that character. [couldBeKeyword] indexes it with no bound
     * check, because it runs on an identifier only, whose first character is an ASCII letter or `_` ([isIdentStart]).
     */
    private val keywordFirstChar = BooleanArray(ASCII_CODE_COUNT).also { table ->
        for (kw in keywords.keys) table[kw[0].code] = true
    }

    private const val ASCII_CODE_COUNT = 128

    /**
     * Whether the identifier of [length] characters at [start] could be a keyword. It could when its length is within
     * the keywords' lengths and a keyword starts with its first character.
     *
     * Deliberate: [readIdentOrKeyword] looks up only such an identifier in [keywords]. Both conditions hold for 114
     * of the 610 [TokenKind.IDENT] tokens of the 29 `.xdls` files tracked in the repository. Another one, such as
     * `Component`, costs no `String.hashCode` and no `HashMap.get`, in a function that runs once per identifier.
     */
    private fun couldBeKeyword(chars: CharArray, start: Int, length: Int): Boolean =
        length in minKeywordLen..maxKeywordLen && keywordFirstChar[chars[start].code]

    private const val ESTIMATED_CHARS_PER_TOKEN = 3

    fun lex(source: String): Lexed = Lexed(tokenize(source), SourceMap.build(source))

    /**
     * The tokens of [source], with no [SourceMap], for [lexTokens], which reads only their kinds and ranges. The last
     * token is a [TokenKind.EOF] at the end of the source, and no other token has that kind.
     */
    fun tokenize(source: String): TokenList {
        // The lexer sizes the list to an estimate of the token count, so that the builder doubles and copies its arrays
        // fewer times. In a profile, the lexer's token lists were the main source of `Object[]` growth and copying
        // (measurement not recorded).
        val tokens = TokenListBuilder(source.length / ESTIMATED_CHARS_PER_TOKEN)
        // Deliberate: the scan reads a copy of the source as a `CharArray`, not the `String`. On the JVM, `chars[i]` is
        // an array load, where `String.charAt` adds a call and a Latin-1 test per character. The array also lets the
        // just-in-time compiler hoist the bounds checks out of the counted scan loops (measurement not recorded). The
        // lexer cuts the identifiers and the symbols from it with `concatToString`; the scanners of `LiteralScanners`
        // read the `String`. `:xdl-data`'s lexer does the same.
        val chars = source.toCharArray()
        val n = chars.size
        var i = 0
        while (i < n) {
            val c = chars[i]
            when {
                c == ' ' || c == '\t' || c == '\r' || c == '\n' -> i++
                c == '/' && i + 1 < n && chars[i + 1] == '/' -> {
                    if (i + 2 < n && chars[i + 2] == '/') {
                        i = readDocComment(source, i, tokens)
                    } else {
                        while (i < n && chars[i] != '\n') i++
                    }
                }
                c == '{' -> { tokens.add(TokenKind.LBRACE, i, 1); i++ }
                c == '}' -> { tokens.add(TokenKind.RBRACE, i, 1); i++ }
                c == '[' -> { tokens.add(TokenKind.LBRACKET, i, 1); i++ }
                c == ']' -> { tokens.add(TokenKind.RBRACKET, i, 1); i++ }
                c == '?' -> { tokens.add(TokenKind.QUESTION, i, 1); i++ }
                c == '=' -> {
                    if (i + 1 < n && chars[i + 1] == '=') {
                        tokens.add(TokenKind.EQ_EQ, i, 2); i += 2
                    } else {
                        tokens.add(TokenKind.EQUALS, i, 1); i++
                    }
                }
                c == '!' && i + 1 < n && chars[i + 1] == '=' -> {
                    tokens.add(TokenKind.NOT_EQ, i, 2); i += 2
                }
                c == '<' -> {
                    if (i + 1 < n && chars[i + 1] == '=') {
                        tokens.add(TokenKind.LE, i, 2); i += 2
                    } else {
                        tokens.add(TokenKind.LT, i, 1); i++
                    }
                }
                c == '>' -> {
                    if (i + 1 < n && chars[i + 1] == '=') {
                        tokens.add(TokenKind.GE, i, 2); i += 2
                    } else {
                        tokens.add(TokenKind.GT, i, 1); i++
                    }
                }
                c == '|' -> { tokens.add(TokenKind.PIPE, i, 1); i++ }
                c == '&' -> { tokens.add(TokenKind.AMP, i, 1); i++ }
                c == ',' -> { tokens.add(TokenKind.COMMA, i, 1); i++ }
                c == '.' -> {
                    if (i + 1 < n && chars[i + 1] == '.') {
                        tokens.add(TokenKind.DOT_DOT, i, 2); i += 2
                    } else {
                        tokens.add(TokenKind.DOT, i, 1); i++
                    }
                }
                c == ':' -> {
                    // A symbol's payload starts as an identifier does (`README.md`, "Symbol").
                    if (i + 1 < n && isIdentStart(chars[i + 1])) {
                        i = readSymbolLit(chars, i, tokens)
                    } else {
                        tokens.add(TokenKind.COLON, i, 1)
                        i++
                    }
                }
                c == '"' -> i = readStringLit(source, i, tokens)
                // A raw string (`README.md`, "Raw Strings"). This branch comes before the identifier branch, since an
                // identifier can start with `r` too.
                c == 'r' && i + 1 < n && chars[i + 1] == '"' -> i = readRawStringLit(source, i, tokens)
                isIdentStart(c) -> i = readIdentOrKeyword(chars, i, tokens)
                isAsciiDigit(c) -> i = readNumberLit(source, i, tokens)
                else -> {
                    tokens.add(TokenKind.INVALID, i, 1, "unexpected character '$c'")
                    i++
                }
            }
        }
        tokens.add(TokenKind.EOF, n, 0)
        return tokens.build()
    }

    private fun readIdentOrKeyword(chars: CharArray, start: Int, tokens: TokenListBuilder): Int {
        var i = start
        val n = chars.size
        while (i < n && isIdentCont(chars[i])) i++
        val len = i - start
        val text = chars.concatToString(start, i)
        val kw = if (couldBeKeyword(chars, start, len)) keywords[text] else null
        if (kw != null) {
            tokens.add(kw, start, len)
        } else {
            tokens.add(TokenKind.IDENT, start, len, text)
        }
        return i
    }

    private fun readNumberLit(source: String, start: Int, tokens: TokenListBuilder): Int =
        LiteralScanners.scanNumber(
            source, start,
            onInt = { len, value -> tokens.add(TokenKind.INT_LIT, start, len, value) },
            onFloat = { len, value -> tokens.add(TokenKind.FLOAT_LIT, start, len, value) },
            onInvalid = { len, msg -> tokens.add(TokenKind.INVALID, start, len, msg) },
        )

    private fun readRawStringLit(source: String, start: Int, tokens: TokenListBuilder): Int =
        LiteralScanners.scanRawString(
            source, start,
            onString = { len, value -> tokens.add(TokenKind.STRING_LIT, start, len, value) },
            onInvalid = { len, msg -> tokens.add(TokenKind.INVALID, start, len, msg) },
        )

    private fun readStringLit(source: String, start: Int, tokens: TokenListBuilder): Int =
        LiteralScanners.scanString(
            source, start,
            onString = { len, value -> tokens.add(TokenKind.STRING_LIT, start, len, value) },
            onInvalid = { len, msg -> tokens.add(TokenKind.INVALID, start, len, msg) },
        )

    private fun readSymbolLit(chars: CharArray, start: Int, tokens: TokenListBuilder): Int {
        // The caller has checked that `chars[start + 1]` starts an identifier, so only a later character can be a `.`
        // or a `-`.
        var i = start + 1
        val n = chars.size
        while (i < n && isSymbolCont(chars[i])) i++
        val text = chars.concatToString(start + 1, i)
        tokens.add(TokenKind.SYMBOL_LIT, start, i - start, text)
        return i
    }

    private fun readDocComment(source: String, start: Int, tokens: TokenListBuilder): Int =
        LiteralScanners.scanDocComment(source, start) { len, text ->
            tokens.add(TokenKind.DOC_COMMENT, start, len, text)
        }

    private fun isAsciiDigit(c: Char): Boolean = c in '0'..'9'

    /**
     * Whether [c] starts an identifier. This function and [isIdentCont] spell the identifier class of the schema
     * language (`README.md`, "Names And Keywords"), as the `identifier` rule of
     * `tree-sitter/tree-sitter-xdls/grammar.js` does, so the two change together.
     */
    private fun isIdentStart(c: Char): Boolean = (c in 'a'..'z') || (c in 'A'..'Z') || c == '_'

    private fun isIdentCont(c: Char): Boolean = isIdentStart(c) || isAsciiDigit(c)

    private fun isSymbolCont(c: Char): Boolean = isIdentCont(c) || c == '.' || c == '-'
}
