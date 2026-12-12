package xdl.data

import xdl.text.LiteralScanners
import xdl.text.SourceMap
import xdl.text.TokenList
import xdl.text.TokenListBuilder

/**
 * The lexer of the configuration language, which turns a source into a [TokenList] of [TokenKind]s. [Parser] parses
 * the result of [lex], and the surface tokenization [lexTokens] maps the result of [tokenize]. [LiteralScanners] scans
 * the strings, the numbers and the [`///` runs][xdl.data.ast.DocComment], and this lexer the other tokens. A `//`
 * comment yields no token.
 */
internal object Lexer {
    /**
     * The estimate of source characters per token by which [tokenize] sizes its token list at the start. The golden
     * scenarios of `:data-fixtures` have about 2.5 characters per token, measured as the length of their sources over
     * the number of their tokens. A source with `//` comments has more.
     */
    private const val ESTIMATED_CHARS_PER_TOKEN = 3

    fun lex(source: String): Lexed = Lexed(tokenize(source), SourceMap.build(source))

    /**
     * The tokens of [source], with no [SourceMap], for [lexTokens], which reads only their kinds and ranges. The last
     * token is a [TokenKind.EOF] at the end of the source, and no other token has that kind.
     */
    fun tokenize(source: String): TokenList {
        val tokens = TokenListBuilder(source.length / ESTIMATED_CHARS_PER_TOKEN)
        // Deliberate: the scan reads a copy of the source as a `CharArray`, not the `String`; see `tokenize` in
        // `:xdl-schema`'s `Lexer.kt`. In a profile of a configuration parse, `String.charAt` was the leaf method that
        // took the most time (measurement not recorded).
        val chars = source.toCharArray()
        val n = chars.size
        var i = 0
        while (i < n) {
            val c = chars[i]
            when {
                c == ' ' || c == '\t' || c == '\r' -> i++
                c == '\n' -> i = readNewlineRun(chars, i, tokens)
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
                c == '=' -> { tokens.add(TokenKind.EQUALS, i, 1); i++ }
                c == ',' -> { tokens.add(TokenKind.COMMA, i, 1); i++ }
                c == '.' -> { tokens.add(TokenKind.DOT, i, 1); i++ }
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
                // Deliberate: the `&` branch comes after the identifiers and the numbers, not with the other
                // punctuation. With this order, the lexer does not compare the start of an identifier or a number
                // with `&`. `&` only joins the components of a compound block head, such as `A & B { … }`, and no
                // `.xdl` file tracked in the repository has one.
                c == '&' -> { tokens.add(TokenKind.AMP, i, 1); i++ }
                else -> {
                    tokens.add(TokenKind.INVALID, i, 1, "unexpected character '$c'")
                    i++
                }
            }
        }
        tokens.add(TokenKind.EOF, n, 0)
        return tokens.build()
    }

    /**
     * The offset after the run of newlines at [start], with the spaces, tabs and `\r`s between and after them. Adds one
     * [TokenKind.NEWLINE] for the run. A `//` comment ends a run. For example, a comment on a line of its own, between
     * two other lines, stands between two newline tokens. The parser reads newline tokens in a row as one separator
     * (`consumeSeparators` in `ParserImpl.kt`).
     */
    private fun readNewlineRun(chars: CharArray, start: Int, tokens: TokenListBuilder): Int {
        var i = start
        val n = chars.size
        while (i < n) {
            val c = chars[i]
            if (c == '\n' || c == ' ' || c == '\t' || c == '\r') i++ else break
        }
        tokens.add(TokenKind.NEWLINE, start, i - start)
        return i
    }

    private fun readIdentOrKeyword(chars: CharArray, start: Int, tokens: TokenListBuilder): Int {
        var i = start
        val n = chars.size
        while (i < n && isIdentCont(chars[i])) i++
        val text = chars.concatToString(start, i)
        val kind = when (text) {
            "true" -> TokenKind.TRUE
            "false" -> TokenKind.FALSE
            else -> TokenKind.IDENT
        }
        if (kind == TokenKind.IDENT) {
            tokens.add(TokenKind.IDENT, start, i - start, text)
        } else {
            tokens.add(kind, start, i - start)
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

    private fun isIdentStart(c: Char): Boolean = (c in 'a'..'z') || (c in 'A'..'Z') || c == '_'

    /**
     * Whether [c] continues an identifier, whose class admits a `-` after the first character (`README.md`,
     * "Names And Keywords"). This function and [isIdentStart] spell the class as the `identifier` rule of
     * `tree-sitter/tree-sitter-xdl/grammar.js` does, so the two change together.
     */
    private fun isIdentCont(c: Char): Boolean = isIdentStart(c) || isAsciiDigit(c) || c == '-'

    private fun isSymbolCont(c: Char): Boolean = isIdentStart(c) || isAsciiDigit(c) || c == '.' || c == '-'
}
