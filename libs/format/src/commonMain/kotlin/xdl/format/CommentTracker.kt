package xdl.format

import xdl.text.SourceMap
import xdl.text.TextToken
import xdl.text.TextTokenKind

/**
 * The `//` comments and the [`///` runs][xdl.schema.ast.DocComment] of a document, which a printer drains in source
 * order as it prints the items they stand between. They are the comment tokens of the surface tokenization of the
 * document, `lexTokens` in `:xdl-schema` and `:xdl-data` ([xdl.text.buildTextTokens]). One tracker serves one print of
 * one document, since its cursor, at the first comment not yet emitted, only moves forward.
 *
 * Deliberate: the comments come from the surface tokenization, and not from the AST
 * (`docs/specs/canonical-format.md` §2.1).
 *
 * With [includeDocComments] false, the tracker leaves out the `///` runs. The printer of the configuration language
 * renders each run from the AST instead (`docs/specs/xdl-doc-comments.md` §4), and the formatter then prints each run
 * once. The runs of a schema stay in the tracker.
 *
 * Deliberate: the constructor leaves out the runs, not each read, so that no read or caller tests a comment's kind.
 */
internal class CommentTracker(
    source: String,
    sourceMap: SourceMap,
    tokens: List<TextToken>,
    includeDocComments: Boolean = true,
) {
    private val comments: List<Comment> = buildList {
        for (t in tokens) {
            val tracked = t.kind == TextTokenKind.LineComment ||
                (includeDocComments && t.kind == TextTokenKind.DocComment)
            if (!tracked) continue
            add(
                Comment(
                    loc = t.loc,
                    text = source.substring(t.loc, t.loc + t.length),
                    startLine = sourceMap.resolve(t.loc).line,
                    endLine = sourceMap.resolve(t.loc + t.length).line,
                ),
            )
        }
    }

    private var cursor = 0

    /**
     * The comments not yet emitted that start before [limit], or all of them without a [limit], each followed by a line
     * break. It keeps one empty line between two of them where the source has one or more.
     *
     * TODO: Keep an empty line next to a comment where the source has one, as between two comments. Today the formatter
     * drops an empty line between a `{` and a comment. The formatter also drops one between a comment and the item
     * after it, except the first item of a block ([bracedBlock]). The formatter also drops one between the last item
     * of a block and a comment after it. This function keeps only an empty line between two comments, and
     * [blankLineBetween] and [blankLineBefore] stop at a comment.
     */
    fun flushUntil(limit: Int = Int.MAX_VALUE): Doc = flush(limit, trailingLine = true)

    /** Whether a comment is pending before [limit], that is, not yet emitted and starting before [limit]. */
    fun hasPendingBefore(limit: Int): Boolean = cursor < comments.size && comments[cursor].loc < limit

    /**
     * The comments of [flushUntil], with a line break between each two and none after the last. It is for the comments
     * before a closing glyph ([closingGlyphOf]). The caller writes the line break before the glyph, at the indentation
     * of the glyph.
     *
     * Deliberate: a line break after the last comment would leave an empty line above the glyph.
     */
    fun flushUntilTrimmed(limit: Int): Doc = flush(limit, trailingLine = false)

    // TODO: Print a `//` comment that follows code on its line at the end of that line. Today this function prints each
    // comment on a separate line, above the next item or the closing glyph.
    private fun flush(limit: Int, trailingLine: Boolean): Doc {
        var out: Doc = Doc.Empty
        var prev: Comment? = null
        while (hasPendingBefore(limit)) {
            val c = comments[cursor++]
            if (prev != null) {
                if (!trailingLine) out += line
                if (c.startLine - prev.endLine >= 2) out += line
            }
            out += emitCommentText(c.text, trailingLine)
            prev = c
        }
        return out
    }

    /**
     * The lines of the comment [commentText]. A [`///` run][xdl.schema.ast.DocComment] is one token, which can span
     * several lines ([xdl.text.LiteralScanners.scanDocComment]).
     *
     * It strips the indentation of each line after the first up to its `///`, since [Renderer] indents the line after
     * each line break.
     *
     * Deliberate: if it kept that indentation, each format would move a run inside a block further right.
     */
    private fun emitCommentText(commentText: String, trailingLine: Boolean): Doc {
        val lines = commentText.split('\n')
        var doc: Doc = Doc.Empty
        for ((i, l) in lines.withIndex()) {
            if (i > 0) doc += line
            doc += text((if (i > 0) l.trimStart() else l).trimEnd('\r'))
        }
        if (trailingLine) doc += line
        return doc
    }

    private data class Comment(
        val loc: Int,
        val text: String,
        val startLine: Int,
        val endLine: Int,
    )
}
