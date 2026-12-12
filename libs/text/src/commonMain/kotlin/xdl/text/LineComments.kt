package xdl.text

// The character-level sweep of a source for its `//` comments, and its merge with a lexer's tokens. Together they
// give the surface tokenization of a source. The string skipping of the sweep is public, for the character-level
// scans of raw source in other modules.

/**
 * The offset just past the regular string literal opening with the `"` at [start]. For an unterminated
 * literal it is the offset of the newline that ends it, or the end of input. It is the character-level form
 * of [LiteralScanners.scanString] and returns the same end:
 * - a newline ends an unterminated literal, and the skip does not consume it;
 * - a backslash escapes the character after it, a newline included, and an escaped line break keeps the
 *   literal open. A backslash at the end of input escapes nothing, and the result stays within the source.
 *
 * Deliberate: a skip running past that newline would read every following line as string. The `//` comments there
 * would then be missing from [scanLineComments], and so from the surface tokenization of [buildTextTokens].
 *
 * A `\r` is an ordinary character to both. In a document whose lines end with `\r\n`, the `\r` is in the literal
 * and the `\n` ends it. A caller that may be at a raw string uses [skipStringLiteral].
 */
fun skipString(source: String, start: Int): Int {
    val n = source.length
    var i = start + 1
    while (i < n) {
        when (source[i]) {
            '\\' -> i += if (i + 1 < n) 2 else 1
            '"' -> return i + 1
            '\n' -> return i
            else -> i++
        }
    }
    return i
}

/**
 * Whether [c] continues an identifier of the configuration language's class, the class the lookbehind of
 * [skipStringLiteral] reads; see there.
 */
private fun isIdentContWide(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '-'

/** Whether [c] can start an identifier in either language; see [skipStringLiteral] for the letters. */
private fun isIdentStart(c: Char): Boolean = c.isLetter() || c == '_'

/**
 * Whether the `r` at [rIndex] is the tail of a longer identifier, the test [skipStringLiteral] runs before it
 * reads `r"` as a raw-string opener. The rule and how it compares with the lexers are at [skipStringLiteral].
 */
private fun rIsGluedToIdent(source: String, rIndex: Int): Boolean {
    var runStart = rIndex
    while (runStart > 0 && isIdentContWide(source[runStart - 1])) runStart--
    return runStart < rIndex && isIdentStart(source[runStart])
}

/**
 * The offset just past the string literal, regular or raw, opening with the `"` at [quoteIndex]. A raw string
 * has no escapes ([LiteralScanners.scanRawString]), so `r"end\"` is the body `end\`. Without the raw case,
 * [skipString] would read that `\"` as an escaped quote and run past the closing one.
 *
 * Every caller of this function is a character-level scan over raw source, which has no token boundary. The
 * `"` opens a raw string when the character before it is an `r` that is not the tail of a longer identifier.
 * The lexers have no such test. Each reads `r"` as an opener only at a token boundary, and reads an identifier
 * left to right from a start character. For example, a run opening with a letter or `_` (`foor"`, `_r"`) is one
 * identifier with the `r`. A run of digits is a number token that stops before the `r`, and a lone `-` an
 * invalid token. For example, `5r"…"` and `12r"…"` leave the `r` to open a raw string, as the lexers read them.
 * A run such as `5a` diverges. The lexers read the number `5`, the identifier `ar` and a regular string; this
 * function reads a raw string.
 *
 * This function reads the run before the `r` in the configuration language's identifier class, which admits an
 * internal `-` (`README.md`, "Names And Keywords"). For example, `foo-r"…"` reads as an identifier and a regular
 * string, the configuration language's reading. The schema language's class has no `-`. In a schema the `-` is an
 * invalid token, and the text is never a valid schema. The class here also admits letters and digits beyond ASCII,
 * where both lexers read ASCII only.
 *
 * A raw string may span lines, and its skip runs to the `"` or to the end of input. This function skips a regular
 * one with [skipString].
 */
fun skipStringLiteral(source: String, quoteIndex: Int): Int {
    val isRaw = quoteIndex > 0 && source[quoteIndex - 1] == 'r' &&
        !rIsGluedToIdent(source, quoteIndex - 1)
    if (!isRaw) return skipString(source, quoteIndex)
    var i = quoteIndex + 1
    while (i < source.length && source[i] != '"') i++
    return if (i < source.length) i + 1 else i
}

/**
 * The `//` line comments of [source] that are not `///` doc comments, as [TextTokenKind.LineComment] tokens
 * in offset order. It skips a string literal with [skipStringLiteral], since a `//` inside one is not a comment.
 * It skips a `///` line too, because the lexers coalesce those into doc-comment tokens, which
 * [mergeLineComments] takes from the token stream.
 */
fun scanLineComments(source: String): List<TextToken> {
    val out = ArrayList<TextToken>()
    var i = 0
    val n = source.length
    while (i < n) {
        when {
            source[i] == '"' -> i = skipStringLiteral(source, i)
            source[i] == '/' && i + 1 < n && source[i + 1] == '/' -> {
                if (i + 2 < n && source[i + 2] == '/') {
                    while (i < n && source[i] != '\n') i++
                } else {
                    val start = i
                    while (i < n && source[i] != '\n') i++
                    out.add(TextToken(TextTokenKind.LineComment, start, i - start))
                }
            }
            else -> i++
        }
    }
    return out
}

/**
 * One ascending [TextToken] list from the [comments] of [scanLineComments] and the lexer's [tokens]. [kindOf]
 * maps a token to its kind, or to null to drop it (the end-of-input, invalid and newline tokens); [locOf] and
 * [lengthOf] give its range. The lexers skip `//` comments, so the two streams do not overlap and the merge is
 * linear, with no sort.
 */
inline fun <T> mergeLineComments(
    comments: List<TextToken>,
    tokens: List<T>,
    kindOf: (T) -> TextTokenKind?,
    locOf: (T) -> Int,
    lengthOf: (T) -> Int,
): List<TextToken> {
    val out = ArrayList<TextToken>(comments.size + tokens.size)
    var ci = 0
    for (t in tokens) {
        val kind = kindOf(t) ?: continue
        val loc = locOf(t)
        while (ci < comments.size && comments[ci].loc < loc) {
            out.add(comments[ci])
            ci++
        }
        out.add(TextToken(kind, loc, lengthOf(t)))
    }
    while (ci < comments.size) {
        out.add(comments[ci])
        ci++
    }
    return out
}

/**
 * The surface tokenization of [source]: the lexer's [tokens] with the kinds of [kindOf], and the `//` comments of
 * [scanLineComments], in offset order. It drops a token whose kind is null. It is `inline` so that the Kotlin
 * compiler inlines the accessor lambdas into [mergeLineComments], which is `inline` too.
 */
inline fun <T> buildTextTokens(
    source: String,
    tokens: List<T>,
    kindOf: (T) -> TextTokenKind?,
    locOf: (T) -> Int,
    lengthOf: (T) -> Int,
): List<TextToken> =
    mergeLineComments(scanLineComments(source), tokens, kindOf = kindOf, locOf = locOf, lengthOf = lengthOf)
