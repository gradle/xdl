package xdl.format

/** The indentation of one level, in spaces (`docs/specs/canonical-format.md` §1.4). */
internal const val INDENT = 2

/**
 * A layout of text, the intermediate representation of the formatter. It holds the texts, the line breaks between them
 * that a layout takes or may take, and the indentation of each line. A printer builds one from the AST, and [Renderer]
 * lays it out for a column width. Apart from [Verbatim], its forms are those of a Wadler/Leijen pretty printer.
 */
internal sealed interface Doc {
    data object Empty : Doc

    data class Text(val s: String) : Doc {
        init {
            require('\n' !in s) { "Doc.Text must not contain newlines: '$s'" }
        }
    }

    /**
     * A text of several lines, which [Renderer] writes as it is. It is a raw string (`r"…"`) that spans lines, or a
     * regular string with an escaped line break. No other literal holds a newline.
     *
     * Deliberate: such a string is one [Verbatim], and not a [Text] for each line with a [Line] between them.
     * [Renderer] strips the spaces before a [Line] and indents the line after it, which would change the value of the
     * string.
     */
    data class Verbatim(val s: String) : Doc

    data class Concat(val left: Doc, val right: Doc) : Doc

    /** [body], indented [indent] more spaces after each line break in it. */
    data class Nest(val indent: Int, val body: Doc) : Doc

    /** A line break, in a flat [Group] too. */
    data object Line : Doc

    /** A space when the [Group] around it is flat, and a line break when it is broken. */
    data object Softline : Doc

    /** Nothing when the [Group] around it is flat, and a line break when it is broken. */
    data object Softbreak : Doc

    /** [flat] when the [Group] around it is flat, and [broken] when it is broken. */
    data class FlatAlt(val flat: Doc, val broken: Doc) : Doc

    /**
     * A part of the layout that [Renderer] lays out flat when [body] fits on its line, and broken otherwise. The form
     * of a [Softline], a [Softbreak] or a [FlatAlt] is that of the nearest [Group] around it. Outside any group, the
     * layout is flat.
     */
    data class Group(val body: Doc) : Doc
}

internal fun text(s: String): Doc = if (s.isEmpty()) Doc.Empty else Doc.Text(s)

internal fun verbatimIfMultiline(s: String): Doc = when {
    s.isEmpty() -> Doc.Empty
    '\n' in s -> Doc.Verbatim(s)
    else -> Doc.Text(s)
}

/** This layout, then [other]. It drops a side that is [Doc.Empty], so no [Doc.Concat] holds one. */
internal operator fun Doc.plus(other: Doc): Doc = when {
    this is Doc.Empty -> other
    other is Doc.Empty -> this
    else -> Doc.Concat(this, other)
}

internal fun nest(indent: Int, body: Doc): Doc = if (body is Doc.Empty) Doc.Empty else Doc.Nest(indent, body)

internal fun group(body: Doc): Doc = if (body is Doc.Empty) Doc.Empty else Doc.Group(body)

internal val softline: Doc = Doc.Softline

internal val softbreak: Doc = Doc.Softbreak

internal val line: Doc = Doc.Line

internal val blankLine: Doc = line + line

internal fun flatAlt(flat: Doc, broken: Doc): Doc = Doc.FlatAlt(flat, broken)

internal fun join(docs: List<Doc>, sep: Doc): Doc {
    if (docs.isEmpty()) return Doc.Empty
    var out: Doc = docs[0]
    for (i in 1 until docs.size) {
        out = out + sep + docs[i]
    }
    return out
}
