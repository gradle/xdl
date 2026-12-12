package xdl.treesitter

import xdl.data.Parser
import xdl.data.ParseResult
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
import xdl.data.ast.QualifiedName as ConfigQualifiedName
import xdl.data.ast.StringValue
import xdl.data.ast.SymbolValue
import xdl.data.ast.Value

/**
 * The translator of a configuration source into the S-expression of its parse by
 * `tree-sitter/tree-sitter-xdl/grammar.js`, which it builds from the [ConfigFile] of `:xdl-data`'s parser. A change to
 * the named nodes or the fields of that parse requires the same change here, for the reason at [XdlsTranslator].
 *
 * Besides the AST, the translator reads three things from the source:
 *
 * - the `//` comments, which the AST does not hold ([findLineCommentStarts]). The translator writes each as a
 *   `line_comment` among the nodes around it, in source order ([Impl.claimCommentsBefore]);
 * - the bracket that closes each block, list and map ([computeBracketMatches]), before which the translator writes
 *   the comments inside the container;
 * - the form of a string literal, raw or regular ([stringLiteralNodeName]).
 */
object XdlTranslator {
    /**
     * The S-expression of the parse of [source], a source that `:xdl-data`'s [Parser] accepts.
     *
     * @throws IllegalStateException when the [Parser] rejects [source].
     */
    fun translate(source: String): String = Impl(source).run()

    /**
     * The translation of one [source]. Each call of [translate] makes one, since its walk keeps a position among the
     * `//` comments of the source ([claimCommentsBefore]).
     */
    private class Impl(private val source: String) {
        private val lineCommentStarts: List<Int> = findLineCommentStarts(source)
        private val bracketMatches: Map<Int, Int> = computeBracketMatches(source)
        private var commentIdx = 0

        fun run(): String {
            val result = Parser.parse("scenario", source)
            check(result is ParseResult.Valid) {
                "XdlTranslator received a source that fails the Kotlin parser; should be filtered upstream"
            }
            return format(emit(result.file))
        }

        // region Emission
        private fun emit(file: ConfigFile): Sexp {
            val children = mutableListOf<Sexp>()
            for (body in file.bodies) {
                emitDoc(body.docComment, children)
                claimCommentsBefore(body.loc, children)
                children += emit(body, namedBlockClose(body))
            }
            claimCommentsBefore(source.length, children)
            return Sexp("source_file", children = children)
        }

        /**
         * The offset of the bracket that closes the container opened at [openOffset], or the end of the source when
         * [computeBracketMatches] records none. The walk then has an offset for each container, also in an unbalanced
         * source. In a valid source, a close is missing only after a misread. A scan can misread a raw string
         * ([endOfStringLiteral]), and [namedBlockClose] can find a `{` in a comment before the `{` of a body.
         */
        private fun matchingClose(openOffset: Int): Int = bracketMatches[openOffset] ?: source.length

        private fun namedBlockClose(block: NamedBlock): Int {
            val openBrace = source.indexOf('{', block.head.last().endLoc)
            return matchingClose(openBrace)
        }

        private fun emit(block: NamedBlock, close: Int, field: String? = null): Sexp {
            val children = mutableListOf<Sexp>()
            children += emitScopeExpr(block.head)
            emitProperties(block.properties, close, children)
            return Sexp("named_block", field = field, children = children)
        }

        /**
         * The `scope_expr` of [head]. Why a component of one segment is a bare `identifier` is at `scope_expr` in
         * `tree-sitter/tree-sitter-xdl/grammar.js`.
         *
         * TODO: Write a `(line_comment)` into the `scope_expr` for each `//` comment between two components, as the
         * parse of the grammar has it. Today [emitProperties] writes such a comment, after an `&` on its line, as a
         * child of the block after the `scope_expr`. `tree-sitter test` then fails on a scenario with one.
         */
        private fun emitScopeExpr(head: List<ConfigQualifiedName>): Sexp =
            Sexp("scope_expr", field = "name", children = head.map { emitScopeName(it) })

        private fun emitScopeName(name: ConfigQualifiedName): Sexp =
            if (!name.isQualified) identifier()
            else Sexp("qualified_name", children = name.parts.map { identifier() })

