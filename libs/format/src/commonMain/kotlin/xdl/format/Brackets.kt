package xdl.format

import xdl.text.Located

/**
 * The items of a list, a map or a set in `[ ]`, each as [formatItem] formats it, with a `,` between two items. The
 * brackets take their multi-line form, one item per line and a `,` after each, when the source has a trailing `,`
 * (`docs/specs/canonical-format.md` §4.1). They take it too when a comment is pending
 * ([CommentTracker.hasPendingBefore]) before the `]` at [closeBracket], or when [docOf] renders a
 * [`///` run][xdl.data.ast.DocComment] for an item. A comment or a run takes the rest of its line. Otherwise they are a
 * [Doc.Group], flat when it fits the width and with a `,` after the last item when broken.
 *
 * [items] is not empty, and a caller prints its empty brackets itself, such as `[]` or `[:]`. The default [docOf] is
 * for the schema language, whose `///` runs are in [comments].
 */
internal fun <T : Located> bracketGroup(
    items: List<T>,
    formatItem: (T) -> Doc,
    closeBracket: Int,
    source: String,
    comments: CommentTracker,
    docOf: (T) -> Doc = { Doc.Empty },
): Doc {
    val commentPending = comments.hasPendingBefore(closeBracket)
    val docPending = items.any { docOf(it) != Doc.Empty }
    if (commentPending || docPending || hasTrailingMarker(source, items.last().endLoc, closeBracket, ',')) {
        var body: Doc = Doc.Empty
        for (item in items) {
            body += line + comments.flushUntil(item.loc) + docOf(item) + formatItem(item) + text(",")
        }
        body += closingComments(comments, closeBracket)
        return text("[") + nest(INDENT, body) + line + text("]")
    }
    val joined = join(items.map(formatItem), text(",") + softline)
    val trailing = flatAlt(Doc.Empty, text(","))
    return group(text("[") + nest(INDENT, softbreak + joined + trailing) + softbreak + text("]"))
}
