package xdl.data

import xdl.data.ast.AnonymousBlock
import xdl.data.ast.BoolValue
import xdl.data.ast.ConfigFile
import xdl.data.ast.DocComment
import xdl.data.ast.FloatValue
import xdl.data.ast.Identifier
import xdl.data.ast.IdentifierValue
import xdl.data.ast.IntValue
import xdl.data.ast.ListValue
import xdl.data.ast.MapEntry
import xdl.data.ast.MapValue
import xdl.data.ast.NamedBlock
import xdl.data.ast.PropertyAssignment
import xdl.data.ast.QualifiedName
import xdl.data.ast.StringValue
import xdl.data.ast.SymbolValue
import xdl.data.ast.Value
import xdl.data.ast.headText
import xdl.text.TokenCursor
import xdl.text.TokenList
import xdl.text.renderDouble

/**
 * The recursive-descent parser of the configuration language, one instance per [Parser.parse] call, over the tokens of
 * [Lexer]. It builds the [ConfigFile] AST, and stops at the first error with a located [xdl.text.ParseException],
 * which [Parser] returns as a [ParseResult.Invalid]. The position, the token reads and the failures are those of
 * [TokenCursor]; the reads of a [TokenKind], the error helpers and the grammar are here.
 */
internal class ParserImpl(
    source: String,
    tokens: TokenList,
) : TokenCursor(source, tokens) {
    /**
     * The number of lists, maps and blocks the current token is inside, below its top-level body. Only [nested] changes
     * it.
     */
    private var depth = 0

    fun parseFile(): ConfigFile {
        skipNewlines()
        val bodies = ArrayList<NamedBlock>()
        while (!at(TokenKind.EOF)) {
            // For a `///` run with no body after it, see `docs/specs/xdl-doc-comments.md` §3.
            //
            // TODO: Report the end of input after a `///` run with a message that does not list the end of input as
            // expected (§3). `:xdl-schema`'s parser reports `expected a top-level declaration` there. Today the message
            // is `unexpected 'end of input'; expected a body block or end of input`, or after a body
            // `unexpected 'end of input'; expected end of input`.
            val doc = collectDocComment()
            if (doc != null) skipNewlines()
            if (!at(TokenKind.IDENT)) {
                val msg = if (bodies.isEmpty()) "a body block or end of input" else "end of input"
                failTok(peek(), "unexpected '${tokenDisplay(peek())}'; expected $msg")
            }
            // TODO: Accept a newline between the head of a later body and its `{` when the head is one bare name
            // (`README.md`, "Separators And Newlines"). The parser accepts one there in the first body, and in a later
            // body whose head is compound or qualified. Today `opensNamedBlock` reads only the token after the name, so
            // `a {}` followed by `b` and `{}` on two lines fails with `unexpected 'b'; expected end of input`.
            if (bodies.isNotEmpty() && !opensNamedBlock(pos)) {
                failTok(peek(), "unexpected '${tokenDisplay(peek())}'; expected end of input")
            }
            bodies += parseTopLevelBody(doc)
            skipNewlines()
        }
        return ConfigFile(bodies = bodies, loc = 0, endLoc = source.length)
    }

    private fun parseTopLevelBody(doc: DocComment?): NamedBlock {
        val head = parseHead("expected a body block or end of input")
        skipNewlines()
        if (!at(TokenKind.LBRACE)) failExpectedAfter("expected '{' after body name")
        advance()
        val properties = parsePropertyList()
        if (!at(TokenKind.RBRACE)) failExpectingClose("}")
        val close = advance()
        return NamedBlock(head = head, properties = properties, loc = head.first().loc, endLoc = endOf(close), docComment = doc)
    }

    /** The anonymous block whose `{` is the current token. */
    private fun parseAnonymousBlock(): AnonymousBlock {
        val open = advance()
        return nested(open) {
            val properties = parsePropertyList()
            if (!at(TokenKind.RBRACE)) failExpectingClose("}")
            val close = advance()
            AnonymousBlock(properties = properties, loc = locOf(open), endLoc = endOf(close))
        }
    }

    /**
     * The identifier at the current token. Consumes the token.
     *
     * Deliberate: [message] is a lambda, and the function `inline`, so that it builds a message only on a failure. The
     * parser calls it for each property name, where a `String` message would cost an interpolation on every call.
     */
    private inline fun expectIdentifier(message: () -> String): Identifier {
        val t = peek()
        if (kindOf(t) == TokenKind.IDENT) {
            advance()
            return Identifier(name = payloadOf(t) as String, loc = locOf(t), endLoc = endOf(t))
        }
        if (isReservedKeyword(kindOf(t))) failTok(t, "'${tokenText(t)}' is a reserved keyword")
        failTok(t, message())
    }

    /**
     * A block head, `QualifiedName (& QualifiedName)*` ([NamedBlock.head]), with a newline only after an `&`
     * (`README.md`, "Separators And Newlines"). [message] is the failure message of the first component.
     *
     * The parser reads a head on three paths. They are the first top-level body, a later one, and a value position.
     * The parser reads a later body only after [opensNamedBlock] has found that a body follows.
     */
    private fun parseHead(message: String): List<QualifiedName> {
        val first = parseQualifiedName(message)
        if (!at(TokenKind.AMP)) return listOf(first)
        val head = ArrayList<QualifiedName>(2)
        head += first
        while (at(TokenKind.AMP)) {
            advance()
            skipNewlines()
            head += parseQualifiedName("expected a scope name after '&'")
        }
        return head
    }

    /**
     * One component of a block head, `Ident (. Ident)*`, the production of `parseQualifiedName` in `:xdl-schema`'s
     * parser.
     *
     * A component of one segment costs one ordinal comparison and two allocations on the JVM beyond its [Identifier].
     * The allocations are the [QualifiedName] and its singleton list. The parser reads a head once per block, not once
     * per property or value.
     */
    private fun parseQualifiedName(message: String): QualifiedName {
        val first = expectIdentifier { message }
        if (!at(TokenKind.DOT)) return QualifiedName(parts = listOf(first), loc = first.loc, endLoc = first.endLoc)
        val parts = ArrayList<Identifier>(2)
        parts += first
        while (at(TokenKind.DOT)) {
            advance()
            parts += expectIdentifier { "expected identifier after '.'" }
        }
        return QualifiedName(parts = parts, loc = first.loc, endLoc = parts[parts.size - 1].endLoc)
    }

    /**
     * Whether the identifier at [identIdx] opens a [NamedBlock]. A `.` opens one before the parser reads any `{`,
     * because no other construct of the configuration language puts a `.` after an identifier. A qualified name with
     * no `{` after it at a value position then fails in [failDottedValue].
     */
    private fun opensNamedBlock(identIdx: Int): Boolean = when (peekKindAt(identIdx + 1)) {
        TokenKind.LBRACE, TokenKind.AMP, TokenKind.DOT -> true
        else -> false
    }

    /**
     * The property assignments of a block, up to its `}` or the end of input. A separator ([consumeSeparators]) is
     * optional before, between and after them (`README.md`, "Separators And Newlines").
     */
    private fun parsePropertyList(): List<PropertyAssignment> {
        val properties = ArrayList<PropertyAssignment>()
        consumeSeparators()
        while (!at(TokenKind.RBRACE) && !at(TokenKind.EOF)) {
            // For a `///` run with no property after it, see `docs/specs/xdl-doc-comments.md` §3.
            val doc = collectDocComment()
            if (doc != null) consumeSeparators()
            properties += parsePropertyAssignment(doc)
            consumeSeparators()
        }
        return properties
    }

    private fun parsePropertyAssignment(doc: DocComment?): PropertyAssignment {
        val name = expectIdentifier { "expected a property name, got '${tokenDisplay(peek())}'" }
        // On a later line than the name, an `=` or a `:` fails as a value instead.
        when (peekKind()) {
            TokenKind.EQUALS -> failTok(peek(), "unexpected '='; properties are separated from their values by whitespace")
            TokenKind.COLON -> failTok(peek(), "unexpected ':'; ':' is only valid inside '[...]' map literals")
            else -> Unit
        }
        // Whether the value may stand on a later line than the name is an open question (`README.md`,
        // "Separators And Newlines"). This parser accepts it.
        skipNewlines()
        if (at(TokenKind.RBRACE) || at(TokenKind.EOF)) {
            failTok(peek(), "expected a value after property name '${name.name}'")
        }
        val value = parseValue()
        return PropertyAssignment(name = name, value = value, loc = name.loc, endLoc = value.endLoc, docComment = doc)
    }

    private fun parseValue(): Value {
        rejectStrayDocComment()
        val t = peek()
        return when (kindOf(t)) {
            TokenKind.TRUE -> { advance(); BoolValue(true, locOf(t), endOf(t)) }
            TokenKind.FALSE -> { advance(); BoolValue(false, locOf(t), endOf(t)) }
            TokenKind.INT_LIT -> { advance(); IntValue(payloadOf(t) as Long, locOf(t), endOf(t)) }
            TokenKind.FLOAT_LIT -> { advance(); FloatValue(payloadOf(t) as Double, locOf(t), endOf(t)) }
            TokenKind.STRING_LIT -> { advance(); StringValue(payloadOf(t) as String, locOf(t), endOf(t)) }
            TokenKind.SYMBOL_LIT -> { advance(); SymbolValue(payloadOf(t) as String, locOf(t), endOf(t)) }
            TokenKind.LBRACKET -> parseListOrMap()
            TokenKind.LBRACE -> parseAnonymousBlock()
            TokenKind.IDENT -> parseTypedRecordOrFail(t)
            TokenKind.COLON -> failTok(t, "expected symbol name after ':'")
            TokenKind.INVALID -> failTok(t, payloadOf(t) as String)
            else -> failTok(t, "expected a value, got '${tokenDisplay(t)}'")
        }
    }

    /**
     * The [NamedBlock] at a value position whose head starts at [identTok], the current token. An identifier that
     * opens no block fails, since only a map key may be a bare identifier.
     */
    private fun parseTypedRecordOrFail(identTok: Int): Value {
        if (!opensNamedBlock(identTok)) {
            val name = payloadOf(identTok) as String
            failTok(identTok, "unexpected identifier '$name'; bare identifiers are only valid as map keys")
        }
        // `parseHead` never fails with this message, since the head starts at the identifier `identTok`.
        val head = parseHead("expected a scope name")
        if (!at(TokenKind.LBRACE)) {
            if (head.size == 1 && head[0].isQualified) failDottedValue(head[0])
            failExpectedAfter("expected '{' after '" + head.headText() + "'")
        }
        val open = advance()
        return nested(open) {
            val properties = parsePropertyList()
            if (!at(TokenKind.RBRACE)) failExpectingClose("}")
            val close = advance()
            NamedBlock(
                head = head,
                properties = properties,
                loc = locOf(identTok),
                endLoc = endOf(close),
            )
        }
    }

    /**
     * Fails at [name], a qualified name with no `{` after it at a value position. That position is a property or map
     * value, a list element or a map key. The parser took the name for a head at its `.` ([opensNamedBlock]). An
     * author writes an unquoted dotted value, such as a group id or a plugin id, the same way.
     *
     * Deliberate: the message names both readings and spans the whole name. The parser would report a message about
     * the missing `{` after the name, and that message would not tell the author to quote the value.
     *
     * The message spells a block `{...}`, as [keyDisplay] does. A compound head, such as `a & b.C`, is not a value in
     * either reading, and keeps the message of the missing `{`. So does the head of a top-level body, which can only
     * open a block.
     */
    private fun failDottedValue(name: QualifiedName): Nothing {
        val text = name.text
        fail(
            name.loc,
            name.endLoc,
            "unexpected qualified name '$text'; quote it for a string value (\"$text\") or open a block after it ('$text {...}')",
        )
    }

    /** The list or map whose `[` is the current token. */
    private fun parseListOrMap(): Value {
        val open = advance()
        return nested(open) {
            consumeSeparators()
            if (at(TokenKind.RBRACKET)) {
                val close = advance()
                return@nested ListValue(elements = emptyList(), loc = locOf(open), endLoc = endOf(close))
            }
            // `[:]` is the empty map (`README.md`, "Map Types"). For the separators around its `:`, see
            // "Separators And Newlines".
            if (at(TokenKind.COLON)) {
                advance()
                consumeSeparators()
                if (!at(TokenKind.RBRACKET)) {
                    val t = peek()
                    val msg = "expected ']' after ':'; '[:]' is the empty-map literal"
                    if (kindOf(t) == TokenKind.EOF) fail(locOf(t), locOf(t), "unexpected end of input; $msg")
                    failTok(t, msg)
                }
                val close = advance()
                return@nested MapValue(entries = emptyList(), loc = locOf(open), endLoc = endOf(close))
            }
            // A `///` run before the first item documents it (`docs/specs/xdl-doc-comments.md` §3). Whether the parser
            // sets it on a `MapEntry` or on an element's `Value` depends on the token after the candidate below.
            val leadingDoc = collectDocComment()
            if (leadingDoc != null) consumeSeparators()
            val candidate = parseListOrMapCandidate()
            if (at(TokenKind.COLON)) {
                advance()
                // Whether a separator may stand after the `:` of an entry is an open question (`README.md`,
                // "Separators And Newlines"). This parser accepts a newline or a comma.
                consumeSeparators()
                val firstKey = candidateToKey(candidate)
                val firstValue = parseValue()
                val entries = ArrayList<MapEntry>()
                entries += MapEntry(key = firstKey, value = firstValue, loc = firstKey.loc, endLoc = firstValue.endLoc, docComment = leadingDoc)
                while (true) {
                    // TODO: Attach a `///` run after an entry on its line, with no comma between them, to the next
                    // entry (`docs/specs/xdl-doc-comments.md` §3). The parser does so in a property list. Today the
                    // map fails at the run with `expected ']'`, since the run stands after the entry, where this loop
                    // requires a separator or `]`. It fails whatever follows the run, a comma included.
                    val sepConsumed = consumeSeparators()
                    if (at(TokenKind.RBRACKET)) break
                    if (at(TokenKind.RBRACE) || at(TokenKind.EOF) || !sepConsumed) {
                        failExpectingClose("]")
                    }
                    // For a `///` run with no entry after it, see `docs/specs/xdl-doc-comments.md` §3.
                    val entryDoc = collectDocComment()
                    if (entryDoc != null) consumeSeparators()
                    val key = parseMapKey()
                    if (!at(TokenKind.COLON)) {
                        failTok(peek(), "expected ':' after map key '${keyDisplay(key)}'")
                    }
                    advance()
                    // This parser accepts a separator here too, as after the `:` of the first entry.
                    consumeSeparators()
                    val value = parseValue()
                    entries += MapEntry(key = key, value = value, loc = key.loc, endLoc = value.endLoc, docComment = entryDoc)
                }
                val close = advance()
                MapValue(entries = entries, loc = locOf(open), endLoc = endOf(close))
            } else {
                val firstElement = candidateToElement(candidate).withDocComment(leadingDoc)
                val elements = ArrayList<Value>()
                elements += firstElement
                while (true) {
                    // TODO: Attach a `///` run after an element on its line, with no comma between them, to the next
                    // element (`docs/specs/xdl-doc-comments.md` §3). The parser does so in a property list. Today the
                    // list fails at the run with `expected ']'`, since the run stands after the element, where this
                    // loop requires a separator or `]`. It fails whatever follows the run, a comma included.
                    val sepConsumed = consumeSeparators()
                    if (at(TokenKind.RBRACKET)) break
                    if (at(TokenKind.RBRACE) || at(TokenKind.EOF) || !sepConsumed) {
                        failExpectingClose("]")
                    }
                    // For a `///` run with no element after it, see `docs/specs/xdl-doc-comments.md` §3.
                    val elemDoc = collectDocComment()
                    if (elemDoc != null) consumeSeparators()
                    elements += parseValue().withDocComment(elemDoc)
                }
                val close = advance()
                ListValue(elements = elements, loc = locOf(open), endLoc = endOf(close))
            }
        }
    }

    /**
     * The first item inside `[`, or a later map key, which the parser reads before it reads the token after it. A bare
     * identifier becomes a [TentativeIdent], since it is valid as a map key and an error as a list element. The parser
     * reads any other item as a [Value]. A `:` after the first item makes the literal a map, and anything else a list.
     */
    private sealed class Candidate {
        data class TentativeIdent(val name: String, val loc: Int, val end: Int) : Candidate()
        data class Concrete(val value: Value) : Candidate()
    }

    private fun parseListOrMapCandidate(): Candidate {
        val t = peek()
        if (kindOf(t) == TokenKind.IDENT && !opensNamedBlock(pos)) {
            advance()
            return Candidate.TentativeIdent(name = payloadOf(t) as String, loc = locOf(t), end = endOf(t))
        }
        return Candidate.Concrete(parseValue())
    }

    private fun candidateToKey(candidate: Candidate): Value = when (candidate) {
        is Candidate.TentativeIdent -> IdentifierValue(candidate.name, candidate.loc, candidate.end)
        is Candidate.Concrete -> candidate.value
    }

    private fun candidateToElement(candidate: Candidate): Value = when (candidate) {
        is Candidate.TentativeIdent -> fail(
            candidate.loc,
            candidate.end,
            "unexpected identifier '${candidate.name}'; bare identifiers are only valid as map keys",
        )
        is Candidate.Concrete -> candidate.value
    }

    /** [this] with [doc], at the range of [this]; see [DocComment]. */
    private fun Value.withDocComment(doc: DocComment?): Value {
        if (doc == null) return this
        return when (this) {
            is BoolValue -> copy(docComment = doc)
            is IntValue -> copy(docComment = doc)
            is FloatValue -> copy(docComment = doc)
            is StringValue -> copy(docComment = doc)
            is SymbolValue -> copy(docComment = doc)
            is IdentifierValue -> copy(docComment = doc)
            is ListValue -> copy(docComment = doc)
            is MapValue -> copy(docComment = doc)
            is NamedBlock -> copy(docComment = doc)
            is AnonymousBlock -> copy(docComment = doc)
        }
    }

    /**
     * A map key after the first entry, which the parser reads as it reads the first item ([Candidate]). A key is a bare
     * identifier or any value, at every position of a map literal (`README.md`, "Map Types"). The key type of a map,
     * not the grammar, sets which keys the map accepts (`docs/specs/map-key-types.md` §5).
     *
     * A token that opens no value fails in [parseValue], as it does as a list element.
     */
    private fun parseMapKey(): Value = candidateToKey(parseListOrMapCandidate())

    /**
     * [key] as the message `expected ':' after map key '<key>'` shows it. A block shows its head, if any, and `{...}`.
     * This spelling of a block is stable, since other modules spell a block the same way in their messages.
     */
    private fun keyDisplay(key: Value): String = when (key) {
        is IdentifierValue -> key.name
        is StringValue -> key.value
        is IntValue -> key.value.toString()
        is FloatValue -> renderDouble(key.value)
        is BoolValue -> key.value.toString()
        is SymbolValue -> ":" + key.value
        is NamedBlock -> key.head.headText() + " {...}"
        is AnonymousBlock -> "{...}"
        is ListValue, is MapValue -> "[...]"
    }

    /**
     * The [`///` run][DocComment] at the current token, or null when there is none. Consumes the run, and reads no
     * token after it.
     *
     * A run documents the item after it, at the four positions of `docs/specs/xdl-doc-comments.md` §3. The section
     * also states the error for a run with no item after it.
     *
     * It reads one run, so a second run before an item is a syntax error at each position. Whether two runs may
     * document one item is an open question of §3.
     */
    private fun collectDocComment(): DocComment? {
        if (!at(TokenKind.DOC_COMMENT)) return null
        val t = advance()
        return DocComment(text = payloadOf(t) as String, loc = locOf(t), endLoc = endOf(t))
    }

    /**
     * Fails when the current token is a [`///` run][DocComment], at the start of a value, where
     * `docs/specs/xdl-doc-comments.md` §3 attaches none. A run here stands before the value of a property or of a map
     * entry, or after another run. At the four positions of §3, [collectDocComment] consumes the run before the item.
     */
    private fun rejectStrayDocComment() {
        if (at(TokenKind.DOC_COMMENT)) {
            failTok(peek(), "unexpected doc comment; doc comments must precede a top-level body, property, map entry, or list element")
        }
    }

    /**
     * Whether the call consumed any separator, a [TokenKind.NEWLINE] or a [TokenKind.COMMA] (`README.md`,
     * "Separators And Newlines").
     */
    private fun consumeSeparators(): Boolean {
        var seen = false
        while (at(TokenKind.NEWLINE) || at(TokenKind.COMMA)) {
            advance()
            seen = true
        }
        return seen
    }

    private fun skipNewlines() {
        while (at(TokenKind.NEWLINE)) advance()
    }

    /**
     * The result of [body], which parses the inside of the list, map or block that the token at [open] opens. Past
     * [MAX_NESTING_DEPTH] nested containers, the parse fails at that token with a located [xdl.text.ParseException].
     *
     * Without the limit, a deep enough nesting such as `[[[…` or `p { p { …` would overflow the stack.
     * [Parser.parse] catches only a `ParseException`, which a stack overflow is not.
     */
    private inline fun <T> nested(open: Int, body: () -> T): T {
        if (++depth > MAX_NESTING_DEPTH) failTok(open, "nesting too deep")
        try {
            return body()
        } finally {
            depth--
        }
    }

    // region Kind reads
    private fun peekKind(): TokenKind = tokens.kind(pos)

    private fun peekKindAt(idx: Int): TokenKind? = if (idx in 0 until tokens.size) tokens.kind(idx) else null

    /**
     * Whether the current token is of [kind].
     *
     * Deliberate: it compares the stored ordinal, with no lookup of the [TokenKind] as in [peekKind]. Most kind tests
     * written in the parser are calls to it.
     */
    private fun at(kind: TokenKind): Boolean = tokens.kindOrdinal(pos) == kind.ordinal

    private fun kindOf(i: Int): TokenKind = tokens.kind(i)
    // endregion

    // region Error helpers
    /**
     * Fails with [message] at the current token or, at the end of input, at the end of the previous token.
     * [failExpectingClose] reports at the end of the source instead.
     */
    private fun failExpectedAfter(message: String): Nothing {
        if (at(TokenKind.EOF)) {
            val loc = previousEnd()
            fail(loc, loc, message)
        } else {
            failTok(peek(), message)
        }
    }

    /** Fails at the current token or, at the end of input, at the end of the source. */
    private fun failExpectingClose(closer: String): Nothing {
        val t = peek()
        if (kindOf(t) == TokenKind.EOF) {
            fail(locOf(t), locOf(t), "unexpected end of input; expected '$closer'")
        }
        failTok(t, "expected '$closer'")
    }

    private fun tokenDisplay(i: Int): String = when (kindOf(i)) {
        TokenKind.EOF -> "end of input"
        TokenKind.IDENT -> payloadOf(i) as String
        else -> tokenText(i)
    }

    /** Whether [kind] is a reserved keyword, which is never a name (`README.md`, "Names And Keywords"). */
    private fun isReservedKeyword(kind: TokenKind): Boolean = when (kind) {
        TokenKind.TRUE, TokenKind.FALSE -> true
        else -> false
    }
    // endregion

    /** The constants of [ParserImpl]. It is internal so that the tests of this module can read [MAX_NESTING_DEPTH]. */
    internal companion object {
        /**
         * The deepest nesting of lists, maps and blocks inside a top-level body that [nested] accepts. The `.xdl` files
         * tracked in the repository nest at most 5 deep.
         *
         * It is below the depths at which the recursion overflowed a thread stack in a measurement. The depth of an
         * overflow varies with the stack size, the kind of container and the state of the just-in-time compiler. With
         * the limit raised, the parser read nested lists, maps and records with Temurin 17.0.20.1 on aarch64 Linux.
         * Each parse ran on a new thread with a 1 MB or a 2 MB stack, and was one of these:
         *
         * - the first parse of a JVM;
         * - a parse after 4,000 parses at a depth of 50;
         * - one parse of a run in one JVM, each parse 50 levels deeper than the parse before it.
         *
         * The overflows were at depths from about 750 to 20,800. The lowest were in a run on a 1 MB stack, while the
         * just-in-time compiler was compiling the parser. Nested records overflowed at a depth of 750, nested lists at
         * 800 and nested maps at 1,000.
         */
        const val MAX_NESTING_DEPTH = 512
    }
}
