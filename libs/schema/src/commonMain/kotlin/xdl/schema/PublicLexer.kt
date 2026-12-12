package xdl.schema

import xdl.text.TextToken
import xdl.text.TextTokenKind
import xdl.text.buildTextTokens

/**
 * The surface tokenization of [source]: its [TextToken]s in offset order, `//` comments included. It is for the
 * tools that read a schema without parsing it; see [TextToken].
 *
 * The lexer yields no token for a `//` comment, and [buildTextTokens] merges the comments back in. It takes the
 * tokens as [Token] objects. Before the merge, [reclassifyStructuralKeywords] makes each
 * [structural keyword][isStructuralKeyword] in a name position an identifier, as the parser reads it. The pass
 * approximates the grammar with one token of context on each side, not with a parse.
 */
fun lexTokens(source: String): List<TextToken> =
    buildTextTokens(
        source,
        reclassifyStructuralKeywords(Lexer.tokenize(source).toList()),
        kindOf = { mapKind(it.kind) },
        locOf = { it.loc },
        lengthOf = { it.length },
    )

/**
 * [tokens] with no invalid token, and with a [TokenKind.IDENT] for each [structural keyword][isStructuralKeyword] in
 * a name position ([namesSomething]), as the parser reads it.
 *
 * For the approximation the pass makes, see [lexTokens]. It runs left to right, so that a rewritten token is the
 * context of the next one. In `root with with A {`, the first `with` becomes the root's name, so the second stays the
 * keyword of the clause.
 *
 * Deliberate: it drops the invalid tokens first. [mapKind] drops them from the result anyway. If this pass kept an
 * invalid token, it would stand between a keyword and the token before or after it.
 *
 * The token after a structural keyword exists, because the last token is a [TokenKind.EOF] ([Lexer.tokenize]),
 * which is not a keyword.
 */
private fun reclassifyStructuralKeywords(tokens: List<Token>): List<Token> {
    val out = tokens.filterNot { it.kind == TokenKind.INVALID }.toMutableList()
    var prev: Token? = null
    for (i in out.indices) {
        val tok = out[i]
        // A `DOC_COMMENT` token is never a name. This loop does not take it as `prev`, since the parser reads past
        // one after a `|`. The loop takes it as `next`, where it is not a name token (`isNameToken`).
        if (tok.kind == TokenKind.DOC_COMMENT) continue
        if (isStructuralKeyword(tok.kind) && namesSomething(prev?.kind, out[i + 1].kind)) {
            out[i] = tok.copy(kind = TokenKind.IDENT)
        }
        prev = out[i]
    }
    return out
}

/**
 * Whether a [structural keyword][isStructuralKeyword] between [prev] and [next] stands in a name position of the
 * parser. It does in these cases:
 * - after a structural keyword that stays one, as in `root type`, `import for` or `with for`;
 * - after `&`, `.`, `:`, `=` or `[`: a trait, a segment of a qualified name, a type or the element type of a
 *   container;
 * - after `{`, before a `{`: a block name. A declaration written there (`t { record R {} }`) matches neither this
 *   case nor the last one, and stays a keyword, as in the parser;
 * - after `|`, before a token that is not a [name token][isNameToken]: a union branch, as `canStartBranchAfterDocs`
 *   in `ParserImpl.kt` reads it;
 * - before a `:`: a property name.
 *
 * It is never a name after a `closed` that stays a keyword. In a valid document, `closed` stays a keyword only
 * where it is the modifier of a declaration. Each name position above makes it an identifier first, and [prev] is
 * the rewritten kind. The token after the modifier is the declaration keyword, which the first case would make a
 * name.
 *
 * A change to a name position of the parser, such as the position of `canStartProperty` or of
 * `canStartBranchAfterDocs` in `ParserImpl.kt`, is made here too.
 */
private fun namesSomething(prev: TokenKind?, next: TokenKind): Boolean = when (prev) {
    null -> next == TokenKind.COLON
    TokenKind.AMP, TokenKind.DOT, TokenKind.COLON, TokenKind.EQUALS, TokenKind.LBRACKET -> true
    TokenKind.PIPE -> !isNameToken(next)
    TokenKind.LBRACE -> next == TokenKind.LBRACE || next == TokenKind.COLON
    TokenKind.CLOSED -> false
    else -> isStructuralKeyword(prev) || next == TokenKind.COLON
}

private fun mapKind(kind: TokenKind): TextTokenKind? = when (kind) {
    TokenKind.LBRACE, TokenKind.RBRACE,
    TokenKind.LBRACKET, TokenKind.RBRACKET,
    TokenKind.COLON, TokenKind.DOT, TokenKind.COMMA,
    TokenKind.QUESTION -> TextTokenKind.Punctuation
    TokenKind.EQUALS, TokenKind.PIPE, TokenKind.AMP,
    TokenKind.EQ_EQ, TokenKind.NOT_EQ, TokenKind.LT, TokenKind.LE,
    TokenKind.GT, TokenKind.GE, TokenKind.DOT_DOT -> TextTokenKind.Operator
    TokenKind.PACKAGE, TokenKind.IMPORT, TokenKind.ROOT,
    TokenKind.RECORD, TokenKind.TRAIT, TokenKind.EXTENSION,
    TokenKind.TYPE, TokenKind.WITH, TokenKind.FOR,
    TokenKind.CLOSED -> TextTokenKind.Keyword
    TokenKind.BOOL_KW, TokenKind.INT_KW, TokenKind.FLOAT_KW,
    TokenKind.STRING_KW, TokenKind.SYMBOL_KW -> TextTokenKind.PrimitiveType
    TokenKind.TRUE, TokenKind.FALSE -> TextTokenKind.BoolLiteral
    TokenKind.IDENT -> TextTokenKind.Identifier
    TokenKind.INT_LIT -> TextTokenKind.IntLiteral
    TokenKind.FLOAT_LIT -> TextTokenKind.FloatLiteral
    TokenKind.STRING_LIT -> TextTokenKind.StringLiteral
    TokenKind.SYMBOL_LIT -> TextTokenKind.SymbolLiteral
    TokenKind.DOC_COMMENT -> TextTokenKind.DocComment
    TokenKind.EOF, TokenKind.INVALID -> null
}
