package xdl.format

// The layouts of a block in braces, which the printers of both languages share.
//
// Deliberate: the layout of a block follows its source, and not the width (`docs/specs/canonical-format.md` §3.1).

import xdl.text.Located

/** The closing glyph of [node], the `}` or `]` that closes it, as an offset. */
internal fun closingGlyphOf(node: Located): Int = node.endLoc - 1

/**
 * The items of a block, each on a line of its own. The default [docOf] is for the schema language, whose `///` runs
 * are in [comments].
 */
internal fun <T : Located> propertyGroup(
    items: List<T>,
    formatItem: (T) -> Doc,
    source: String,
    comments: CommentTracker,
    docOf: (T) -> Doc = { Doc.Empty },
): Doc {
    var doc: Doc = Doc.Empty
    for ((i, item) in items.withIndex()) {
        if (i > 0) {
            doc += line
            if (blankLineBetween(source, items[i - 1].endLoc, item.loc)) doc += line
        }
        doc += comments.flushUntil(item.loc) + docOf(item) + formatItem(item)
    }
    return doc
}

/**
 * A block in its multi-line form. [header] ends in `{`, and [propsDoc] holds the items as [propertyGroup] lays them
 * out. An empty line follows the `{` when the source has one right before the first item, at [firstLoc].
 *
 * TODO: Print that empty line below the comments pending before the first item, where the source has it. Today it
 * prints the empty line right after the `{`, above them, and a second format drops it. For example, `foo {`, `// c`, an
 * empty line and `a 1`, on four lines, is not a fixed point.
 *
 * The block has at least one item. A caller prints an empty block in a form of its own, such as `trait Name`, `{}` or a
 * `}` on the line after the header.
 */
internal fun bracedBlock(
    header: Doc,
    propsDoc: Doc,
    source: String,
    firstLoc: Int,
    close: Int,
    comments: CommentTracker,
): Doc {
    val leadingBlank = if (blankLineBefore(source, firstLoc)) line else Doc.Empty
    val tail = closingComments(comments, close)
    return header + nest(INDENT, line + leadingBlank + propsDoc + tail) + line + text("}")
}

/**
 * The comments pending ([CommentTracker.hasPendingBefore]) before the closing glyph ([closingGlyphOf]) at [close], each
 * after a line break. The caller places them inside the block or the brackets, above the glyph. Without this drain, a
 * later drain would print them outside the block, or [withTrailingComments] at the end of the document. It leaves a
 * comment after the glyph to the enclosing block.
 */
internal fun closingComments(comments: CommentTracker, close: Int): Doc {
    val tail = comments.flushUntilTrimmed(close)
    return if (tail == Doc.Empty) Doc.Empty else line + tail
}

/**
 * Whether the block of [items] takes its inline form ([inlineBracedBlock]). A `,` after the last item is the marker of
 * the multi-line form (`docs/specs/canonical-format.md` §3.2). A comment pending ([CommentTracker.hasPendingBefore])
 * before the `}` at [closeBrace] requires the multi-line form, since a comment runs to the end of its line. A `//`
 * comment after the `,` is pending before the `}` too.
 *
 * Deliberate: a newline inside an item, such as in a nested block or list, does not count. It reads only the gaps of
 * the block (`docs/specs/canonical-format.md` §3.1).
 */
internal fun blockFitsInline(
    source: String,
    items: List<Located>,
    closeBrace: Int,
    comments: CommentTracker,
): Boolean {
    if (items.isEmpty()) return false
    if (newlineBeforeFirstItem(source, items.first().loc)) return false
    for (i in 1 until items.size) {
        if (hasNewlineBetween(source, items[i - 1].endLoc, items[i].loc)) return false
    }
    if (hasNewlineBetween(source, items.last().endLoc, closeBrace)) return false
    if (hasTrailingMarker(source, items.last().endLoc, closeBrace, ',')) return false
    return !comments.hasPendingBefore(closeBrace)
}

/**
 * A block in its inline form. [header] ends in `{`. [Renderer] breaks no line between two items at any width. A group
 * inside an item still breaks when it does not fit.
 *
 * No comment is pending ([CommentTracker.hasPendingBefore]) before the `}` of the block, since [blockFitsInline] holds
 * for it.
 */
internal fun inlineBracedBlock(header: Doc, itemDocs: List<Doc>): Doc =
    header + text(" ") + join(itemDocs, text(" ")) + text(" }")

/**
 * A block with at least one item, in its inline form or in its multi-line form ([bracedBlock]). [header] ends in `{`.
 *
 * A block with an item that has a [`///` run][xdl.data.ast.DocComment] is never inline, since the run ends with a
 * newline before its item.
 */
internal fun <T : Located> chooseBracedBlock(
    header: Doc,
    items: List<T>,
    closeBrace: Int,
    formatItem: (T) -> Doc,
    source: String,
    comments: CommentTracker,
    docOf: (T) -> Doc = { Doc.Empty },
): Doc =
    if (blockFitsInline(source, items, closeBrace, comments)) {
        inlineBracedBlock(header, items.map(formatItem))
    } else {
        bracedBlock(
            header,
            propertyGroup(items, formatItem, source, comments, docOf),
            source,
            items.first().loc,
            closeBrace,
            comments,
        )
    }

/**
 * [body], then the comments not yet emitted.
 *
 * TODO: Print no empty line before the comments of a document that has no section, as [XdlPrinter.print] does. Today
 * it adds [blankLine] also when [body] is empty, so an `.xdls` document that holds only comments starts with two empty
 * lines.
 */
internal fun withTrailingComments(body: Doc, comments: CommentTracker): Doc {
    val trailing = comments.flushUntil()
    return if (trailing == Doc.Empty) body else body + blankLine + trailing
}
