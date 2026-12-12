package xdl.lsp

import xdl.eval.ResolvedDocReference
import xdl.text.Located
import xdl.text.SourceMap
import xdl.text.TextToken
import xdl.text.TextTokenKind

/**
 * The legend of the semantic tokens of both languages, which the server sends to the client at initialization. The
 * type of a token is the index of its name in [tokenTypes], which a `TYPE_*` constant holds. The modifiers of a token
 * are a bit set over [tokenModifiers], and each `MOD_*` constant is the bit at the index of its modifier.
 */
object SemanticTokensLegend {
    val tokenTypes: List<String> = listOf(
        "keyword",
        "type",
        "class",
        "property",
        "namespace",
        "enumMember",
        "string",
        "number",
        "comment",
        "operator",
        "variable",
    )

    val tokenModifiers: List<String> = listOf(
        "declaration",
        "documentation",
        "defaultLibrary",
    )

    const val TYPE_KEYWORD = 0
    const val TYPE_TYPE = 1
    const val TYPE_CLASS = 2
    const val TYPE_PROPERTY = 3
    const val TYPE_NAMESPACE = 4
    const val TYPE_ENUM_MEMBER = 5
    const val TYPE_STRING = 6
    const val TYPE_NUMBER = 7
    const val TYPE_COMMENT = 8
    const val TYPE_OPERATOR = 9
    const val TYPE_VARIABLE = 10

    const val MOD_DECLARATION = 1 shl 0
    const val MOD_DOCUMENTATION = 1 shl 1
    const val MOD_DEFAULT_LIBRARY = 1 shl 2
}

/**
 * A semantic token at an absolute position, before [SemanticTokens.encode] makes each position relative to the token
 * before it.
 */
data class SemanticToken(
    /** The 0-based line, as in an LSP `Position`. */
    val line: Int,
    /** The 0-based character in the line, in UTF-16 code units, as in an LSP `Position`. */
    val character: Int,
    /** The length in UTF-16 code units. */
    val length: Int,
    /** The index of the token's type in [SemanticTokensLegend.tokenTypes]. */
    val type: Int,
    /** The token's modifiers, a bit set over [SemanticTokensLegend.tokenModifiers]. */
    val modifiers: Int = 0,
)

// region Refinement pass helpers
/**
 * Puts the token of [length] UTF-16 code units at the offset [loc], a range that must not cross a line end.
 *
 * @throws IllegalArgumentException when [loc] is outside the text of [sm].
 */
fun MutableMap<Int, SemanticToken>.put(
    loc: Int,
    sm: SourceMap,
    length: Int,
    type: Int,
    modifiers: Int = 0,
) {
    val pos = sm.resolve(loc)
    this[loc] = SemanticToken(pos.line - 1, pos.column - 1, length, type, modifiers)
}

/**
 * Puts the tokens of a qualified name, `namespace` for each segment before the last and [lastType] for the last. Both
 * refinement passes call this function for each qualified name of an AST, so that the two languages give a qualified
 * name the same tokens.
 *
 * @throws IllegalArgumentException when a part of [parts] starts outside the text of [sm].
 */
internal fun MutableMap<Int, SemanticToken>.putQualified(parts: List<Located>, sm: SourceMap, lastType: Int) {
    for (i in parts.indices) {
        val part = parts[i]
        val type = if (i == parts.lastIndex) lastType else SemanticTokensLegend.TYPE_NAMESPACE
        put(part.loc, sm, part.endLoc - part.loc, type)
    }
}
// endregion

/**
 * The semantic tokens of a document of either language. A base pass over the surface tokenization of the document
 * ([xdl.text.buildTextTokens]) gives the tokens of keywords, primitive types, literals, comments and operators. A
 * refinement pass over the AST of a clean parse gives the tokens of names, and of the refinement keywords of a schema
 * ([SemanticTokensXdl], [SemanticTokensXdls]).
 */
object SemanticTokens {

    private const val INTS_PER_TOKEN = 5

    private val POSITION_ORDER = compareBy<SemanticToken>({ it.line }, { it.character })

