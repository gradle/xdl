package xdl.format

import xdl.data.ast.AnonymousBlock
import xdl.data.ast.BoolValue
import xdl.data.ast.ConfigFile
import xdl.data.ast.DocComment
import xdl.data.ast.FloatValue
import xdl.data.ast.IdentifierValue
import xdl.data.ast.IntValue
import xdl.data.ast.ListValue
import xdl.data.ast.MapEntry
import xdl.data.ast.MapValue
import xdl.data.ast.NamedBlock
import xdl.data.ast.PropertyAssignment
import xdl.data.ast.StringValue
import xdl.data.ast.SymbolValue
import xdl.data.ast.Value
import xdl.data.ast.headText

/**
 * The printer of the configuration language, which builds the [Doc] of a [ConfigFile] from its AST. [Formatter] makes
 * one for each document. The `//` comments come from [comments], and each [`///` run][DocComment] from the AST
 * ([docComment]).
 */
internal class XdlPrinter(
    private val source: String,
    private val comments: CommentTracker,
) {

    fun print(file: ConfigFile): Doc {
        if (file.bodies.isEmpty()) return comments.flushUntil()
        val sections = file.bodies.map { comments.flushUntil(it.loc) + docComment(it.docComment) + namedBlock(it) }
        return withTrailingComments(join(sections, blankLine), comments)
    }

    /**
     * The lines of the [`///` run][DocComment] [doc].
     *
     * The printer prints a `//` comment between a run and its item above the run, since it drains the comment before
     * the item. Where such a comment goes is an open question (`docs/specs/canonical-format.md` §2.5).
     *
     * TODO: Drop the `\r` of a `\r\n` at the end of each line of the run. Today a configuration with `\r\n` line
     * endings keeps it on each line, since the text of the run holds it.
     */
    private fun docComment(doc: DocComment?): Doc {
        if (doc == null) return Doc.Empty
        var out: Doc = Doc.Empty
        val lines = doc.text.split('\n')
        for ((i, l) in lines.withIndex()) {
            if (i > 0) out += line
            out += text(if (l.isEmpty()) "///" else "/// $l")
        }
        return out + line
    }

    private fun propertyAssignment(prop: PropertyAssignment): Doc =
        text(prop.name.name) + text(" ") + value(prop.value)

    private fun value(v: Value): Doc = when (v) {
        is BoolValue -> text(if (v.value) "true" else "false")
        is IntValue -> text(v.value.toString())
        is FloatValue -> floatLexeme(source, v)
        is StringValue -> stringLexeme(source, v)
        is SymbolValue -> text(":" + v.value)
        is IdentifierValue -> text(v.name)
        is AnonymousBlock -> anonymousBlock(v)
        is NamedBlock -> namedBlock(v)
        is ListValue -> listValue(v)
        is MapValue -> mapValue(v)
    }

    private fun anonymousBlock(b: AnonymousBlock): Doc {
        // TODO: Keep a comment that the author writes in an empty block inside the block. Today this function prints
        // `{}` with no drain of `comments`, and the next drain prints the comment after the block.
        if (b.properties.isEmpty()) return text("{}")
        return chooseBracedBlock(
            text("{"), b.properties, closingGlyphOf(b), ::propertyAssignment, source, comments,
            docOf = { docComment(it.docComment) },
        )
    }

    private fun namedBlock(b: NamedBlock): Doc {
        val head = b.head.headText()
        // TODO: Keep a comment that the author writes in an empty block inside the block. Today this function prints
        // the head and `{}` with no drain of `comments`, and the next drain prints the comment after the block.
        if (b.properties.isEmpty()) return text(head) + text(" {}")
        return chooseBracedBlock(
            text(head) + text(" {"), b.properties, closingGlyphOf(b), ::propertyAssignment, source, comments,
            docOf = { docComment(it.docComment) },
        )
    }

    private fun listValue(l: ListValue): Doc {
        // TODO: Keep a comment that the author writes in an empty list inside the list. Today this function prints `[]`
        // with no drain of `comments`, and the next drain prints the comment after the list.
        if (l.elements.isEmpty()) return text("[]")
        return bracketGroup(
            items = l.elements,
            formatItem = { value(it) },
            closeBracket = closingGlyphOf(l),
            source = source,
            comments = comments,
            docOf = { docComment(it.docComment) },
        )
    }

    private fun mapValue(m: MapValue): Doc {
        // TODO: Keep a comment that the author writes in an empty map inside the map. Today this function prints `[:]`
        // with no drain of `comments`, and the next drain prints the comment after the map.
        if (m.entries.isEmpty()) return text("[:]")
        return bracketGroup(
            items = m.entries,
            formatItem = { mapEntry(it) },
            closeBracket = closingGlyphOf(m),
            source = source,
            comments = comments,
            docOf = { docComment(it.docComment) },
        )
    }

    private fun mapEntry(e: MapEntry): Doc =
        value(e.key) + text(": ") + value(e.value)
}
