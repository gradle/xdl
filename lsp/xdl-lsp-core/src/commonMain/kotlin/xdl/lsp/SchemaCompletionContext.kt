package xdl.lsp

import xdl.lsp.internal.cursorInStringLiteral
import xdl.lsp.internal.skipLineComment
import xdl.schema.lexTokens
import xdl.text.skipStringLiteral
import xdl.text.DocKindPrefix
import xdl.text.DocMarkdownSpans
import xdl.text.DocReferenceScanner
import xdl.text.TextToken
import xdl.text.TextTokenKind

/**
 * The completion position of a cursor in a `.xdls` document, which [probe] reads only from the text.
 * [Completions.computeForSchema] offers the items of each position.
 */
sealed interface SchemaCompletionContext {
    // region Contexts
    /** The top level of the document, outside every body, where no other position applies. */
    data object TopLevel : SchemaCompletionContext

    /**
     * A position where a type follows a `:` of a property or a map type, an `=`, or a `|` that continues a union.
     * [partialName] is the name whose extent holds the cursor, its two ends included, such as `Ver` in `foo: Ver|` or
     * `foo: V|er`. It is empty when no name touches the cursor.
     */
    data class TypePosition(val partialName: String) : SchemaCompletionContext

    /**
     * A name in the `for` clause of an extension, as in `extension E for |` or `extension E for A & |`. What a target
     * may name is in `docs/specs/extension-targets.md` §2.1. [partialName] is as in [TypePosition].
     */
    data class ForClausePosition(val partialName: String) : SchemaCompletionContext

    /**
     * A name in the `with` clause of a declaration, as in `… with |` or `… with A & |`, which names the traits that the
     * body carries. [partialName] is as in [TypePosition].
     */
    data class WithClausePosition(val partialName: String) : SchemaCompletionContext

    /**
     * A position in the package of an `import`, as in `import |` or `import org.|`. [prefix] is the dotted part that
     * the author has typed, such as `org.`, which the insert text of an offered package leaves out. [partialSegment] is
     * the segment being typed.
     */
    data class ImportPathPosition(val prefix: String, val partialSegment: String) : SchemaCompletionContext

    /**
     * A doc reference typed up to the cursor in a `///` comment, such as `[Fo`, `[Decl.pr`, `[root:ja` or the target
     * in `[text][Fo` (`docs/specs/xdls-doc-references.md` §2). The probe reads the forms of
     * [DocReferenceScanner], one keystroke earlier.
     */
    data class DocReferencePosition(
        /** The kind prefix, when the author wrote one. */
        val kindPrefix: DocKindPrefix?,
        /**
         * The dotted part before the segment being typed, such as `Decl` in `[Decl.pr`, or null in the first segment.
         */
        val qualifier: String?,
        /** The segment being typed, possibly empty, or a shape being typed, `[` or `[:`. */
        val partial: String,
    ) : SchemaCompletionContext

    /** Any other position, such as in a string, in a comment, or in a body away from a type. */
    data object NotInBody : SchemaCompletionContext
    // endregion

