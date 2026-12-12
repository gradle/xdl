package xdl.data

import xdl.text.SourceMap
import xdl.text.TokenList
import xdl.text.TokenListBuilder

/**
 * The kinds of the tokens of the configuration language, which [Lexer] emits. A [TokenList] holds a kind as its
 * ordinal, which [TokenList.kind] maps back. The [surface tokenization][lexTokens] maps a kind to a
 * [xdl.text.TextTokenKind] (`mapKind` in `PublicLexer.kt`).
 *
 * Unlike the schema language, the configuration language has a token for a run of newlines, [NEWLINE]. Such a run
 * separates items (`README.md`, "Separators And Newlines"). The only keywords are [TRUE] and [FALSE],
 * which are reserved ("Names And Keywords").
 */
internal enum class TokenKind {
    LBRACE, RBRACE, LBRACKET, RBRACKET,
    COLON, EQUALS, COMMA, DOT, AMP,

    TRUE, FALSE,

    IDENT,
    INT_LIT,
    FLOAT_LIT,
    STRING_LIT,
    SYMBOL_LIT,

    DOC_COMMENT,
    NEWLINE,

    EOF,
    INVALID,
}

/**
 * A token as an object, the form [toList] builds for the readers off the parse path. The parser reads the [TokenList]
 * instead.
 */
internal data class Token(
    val kind: TokenKind,
    val loc: Int,
    val length: Int,
    val payload: Any? = null,
)

internal data class Lexed(
    val tokens: TokenList,
    val sourceMap: SourceMap,
)

// region Glue mapping TokenList onto TokenKind
// Why the mapping of this region is in this module is at `TokenList` in `:xdl-text`.

private val KINDS: Array<TokenKind> = TokenKind.entries.toTypedArray()

internal fun TokenList.kind(i: Int): TokenKind = KINDS[kindOrdinal(i)]

internal fun TokenListBuilder.add(kind: TokenKind, loc: Int, length: Int, payload: Any? = null) =
    add(kind.ordinal, loc, length, payload)

internal fun TokenList.toList(): List<Token> {
    val out = ArrayList<Token>(size)
    for (i in 0 until size) out += Token(kind(i), loc(i), length(i), payload(i))
    return out
}
// endregion