    /**
     * The semantic tokens of the configuration [source], sorted for [encode]. Without a clean parse, when [parsed] is
     * null, they are only the base pass's tokens.
     *
     * @throws IllegalArgumentException when a token of either pass starts outside the text of [sourceMap].
     */
    fun forXdl(
        source: String,
        sourceMap: SourceMap,
        parsed: xdl.data.ParseResult.Valid?,
    ): List<SemanticToken> {
        val lexerTokens = xdl.data.lexTokens(source).toLspTokens(source, sourceMap)
        val refined = parsed?.let { SemanticTokensXdl.refine(it.file, sourceMap) } ?: emptyMap()
        return mergeAndSort(lexerTokens, refined)
    }

    /**
     * The semantic tokens of the schema [source], sorted for [encode]. Without a clean parse, when [parsed] is null,
     * they are only the base pass's tokens. [docReferences] are the `///` references of [source], with their
     * resolutions by [xdl.eval.XdlsDocResolver].
     *
     * Deliberate: [docReferences] has no default value, so that a call without them does not compile. A default
     * would leave the references unhighlighted.
     *
     * @throws IllegalArgumentException when a token of either pass starts outside the text of [sourceMap].
     */
    fun forXdls(
        source: String,
        sourceMap: SourceMap,
        parsed: xdl.schema.ParseResult.Valid?,
        docReferences: List<ResolvedDocReference>,
    ): List<SemanticToken> {
        val lexerTokens = xdl.schema.lexTokens(source).toLspTokens(source, sourceMap)
        val refined = parsed?.let { SemanticTokensXdls.refine(it.file, sourceMap, docReferences) } ?: emptyMap()
        return mergeAndSort(lexerTokens, refined)
    }

    /**
     * The `data` array of an LSP `SemanticTokens` result for [tokens]. [tokens] must be sorted by position, as [forXdl]
     * and [forXdls] return them, and this function does not check the order.
     */
    fun encode(tokens: List<SemanticToken>): IntArray {
        val out = IntArray(tokens.size * INTS_PER_TOKEN)
        var prevLine = 0
        var prevChar = 0
        for ((i, t) in tokens.withIndex()) {
            val deltaLine = t.line - prevLine
            val deltaStart = if (deltaLine == 0) t.character - prevChar else t.character
            val base = i * INTS_PER_TOKEN
            out[base] = deltaLine
            out[base + 1] = deltaStart
            out[base + 2] = t.length
            out[base + 3] = t.type
            out[base + 4] = t.modifiers
            prevLine = t.line
            prevChar = t.character
        }
        return out
    }

    // region Base pass
    private fun List<TextToken>.toLspTokens(source: String, sourceMap: SourceMap): List<SemanticToken> {
        val out = ArrayList<SemanticToken>(size)
        for (tok in this) {
            val type = lexerTypeFor(tok.kind) ?: continue
            val mods = lexerModFor(tok.kind)
            splitAcrossLines(tok.loc, tok.length, source, sourceMap, type, mods, out)
        }
        return out
    }

    /**
     * Appends one token per line of the range of [length] at [loc]. A token that spans lines is a doc comment of
     * several `///` lines, a raw string or a regular string with an escaped line break. VS Code's client library,
     * `vscode-languageserver-node`, and Neovim before 0.12 declare no `multilineTokenSupport`, and render a token that
     * spans lines as its first line only.
     *
     * Deliberate: the split does not depend on the client's capability. A client that supports multi-line tokens shows
     * the pieces as it shows the token, since they cover the token on each of its lines, with its type.
     *
     * This function leaves out a `\r` at the end of a piece, and drops a piece that is only a `\r`. As [SourceMap]
     * does, it ends a line at each `\n` only. A piece cut there ends with the `\r` of a `\r\n`, as does a token that
     * ends there, such as a `//` comment. A client leaves both characters out of its line, and would read such a piece
     * as one character longer than the line.
     */
    private fun splitAcrossLines(
        loc: Int,
        length: Int,
        source: String,
        sourceMap: SourceMap,
        type: Int,
        modifiers: Int,
        out: MutableList<SemanticToken>,
    ) {
        fun emit(pieceStart: Int, pieceEnd: Int) {
            val trimmed = if (pieceEnd > pieceStart && source[pieceEnd - 1] == '\r') pieceEnd - 1 else pieceEnd
            if (trimmed <= pieceStart) return
            val pos = sourceMap.resolve(pieceStart)
            out += SemanticToken(pos.line - 1, pos.column - 1, trimmed - pieceStart, type, modifiers)
        }

        val end = loc + length
        var lineStart = loc
        var i = loc
        while (i < end) {
            if (source[i] == '\n') {
                emit(lineStart, i)
                lineStart = i + 1
            }
            i++
        }
        emit(lineStart, end)
    }