        private fun emit(block: AnonymousBlock, close: Int, field: String? = null): Sexp {
            val children = mutableListOf<Sexp>()
            emitProperties(block.properties, close, children)
            return Sexp("anonymous_block", field = field, children = children)
        }

        /**
         * Writes the node of each of [properties] into [dst], with the `//` comments of the block before [close], the
         * offset of its `}`.
         */
        private fun emitProperties(properties: List<PropertyAssignment>, close: Int, dst: MutableList<Sexp>) {
            for (prop in properties) {
                // The comments before the `///` run of the assignment, or before the assignment when it has none, are
                // siblings of it. The run is a child of it (see `emitDoc`).
                claimCommentsBefore(prop.docComment?.loc ?: prop.loc, dst)
                dst += emit(prop)
            }
            claimCommentsBefore(close, dst)
        }

        private fun emit(prop: PropertyAssignment): Sexp {
            val children = mutableListOf<Sexp>()
            prop.docComment?.let { children += docCommentLines(it.text) }
            // A comment between the `///` run and the name is a child of the assignment, as in the parse of
            // `property_assignment`.
            claimCommentsBefore(prop.name.loc, children)
            children += identifier(field = "name")
            children += emitValue(prop.value, field = "value")
            return Sexp("property_assignment", children = children)
        }

        private fun emitValue(value: Value, field: String? = null): Sexp = when (value) {
            is BoolValue -> Sexp("bool_literal", field = field)
            is IntValue -> Sexp("int_literal", field = field)
            is FloatValue -> Sexp("float_literal", field = field)
            // TODO: Write an `(escape_sequence)` child for each escape of a regular string, as `XdlsTranslator` does.
            // Today a `string_literal` has no child, where the parse of the grammar has one for each escape.
            is StringValue -> Sexp(stringLiteralNodeName(source, value.loc), field = field)
            is SymbolValue -> Sexp("symbol_literal", field = field)
            is IdentifierValue -> Sexp(
                "identifier_value",
                field = field,
                children = listOf(identifier()),
            )
            is ListValue -> emitList(value, field)
            is MapValue -> emitMap(value, field)
            is AnonymousBlock -> emit(value, matchingClose(value.loc), field = field)
            is NamedBlock -> emit(value, namedBlockClose(value), field = field)
        }

        private fun emitList(list: ListValue, field: String? = null): Sexp {
            val children = mutableListOf<Sexp>()
            val close = matchingClose(list.loc)
            for (element in list.elements) {
                emitDoc(element.docComment, children)
                claimCommentsBefore(element.loc, children)
                children += emitValue(element)
            }
            claimCommentsBefore(close, children)
            return Sexp("list_value", field = field, children = children)
        }

        private fun emitMap(map: MapValue, field: String? = null): Sexp {
            val children = mutableListOf<Sexp>()
            val close = matchingClose(map.loc)
            for (entry in map.entries) {
                // This loop claims the comments before an entry as `emitProperties` does before a property.
                claimCommentsBefore(entry.docComment?.loc ?: entry.loc, children)
                children += emit(entry)
            }
            claimCommentsBefore(close, children)
            return Sexp("map_value", field = field, children = children)
        }

        private fun emit(entry: MapEntry): Sexp {
            val children = mutableListOf<Sexp>()
            entry.docComment?.let { children += docCommentLines(it.text) }
            // As for a property, a comment between the `///` run and the key is a child of the entry.
            claimCommentsBefore(entry.key.loc, children)
            // `emitValue` writes the key too, since the grammar's `_map_key` is an `identifier_value` or a `_value`.
            // Only a key is an `IdentifierValue`.
            children += emitValue(entry.key, field = "key")
            children += emitValue(entry.value, field = "value")
            return Sexp("map_entry", children = children)
        }
        // endregion

