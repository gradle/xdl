package xdl.data

import xdl.text.TextToken
import xdl.text.TextTokenKind
import xdl.text.buildTextTokens

/**
 * The surface tokenization of [source]: its [TextToken]s in offset order, `//` comments included. It is for the
 * tools that read a configuration without parsing it; see [TextToken].
 *
 * The lexer yields no token for a `//` comment, and [buildTextTokens] merges the comments back in, with the tokens
 * as [Token] objects ([toList]). Unlike `:xdl-schema`'s `lexTokens`, it reclassifies no token before the merge, since
 * no keyword of the configuration language is contextual.
 */
fun lexTokens(source: String): List<TextToken> =
    buildTextTokens(
        source,
        Lexer.tokenize(source).toList(),
        kindOf = { mapKind(it.kind) },
        locOf = { it.loc },
        lengthOf = { it.length },
    )

private fun mapKind(kind: TokenKind): TextTokenKind? = when (kind) {
    TokenKind.LBRACE, TokenKind.RBRACE,
    TokenKind.LBRACKET, TokenKind.RBRACKET,
    TokenKind.COLON, TokenKind.COMMA, TokenKind.DOT -> TextTokenKind.Punctuation
    TokenKind.EQUALS, TokenKind.AMP -> TextTokenKind.Operator
    TokenKind.TRUE, TokenKind.FALSE -> TextTokenKind.BoolLiteral
    TokenKind.IDENT -> TextTokenKind.Identifier
    TokenKind.INT_LIT -> TextTokenKind.IntLiteral
    TokenKind.FLOAT_LIT -> TextTokenKind.FloatLiteral
    TokenKind.STRING_LIT -> TextTokenKind.StringLiteral
    TokenKind.SYMBOL_LIT -> TextTokenKind.SymbolLiteral
    TokenKind.DOC_COMMENT -> TextTokenKind.DocComment
    TokenKind.NEWLINE, TokenKind.EOF, TokenKind.INVALID -> null
}
