package xdl.text

/**
 * A token of the surface tokenization of a source ([buildTextTokens]). Its readers, in other modules, work on a
 * document without parsing it.
 */
data class TextToken(
    val kind: TextTokenKind,
    /** The UTF-16 offset of the token's first character. */
    val loc: Loc,
    /** The UTF-16 length of the token, which with [loc] gives its range without the source. */
    val length: Int,
)

/**
 * The kind of a [TextToken], one set for both languages. Their keyword sets differ, but a keyword is a keyword
 * at this level. [Punctuation] covers braces, brackets, commas, colons, dots and question marks, each one
 * character, which a reader reads in the source at [TextToken.loc].
 */
enum class TextTokenKind {
    Keyword,
    PrimitiveType,
    BoolLiteral,
    StringLiteral,
    IntLiteral,
    FloatLiteral,
    SymbolLiteral,
    Identifier,
    LineComment,
    DocComment,
    Operator,
    Punctuation,
}