        // region Comment interleaving
        /**
         * Writes into [dst] a `(line_comment)` for each `//` comment that starts before [pos] and that no earlier call
         * wrote, in source order.
         *
         * The walk writes a comment inside a child among the nodes of the child, except in a head ([emitScopeExpr]). A
         * container claims the comments before each child, then the child claims those inside it, and the container
         * last claims those before its close.
         */
        private fun claimCommentsBefore(pos: Int, dst: MutableList<Sexp>) {
            while (commentIdx < lineCommentStarts.size && lineCommentStarts[commentIdx] < pos) {
                dst += Sexp("line_comment")
                commentIdx++
            }
        }

        /**
         * Writes [doc], if any, into [dst] as siblings of the node of its item, after the `//` comments before it. The
         * walk calls it for the two items whose doc slot is in a hidden rule of the grammar, `_top_level_body` and
         * `_list_element`. Their node, a `named_block` or a value, also stands at positions with no doc slot. The
         * `///` run of a property or a map entry is a child of its node instead, since its rule holds the doc slot.
         */
        private fun emitDoc(doc: DocComment?, dst: MutableList<Sexp>) {
            if (doc == null) return
            claimCommentsBefore(doc.loc, dst)
            dst += docCommentLines(doc.text)
        }
        // endregion
    }

    // region Source scans
    /**
     * The offsets of the `//` comments of [source], in order. A `//` in a string literal ([endOfStringLiteral]) does
     * not start one. Nor does a `///` line, which is in the AST as a [DocComment]. A `//` in its text, as in a URL,
     * does not start one either, since the scan skips the line to its end.
     */
    private fun findLineCommentStarts(source: String): List<Int> {
        val result = mutableListOf<Int>()
        var i = 0
        val n = source.length
        while (i < n) {
            val c = source[i]
            when {
                c == '"' -> i = endOfStringLiteral(source, i)
                source.startsWith("///", i) -> {
                    i = endOfLine(source, i)
                }
                source.startsWith("//", i) -> {
                    result += i
                    i = endOfLine(source, i)
                }
                else -> i++
            }
        }
        return result
    }

    /**
     * The offset of the bracket that closes each `{` and `[` of [source], by the offset of the opening one. A bracket
     * in a string literal ([endOfStringLiteral]) or in a `//` comment does not count. A container claims the comments
     * up to its close ([Impl.claimCommentsBefore]). The parent of the container claims a comment after it, such as one
     * between two top-level bodies.
     */
    private fun computeBracketMatches(source: String): Map<Int, Int> {
        val matches = mutableMapOf<Int, Int>()
        val braceStack = ArrayDeque<Int>()
        val bracketStack = ArrayDeque<Int>()
        var i = 0
        val n = source.length
        while (i < n) {
            val c = source[i]
            when {
                c == '"' -> i = endOfStringLiteral(source, i)
                source.startsWith("//", i) -> i = endOfLine(source, i)
                c == '{' -> { braceStack.addLast(i); i++ }
                c == '}' -> {
                    if (braceStack.isNotEmpty()) matches[braceStack.removeLast()] = i
                    i++
                }
                c == '[' -> { bracketStack.addLast(i); i++ }
                c == ']' -> {
                    if (bracketStack.isNotEmpty()) matches[bracketStack.removeLast()] = i
                    i++
                }
                else -> i++
            }
        }
        return matches
    }

    /**
     * The offset after the string literal whose `"` is at [open].
     *
     * TODO: Skip a raw string to the first `"` after its `r"`, with no escape and across lines, as
     * [xdl.text.LiteralScanners.scanRawString] reads it. Today it reads a raw string as a regular one. A raw string
     * over several lines, with a `//` on a later line, then gives a `line_comment` not in the parse of the grammar. The
     * skip of a raw string that ends in a `\` takes the rest of its line. [computeBracketMatches] then does not match a
     * `}` there with its `{`.
     */
    private fun endOfStringLiteral(source: String, open: Int): Int {
        var i = open + 1
        while (i < source.length && source[i] != '"' && source[i] != '\n') {
            if (source[i] == '\\' && i + 1 < source.length) i++
            i++
        }
        if (i < source.length && source[i] == '"') i++
        return i
    }

    private fun endOfLine(source: String, from: Int): Int =
        source.indexOf('\n', from).let { if (it < 0) source.length else it }
    // endregion
}