    private fun lexerTypeFor(kind: TextTokenKind): Int? = when (kind) {
        TextTokenKind.Keyword -> SemanticTokensLegend.TYPE_KEYWORD
        TextTokenKind.PrimitiveType -> SemanticTokensLegend.TYPE_TYPE
        TextTokenKind.BoolLiteral -> SemanticTokensLegend.TYPE_KEYWORD
        TextTokenKind.StringLiteral -> SemanticTokensLegend.TYPE_STRING
        TextTokenKind.IntLiteral, TextTokenKind.FloatLiteral -> SemanticTokensLegend.TYPE_NUMBER
        TextTokenKind.SymbolLiteral -> SemanticTokensLegend.TYPE_ENUM_MEMBER
        TextTokenKind.LineComment, TextTokenKind.DocComment -> SemanticTokensLegend.TYPE_COMMENT
        TextTokenKind.Operator -> SemanticTokensLegend.TYPE_OPERATOR
        TextTokenKind.Identifier -> null   // a name's token comes from a refinement pass
        TextTokenKind.Punctuation -> null  // left to the editor
    }

    private fun lexerModFor(kind: TextTokenKind): Int = when (kind) {
        TextTokenKind.DocComment -> SemanticTokensLegend.MOD_DOCUMENTATION
        else -> 0
    }
    // endregion

    // region Merge
    /**
     * The tokens of [base] and [refined], sorted by position. A refined token replaces the base token at its position.
     * A refined token inside a base `comment` token splits that token around it ([splitAround]). Such a refined token
     * is a `///` doc reference.
     *
     * Deliberate: this function splits the comment token, and does not send it whole with the reference token over it.
     * LSP 3.17 lets two tokens overlap only for a client that declares `overlappingTokenSupport`, and VS Code's client
     * library, `vscode-languageserver-node`, does not declare it.
     */
    private fun mergeAndSort(
        base: List<SemanticToken>,
        refined: Map<Int, SemanticToken>,
    ): List<SemanticToken> {
        if (refined.isEmpty()) return base.sortedWith(POSITION_ORDER)
        // The merge matches the refined tokens by line and character, since a base token holds no offset.
        val refinedPositions = refined.values.mapTo(HashSet()) { it.line to it.character }
        val byLine = refined.values.groupBy { it.line }
        val merged = ArrayList<SemanticToken>(base.size + refined.size)
        for (tok in base) {
            if ((tok.line to tok.character) in refinedPositions) continue
            // Only a comment token can hold a refined token inside it. Every other refined token starts at a base
            // token of its own. That token is an identifier, which the base pass dropped, or a keyword, which the
            // check above skipped. The type test comes first, so that the scan of the line, and the list it builds,
            // run for a comment token only.
            val onLine = if (tok.type == SemanticTokensLegend.TYPE_COMMENT) byLine[tok.line] else null
            if (onLine == null) {
                merged.add(tok)
                continue
            }
            val inside = onLine.filter { it.character > tok.character && it.character < tok.character + tok.length }
            if (inside.isEmpty()) merged.add(tok) else splitAround(tok, inside, merged)
        }
        merged.addAll(refined.values)
        merged.sortWith(POSITION_ORDER)
        return merged
    }

    /** Appends the pieces of [base] that [inside]'s tokens do not cover, in order. */
    private fun splitAround(
        base: SemanticToken,
        inside: List<SemanticToken>,
        out: MutableList<SemanticToken>,
    ) {
        val end = base.character + base.length
        var at = base.character
        for (tok in inside.sortedBy { it.character }) {
            if (tok.character > at) {
                out.add(base.copy(character = at, length = tok.character - at))
            }
            at = maxOf(at, tok.character + tok.length)
        }
        if (at < end) out.add(base.copy(character = at, length = end - at))
    }
    // endregion
}