    companion object {
        // region Probe
        /**
         * The position of [cursor] in [text]. Where several apply, a doc reference comes first, then an import path
         * or a header's clause, then a type position, and the top level last.
         */
        fun probe(text: String, cursor: Int): SchemaCompletionContext {
            // The probe reads a doc reference before it tests for strings and comments, since a doc reference is the
            // only position in a comment.
            docReference(text, cursor)?.let { return it }
            // A cursor in a string, an unterminated one included (`type X = "|`), or in a comment, is at no position.
            if (inOpaqueSpan(text, cursor, commentsAreOpaque = true)) return NotInBody
            val tokens = lexTokens(text)
            val meaningful = tokens.filter {
                it.kind != TextTokenKind.LineComment && it.kind != TextTokenKind.DocComment
            }
            // The name that the author is typing, which `Ver|`, `V|er` and `|Ver` all give as `Ver`.
            val identAtCursor = meaningful.firstOrNull {
                it.kind == TextTokenKind.Identifier &&
                    cursor >= it.loc && cursor <= it.end
            }
            val partialName = identAtCursor?.let { textOf(text, it) } ?: ""
            // The token before the name being typed, or before the cursor when no name touches it, sets the position.
            val anchorBoundary = identAtCursor?.loc ?: cursor
            val anchor = meaningful.lastOrNull { it.end <= anchorBoundary }
            // An `import` stands only at the top level, and a `for` or a `with` in the header of a declaration, outside
            // every body. A stray one in a body, which is a syntax error, then gives no position of its own.
            val atHeaderDepth = isAtTopLevel(text, cursor)
            if (atHeaderDepth) {
                importPath(text, meaningful, anchor, partialName)?.let { return it }
                when (clauseKeyword(text, meaningful, anchor)) {
                    "for" -> return ForClausePosition(partialName)
                    "with" -> return WithClausePosition(partialName)
                }
            }
            // A type follows the `:` of a property or a map type, the `=` of an alias, and a `|` of a union. Only the
            // right side of an alias holds a `|`.
            //
            // TODO: Tell a property's default value, `x: Int = |`, from the right side of an alias. Today a cursor
            // after either `=` is at a type position, and completion offers type names at a default value.
            if (anchor != null && anchor.length == 1 && anchor.kind in TYPE_ANCHOR_KINDS) {
                when (text[anchor.loc]) {
                    ':', '=' -> return TypePosition(partialName)
                    '|' -> if (continuesUnion(text, anchor, cursor, identAtCursor)) {
                        return TypePosition(partialName)
                    }
                }
            }
            return if (atHeaderDepth) TopLevel else NotInBody
        }

        /**
         * The keyword, `"for"` or `"with"`, when [anchor] opens a name in a clause of that keyword, else null. A
         * clause lists names, `IDENT (. IDENT)* (& IDENT (. IDENT)*)*`, so a name starts only after the keyword, a `.`
         * or a `&`. This function gives null after a whole name, as in `for Cacheable |`, where a name would follow
         * with no `&`.
         *
         * From the anchor, it walks back over names, dots and `&` to the keyword of the clause. It gives null at any
         * other token, such as `{`, `:`, `=` or another keyword.
         */
        private fun clauseKeyword(
            text: String,
            meaningful: List<TextToken>,
            anchor: TextToken?,
        ): String? {
            if (anchor == null) return null
            val opensSlot = anchor.kind == TextTokenKind.Keyword || isDot(text, anchor) || isAmpersand(text, anchor)
            if (!opensSlot) return null
            var i = meaningful.indexOfLast { it.end <= anchor.end }
            while (i >= 0) {
                val tok = meaningful[i]
                when {
                    tok.kind == TextTokenKind.Keyword -> {
                        val kw = textOf(text, tok)
                        return if (kw == "for" || kw == "with") kw else null
                    }
                    tok.kind == TextTokenKind.Identifier -> i--
                    isAmpersand(text, tok) -> i--
                    isDot(text, tok) -> i--
                    else -> return null
                }
            }
            return null
        }

        /**
         * The [ImportPathPosition] when [anchor] opens a segment of the package of an `import`, else null. A package is
         * `IDENT (. IDENT)*`, so a segment starts only after the `import` keyword or a `.`. From the anchor, this
         * function walks back to the keyword over the segments and dots typed already, which make the prefix. It gives
         * null at any other token.
         */
        private fun importPath(
            text: String,
            meaningful: List<TextToken>,
            anchor: TextToken?,
            partialSegment: String,
        ): ImportPathPosition? {
            if (anchor == null) return null
            val opensSlot = (anchor.kind == TextTokenKind.Keyword && textOf(text, anchor) == "import") ||
                isDot(text, anchor)
            if (!opensSlot) return null
            val committed = ArrayDeque<String>()
            var i = meaningful.indexOfLast { it.end <= anchor.end }
            while (i >= 0) {
                val tok = meaningful[i]
                when {
                    tok.kind == TextTokenKind.Keyword -> {
                        if (textOf(text, tok) != "import") return null
                        val prefix = if (committed.isEmpty()) "" else committed.joinToString(".") + "."
                        return ImportPathPosition(prefix, partialSegment)
                    }
                    tok.kind == TextTokenKind.Identifier ->
                        { committed.addFirst(textOf(text, tok)); i-- }
                    isDot(text, tok) -> i--
                    else -> return null
                }
            }
            return null
        }

        /**
         * Whether a cursor after the `|` [anchor] continues the union. A `|` that no branch follows ends a union
         * (`parseAliasRhs` in `:xdl-schema`). A cursor in the first column of a later line, with no name typed, then
         * starts a new declaration, at the top level. A cursor anywhere else after the `|` continues the union.
         */
        private fun continuesUnion(
            text: String,
            anchor: TextToken,
            cursor: Int,
            identAtCursor: TextToken?,
        ): Boolean {
            if (identAtCursor != null) return true
            if (cursor == 0 || text[cursor - 1] != '\n') return true
            return !(anchor.end until cursor).any { text[it] == '\n' }
        }
        // endregion

        // region Doc references
        /**
         * The [DocReferencePosition] at [cursor], or null when the cursor is not in a doc reference being typed
         * (`docs/specs/xdls-doc-references.md` §2). The cursor is in one when its line opens with `///` and the cursor
         * follows an unescaped `[` that opens no image. Only the characters of a reference stand between the `[` and
         * the cursor. The scan back from the cursor crosses only those characters, since a space after the `[` makes
         * the form prose, as in `[not a ref]`.
         *
         * A `///` in a string, a raw one or a regular one that an escaped line break continues, is not a comment. This
         * function gives null there.
         */
        private fun docReference(text: String, cursor: Int): DocReferencePosition? {
            if (cursor <= 0 || cursor > text.length) return null
            var lineStart = cursor
            while (lineStart > 0 && text[lineStart - 1] != '\n') lineStart--
            var slashes = lineStart
            while (slashes < text.length && (text[slashes] == ' ' || text[slashes] == '\t')) slashes++
            if (!text.startsWith(DOC_COMMENT_MARKER, slashes)) return null
            val docStart = slashes + DOC_COMMENT_MARKER.length
            if (cursor < docStart) return null

            // TODO: Read a shape that the author has typed whole, `[Size.[]|` or `[Size.[:]|`, which `PARTIAL_SHAPES`
            // in `DocReferenceScanner` holds. Today the scan stops at its `]` and gives null, so completion offers
            // nothing there.
            var open = -1
            var j = cursor
            while (j > docStart) {
                val c = text[j - 1]
                // A `[` right after a `.` opens a shape, as in `[U.[`, the address of a union's list or map branch
                // (`docs/specs/xdls-doc-references.md` §2). The scan crosses it.
                if (c == '[' && !(j - 2 >= docStart && text[j - 2] == '.')) { open = j - 1; break }
                if (c != '[' && !isNameChar(c)) return null
                j--
            }
            if (open < 0) return null
            var backslashes = 0
            while (open - backslashes - 1 >= 0 && text[open - backslashes - 1] == '\\') backslashes++
            if (DocMarkdownSpans.isEscaped(backslashes)) return null
            if (open > 0 && text[open - 1] == '!') return null
            // The target of an image reference, as in `![alt][Name`, is part of the image.
            if (open > 0 && text[open - 1] == ']') {
                var k = open - 1
                while (k > lineStart && text[k] != '[') k--
                if (text[k] == '[' && k > 0 && text[k - 1] == '!') return null
            }
            // Last, since it is the only test that reads the document from its start. Every test above reads only the
            // line of the cursor.
            if (inOpaqueSpan(text, slashes, commentsAreOpaque = false)) return null
            return parseDocReference(text.substring(open + 1, cursor))
        }

        /**
         * The [DocReferencePosition] of [written], the text between the `[` and the cursor. It is null when the text
         * does not start a reference, as with an unknown kind prefix or a segment that is not an identifier.
         */
        private fun parseDocReference(written: String): DocReferencePosition? {
            var rest = written
            var kindPrefix: DocKindPrefix? = null
            for (candidate in DocKindPrefix.entries) {
                if (rest.startsWith(candidate.spelling + ":")) {
                    kindPrefix = candidate
                    rest = rest.substring(candidate.spelling.length + 1)
                    break
                }
            }
            // A shape being typed, `[` or `[:`, ends the path (`docs/specs/xdls-doc-references.md` §2). The text
            // before it is the qualifier, and its `:` is the shape's and not a kind prefix's. Today a whole shape, `[]`
            // or `[:]`, never reaches this function; see the `TODO` in `docReference`.
            val bracket = rest.indexOf('[')
            if (bracket >= 0) {
                val partial = rest.substring(bracket)
                if (partial !in DocReferenceScanner.PARTIAL_SHAPES) return null
                val head = rest.substring(0, bracket)
                if (head.isEmpty()) return DocReferencePosition(kindPrefix, null, partial)
                if (!head.endsWith(".")) return null
                val qualifier = head.dropLast(1)
                if (qualifier.split('.').any { !isSegment(it) }) return null
                return DocReferencePosition(kindPrefix, qualifier, partial)
            }
            if (rest.contains(':')) return null
            val dot = rest.lastIndexOf('.')
            val qualifier = if (dot >= 0) rest.substring(0, dot) else null
            val partial = if (dot >= 0) rest.substring(dot + 1) else rest
            if (!isPartialSegment(partial)) return null
            if (qualifier != null && qualifier.split('.').any { !isSegment(it) }) return null
            return DocReferencePosition(kindPrefix, qualifier, partial)
        }

        private fun isSegment(s: String): Boolean =
            s.isNotEmpty() && DocReferenceScanner.isPartialSegment(s)

        private fun isPartialSegment(s: String): Boolean = DocReferenceScanner.isPartialSegment(s)

        /**
         * Whether the scan of [docReference] crosses [c]: a character of a segment ([DocReferenceScanner]), or a `.`
         * or a `:`, the two separators of a reference.
         */
        private fun isNameChar(c: Char): Boolean =
            DocReferenceScanner.isIdentCont(c) || c == '.' || c == ':'

        private const val DOC_COMMENT_MARKER = "///"
        // endregion

        // region Text scans
        /**
         * Whether [pos] is in a string literal ([skipStringLiteral]), or in a `//` comment when [commentsAreOpaque].
         * The scan starts at offset 0, since a quote in a comment opens no string and a `//` in a string starts no
         * comment. A position at the end of a comment is in the comment, since typing there extends it.
         *
         * [probe] passes true, since a cursor in a comment is at no position. [docReference] passes false, since it
         * tests whether the `///` that it read is in a string.
         */
        private fun inOpaqueSpan(text: String, pos: Int, commentsAreOpaque: Boolean): Boolean {
            var i = 0
            while (i < text.length) {
                val c = text[i]
                when {
                    c == '"' -> {
                        val end = skipStringLiteral(text, i)
                        if (cursorInStringLiteral(text, i, end, pos)) return true
                        i = end
                    }
                    c == '/' && i + 1 < text.length && text[i + 1] == '/' -> {
                        val end = skipLineComment(text, i)
                        if (commentsAreOpaque && pos in i..end) return true
                        i = end
                    }
                    else -> i++
                }
            }
            return false
        }

        /** Whether [cursor] is outside every `{ … }`, and not in a string or a `//` comment. */
        private fun isAtTopLevel(text: String, cursor: Int): Boolean {
            val end = cursor.coerceAtMost(text.length)
            var pos = 0
            var depth = 0
            while (pos < end) {
                val c = text[pos]
                when {
                    c == '{' -> { depth++; pos++ }
                    c == '}' -> { if (depth > 0) depth--; pos++ }
                    c == '"' -> {
                        val skipEnd = skipStringLiteral(text, pos)
                        if (cursorInStringLiteral(text, pos, skipEnd, cursor)) return false
                        pos = skipEnd
                    }
                    c == '/' && pos + 1 < text.length && text[pos + 1] == '/' -> {
                        val skipEnd = skipLineComment(text, pos)
                        // The end of the comment is in it, as in `inOpaqueSpan`.
                        if (cursor in pos..skipEnd) return false
                        pos = skipEnd
                    }
                    else -> pos++
                }
            }
            return depth == 0
        }
        // endregion

        // region Tokens
        private fun textOf(text: String, token: TextToken): String = text.substring(token.loc, token.end)

        /** The exclusive end of the token. */
        private val TextToken.end: Int get() = loc + length

        private fun isDot(text: String, token: TextToken): Boolean =
            token.kind == TextTokenKind.Punctuation && token.length == 1 && text[token.loc] == '.'

        private fun isAmpersand(text: String, token: TextToken): Boolean =
            token.kind == TextTokenKind.Operator && token.length == 1 && text[token.loc] == '&'

        private val TYPE_ANCHOR_KINDS = setOf(TextTokenKind.Punctuation, TextTokenKind.Operator)
        // endregion
    }
}
