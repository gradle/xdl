package xdl.schema

import xdl.text.SourceMap
import xdl.text.TokenList
import xdl.text.TokenListBuilder

/**
 * The kinds of the tokens of the schema language, which [Lexer] emits. A [TokenList] holds a kind as its ordinal,
 * which [TokenList.kind] maps back. The [surface tokenization][lexTokens] maps a kind to a [xdl.text.TextTokenKind]
 * (`mapKind` in `PublicLexer.kt`). Of the 17 keyword kinds, 10 are [structural][isStructuralKeyword] and 7
 * [reserved][isReservedKeyword].
 *
 * Deliberate: the lexer emits the operators of a refinement predicate, [EQ_EQ] to [DOT_DOT], in any context, so
 * that it reads no state of the parser. The parser rejects them outside a predicate.
 */
internal enum class TokenKind {
    LBRACE, RBRACE, LBRACKET, RBRACKET,
    COLON, QUESTION, EQUALS, PIPE, AMP, DOT, COMMA,
    EQ_EQ, NOT_EQ, LT, LE, GT, GE, DOT_DOT,

    PACKAGE, IMPORT, ROOT, RECORD, TRAIT, EXTENSION, TYPE,
    WITH, FOR, CLOSED,
    BOOL_KW, INT_KW, FLOAT_KW, STRING_KW, SYMBOL_KW,
    TRUE, FALSE,

    IDENT,
    INT_LIT,
    FLOAT_LIT,
    STRING_LIT,
    SYMBOL_LIT,

    DOC_COMMENT,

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

// region Facts about a kind
// `ParserImpl` calls the functions of this region, and the surface tokenization `lexTokens` calls all but
// `isDeclarationKeyword`.

/**
 * Whether [kind] is one of the ten structural keywords (`README.md`, "Names And Keywords"). They are contextual. The
 * lexer reads one as a keyword, and the parser as a name in a name position.
 */
internal fun isStructuralKeyword(kind: TokenKind): Boolean = when (kind) {
    TokenKind.PACKAGE, TokenKind.IMPORT, TokenKind.ROOT, TokenKind.RECORD,
    TokenKind.TRAIT, TokenKind.EXTENSION, TokenKind.TYPE,
    TokenKind.WITH, TokenKind.FOR, TokenKind.CLOSED,
    -> true
    else -> false
}

/**
 * Whether [kind] is a reserved keyword: a primitive type name, `true` or `false`. It is never a name (`README.md`,
 * "Names And Keywords"), and the parser reports one in a name position as reserved.
 */
internal fun isReservedKeyword(kind: TokenKind): Boolean = when (kind) {
    TokenKind.BOOL_KW, TokenKind.INT_KW, TokenKind.FLOAT_KW, TokenKind.STRING_KW, TokenKind.SYMBOL_KW,
    TokenKind.TRUE, TokenKind.FALSE,
    -> true
    else -> false
}

/**
 * Whether [kind] is a declaration keyword: one of the five that open a top-level declaration
 * ([xdl.schema.ast.TopLevelDecl]), each followed by the declaration's name. The `closed` modifier is not one, but
 * stands before one.
 */
internal fun isDeclarationKeyword(kind: TokenKind): Boolean = when (kind) {
    TokenKind.ROOT, TokenKind.RECORD, TokenKind.TRAIT, TokenKind.EXTENSION, TokenKind.TYPE -> true
    else -> false
}

/**
 * Whether a token of [kind] can stand where the grammar requires a name, a [reserved keyword][isReservedKeyword]
 * included, which the parser then reports as reserved. The parser and the [surface tokenization][lexTokens] call it on
 * the token after a [structural keyword][isStructuralKeyword] that follows a `|`.
 */
internal fun isNameToken(kind: TokenKind): Boolean =
    kind == TokenKind.IDENT || isStructuralKeyword(kind) || isReservedKeyword(kind)
// endregion
