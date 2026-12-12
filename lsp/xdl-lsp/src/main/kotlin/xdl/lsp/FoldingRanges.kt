package xdl.lsp

import org.eclipse.lsp4j.FoldingRange
import xdl.text.SourceMap
import xdl.text.TextToken
import xdl.text.TextTokenKind

/**
 * The folding ranges of a document, from its tokens. Each `{` or `[` pairs with its closing `}` or `]`, and the region
 * folds when it spans more than one line. It reads no parse, so the folds stay while the text does not parse, and one
 * function serves both languages. The lexer leaves out the brackets in strings and comments.
 */
internal object FoldingRanges {

    fun forXdls(source: String, sourceMap: SourceMap): List<FoldingRange> =
        compute(xdl.schema.lexTokens(source), source, sourceMap)

    fun forXdl(source: String, sourceMap: SourceMap): List<FoldingRange> =
        compute(xdl.data.lexTokens(source), source, sourceMap)

    private fun compute(
        tokens: List<TextToken>,
        source: String,
        sourceMap: SourceMap,
    ): List<FoldingRange> {
        val openers = ArrayDeque<Int>()
        val ranges = ArrayList<FoldingRange>()
        for (t in tokens) {
            if (t.kind != TextTokenKind.Punctuation || t.length != 1) continue
            when (source[t.loc]) {
                '{', '[' -> openers.addLast(t.loc)
                '}', ']' -> {
                    // Deliberate: any closer pops the innermost opener, whatever its kind, so `{ ]` closes the `{`.
                    // Brackets are often unbalanced while a user types. A stack that matched kinds would drop the folds
                    // of the rest of the file when the brackets cross.
                    val open = openers.removeLastOrNull() ?: continue
                    val startLine = lineOf(open, sourceMap)
                    val endLine = lineOf(t.loc, sourceMap)
                    if (endLine > startLine) ranges += FoldingRange(startLine, endLine)
                }
            }
        }
        return ranges
    }

    private fun lineOf(offset: Int, sourceMap: SourceMap): Int =
        Positions.toLspPosition(sourceMap.resolve(offset)).line
}
