package xdl.lsp

import xdl.lsp.internal.cursorInStringLiteral
import xdl.lsp.internal.skipLineComment
import xdl.text.Located
import xdl.text.skipStringLiteral

/**
 * The completion position of a cursor in a `.xdl` document: the body that holds it, or a value position in a body.
 * [probe] reads it only from the text. Where the probe gives [NotInBody], [EffectiveCompletionContext] reads it from
 * the effective tree of the document. [Completions.computeFor] offers the items of each position.
 *
 * A body context holds the names that its body supplies, which completion does not offer again. For [probe], they are
 * the names written in the body before the block of the cursor closes. The context of that block then holds the names
 * after the cursor too. The context of a body around it holds only those before the cursor.
 */
sealed interface CompletionContext {

    // region Contexts
    /** The body of a top-level block, `app { | }`. */
    data class TopLevelBody(
        /**
         * The head of the block. [probe] gives it as written, qualified when the author qualified it (`a.app`), and
         * [EffectiveCompletionContext] gives the root's bare block name.
         */
        val blockName: String,
        val suppliedNames: Set<String>,
    ) : CompletionContext

    /**
     * The body of a typed record, a block whose head is at a value position. The head follows the name of a property,
     * as in `prop Rec { | }`, or stands in a row of a `[ … ]`. A rule of a `[default]` list or a `[String: default]`
     * map is one, since its head is at a list element or a map value.
     */
    data class TypedRecordValue(
        /**
         * The last component of the head as written, or the simple name of the record when [EffectiveCompletionContext]
         * builds the context.
         */
        val recordName: String,
        val suppliedNames: Set<String>,
        /**
         * The context of the body around the block, through which completion reads the type of
         * [enclosingPropertyName]. It is [NotInBody] when [EffectiveCompletionContext] builds the context.
         */
        val parentBody: CompletionContext = NotInBody,
        /**
         * The property of [parentBody] whose `[ … ]` holds the block, at any depth of brackets, such as `deps` in
         * `deps [ Dep { | } ]`. Completion reads its type, since a block in a `[default]` or `[String: default]` slot
         * is a rule and not a typed record. It is null for a block written as the value of a property,
         * `prop Rec { | }`, and when no body holds the block.
         */
        val enclosingPropertyName: String? = null,
        /**
         * The components of the head as written, in source order, such as `["a.T", "B"]` for `a.T & B { | }`. The head
         * of a rule is a scope expression (`docs/specs/defaults-as-typed-data.md` §3.1). The body of a compound rule
         * resolves against every component. [EffectiveCompletionContext] gives none.
         *
         * Today a newline after a `&` ends the row, and only the components after it are here; see the `TODO` at the
         * newline in [probe].
         */
        val compoundNames: List<String> = emptyList(),
        /**
         * The key of the map entry whose value the block is, when the key is a bare identifier, such as `myLib` in
         * `myLib: javaLib { | }`. In a `[String: default]` map, it is the name of the preset that the rule defines.
         * Completion in the rule's body does not offer that name, since a self-reference is a cycle
         * (`docs/specs/presets-spec.md` §14). It is null in a list, and outside the row of a map.
         */
        val ruleKeyName: String? = null,
    ) : CompletionContext

    /**
     * The body of a block whose head is one name at a property-name position, `ext { | }`. Its text is the same for an
     * extension activation and for the value of a property of [parentBody], a record or an op record.
     * [Completions.computeFor] resolves [extensionBlockName] against the registry.
     */
    data class ExtensionBody(
        val extensionBlockName: String,
        val suppliedNames: Set<String>,
        val parentBody: CompletionContext = NotInBody,
    ) : CompletionContext

    /**
     * A value position of the property [propertyName]: its value, `port |`, or an element or an entry of the `[ … ]`
     * of its value, `deps [ | ]`.
     */
    data class ValuePosition(
        val propertyName: String,
        /**
         * The nearest named body around the cursor. [anonChain] leads from it to the anonymous block that holds
         * [propertyName], when there is one.
         */
        val body: CompletionContext,
        /**
         * One entry for each `[ … ]` between [propertyName] and the cursor, outermost first. An entry is true after
         * the `:` of its row, at a map value, else false, at a list element or a map key. The path is empty at the
         * value of the property.
         */
        val bracketPath: List<Boolean> = emptyList(),
        /**
         * The steps from [body] into the anonymous blocks around the cursor, outermost first. In
         * `versionCatalog { libraries [k: { version | }] }`, it is one step, `libraries` with the path `[true]`, to the
         * block that holds `version`. [propertyName] and [bracketPath] resolve in the block that the last step
         * reaches. When that block may still be several records, they resolve only where all of them declare the
         * property with one type.
         */
        val anonChain: List<AnonStep> = emptyList(),
        /**
         * Whether the cursor is after a `&` of its row in a `[ … ]`, as in `A & |` or `A & B |`. At the head of a rule
         * of a `[default]` list, completion then offers only traits (`docs/specs/defaults-as-typed-data.md` §3.1).
         *
         * Today a newline after the `&` clears it; see the `TODO` at the newline in [probe].
         */
        val ruleHeadCompound: Boolean = false,
        /**
         * The components written in the row before the cursor, as written, such as `["A"]` in `A & |`. It is empty
         * when [ruleHeadCompound] is false. Completion leaves out each trait that one of them names, since a component
         * that repeats a trait is an error (`docs/specs/defaults-as-typed-data.md` §3.1).
         */
        val ruleHeadWritten: List<String> = emptyList(),
        /**
         * The key of the row, when it is a bare identifier, such as `myLib` in `presets [ myLib: | ]`. In a
         * `[String: default]` map, it is the name of the preset that a rule here defines. Completion at the head does
         * not offer that name, since a rule whose head names itself is a cycle (`docs/specs/presets-spec.md` §14 and
         * §17.3). [TypedRecordValue.ruleKeyName] is the same key, read when the rule's `{` opens. It is null outside
         * the row of a map.
         */
        val ruleKeyName: String? = null,
        /**
         * The dotted name that the cursor is in, such as `a.wid|`, or `a.|` after a trailing dot. The probe sets it
         * wherever a dot of the name stands before the cursor. What completion offers for it depends on the position
         * (`docs/specs/defaults-as-typed-data.md` §3.1). It is null in a symbol literal, `:a.b`, whose dots are part of
         * the literal ([symbolPartial]).
         */
        val qualifiedPartial: QualifiedPartial? = null,
        /**
         * The symbol literal that the cursor is in, from its `:` to the cursor, which every item at this position
         * replaces (`replacingSymbol` in `Completions.kt`). It is null elsewhere, right before the `:` of a symbol too.
         */
        val symbolPartial: SymbolPartial? = null,
    ) : CompletionContext

    /** The typed part of a symbol literal, from its `:` at [loc] to the cursor at [endLoc]. */
    data class SymbolPartial(override val loc: Int, override val endLoc: Int) : Located

    /**
     * A dotted name with the cursor in its last typed segment, `p1.….pk.seg|`, where `seg` may be empty, as in `a.|`.
     * Typing the `.` does not open completion (`docs/specs/defaults-as-typed-data.md` §3.1).
     */
    data class QualifiedPartial(
        /** The segments before the last dot before the cursor, such as `["a", "b"]` in `a.b.c|`. */
        val qualifier: List<String>,
        /**
         * The start of the span that an item replaces, right after that dot. The span runs past the cursor to the end
         * of the dotted name. An item accepted in the middle of a name then leaves no part of the old segment. For a
         * cursor in an inner segment, as in `a.b|c.d`, the span holds the later segments too.
         */
        override val loc: Int,
        /** The exclusive end of the span that an item replaces, the end of the dotted name. */
        override val endLoc: Int,
    ) : Located

    /**
     * One step from a body into an anonymous block: the body's property [propertyName], and the `[ … ]` of its value
     * that hold the block ([bracketPath]). The path has the form of [ValuePosition.bracketPath].
     */
    data class AnonStep(
        val propertyName: String,
        val bracketPath: List<Boolean> = emptyList(),
        /**
         * The property names written in the block, as a body context holds them ([CompletionContext]). When the step
         * ends at a union, completion chooses a record branch by them, as structural inference does, except for a lone
         * record branch. The evaluator takes a lone record branch with no test of the keys
         * ([xdl.eval.SchemaRegistry.selectUniqueBestRecordBranch]).
         *
         * Today the last step of a [ValuePosition]'s chain holds only the names before the cursor; see the `TODO` in
         * [probe].
         */
        val suppliedKeys: Set<String> = emptySet(),
    )

    /**
     * The property-name position of an anonymous block, such as `items [{ | }]` or `libraries [k: { | }]`.
     *
     * As the parent body of a block in it, it lets completion resolve a property of the anonymous block, such as
     * `tags` in `libraries [k: { tags { | } }]`.
     */
    data class AnonymousElement(
        /** The nearest named body around the block, never another [AnonymousElement]. */
        val anchor: CompletionContext,
        /**
         * The steps from [anchor] to the block, as in [ValuePosition.anonChain], the last of which reaches the block.
         * The block is the record at the end of the chain, or each record that the branches of a union leave it to be.
         */
        val anonChain: List<AnonStep>,
        val suppliedNames: Set<String>,
    ) : CompletionContext

    /**
     * The top level of the document, outside every block. [qualifiedPartial] is the dotted name that the cursor is in,
     * as in [ValuePosition.qualifiedPartial], since the head of a top-level body may be qualified
     * (`docs/specs/root-block-names.md` §1.3).
     *
     * Deliberate: a dotted name here is this context and not [NotInBody]. [EffectiveCompletionContext] is consulted at
     * [NotInBody], and gives a body context for a cursor in the head of a top-level body. Completion would then offer
     * bare names after the dots.
     */
    data class TopLevel(val qualifiedPartial: QualifiedPartial? = null) : CompletionContext

    /**
     * A dotted name in a body at no value position, such as at a property-name position, `host { x.| }`. No qualified
     * name is legal there, since a property name and the block name of an extension are bare. An item offered there
     * would follow the dots and write an error.
     *
     * Deliberate: it is not [NotInBody], for the reason in the `Deliberate:` of [TopLevel].
     */
    data object NoQualifiedName : CompletionContext

    /** A position that the probe does not classify, such as in a string or in a comment. */
    data object NotInBody : CompletionContext
    // endregion

    companion object {
        // region Probe
        /**
         * The context of [cursor] in [text], which a scan from the start of the text reads with a stack of frames
         * ([BodyFrame]). A `{` opens a block whose kind the tokens before it set:
         *
         * - at the top level: a [TopLevelBody];
         * - after a name at a value position, the second of two names or a name in a row of a `[ … ]`: a
         *   [TypedRecordValue];
         * - after one name at a property-name position: an [ExtensionBody];
         * - after no name: an [AnonymousElement], or [NotInBody] when no property holds the block.
         *
         * The scan goes on past the cursor until the frame of the cursor closes, so that the names after the cursor
         * are supplied too. In a `[ … ]`, the probe follows each row. The [ValuePosition.bracketPath] that it gives
         * says, at each level, whether the cursor is before or after the `:` of the row. A cursor in a string
         * ([skipStringLiteral]) or a `//` comment gives [NotInBody], except at the end of a comment; see the `TODO` at
         * the comment.
         */
        fun probe(text: String, cursor: Int): CompletionContext {
            var pos = 0
            val stack = ArrayDeque<BodyFrame>()
            var preBraceIdent: String? = null
            var preBraceIdentAtValuePos = false
            var cursorFrame: BodyFrame? = null
            // The body frames at the cursor, outermost first. The list holds the frames and not copies, so their
            // supplied names go on growing as the scan reads past the cursor.
            var cursorBodyChain: List<BodyFrame.Container> = emptyList()
            var cursorBodyIdxInChain: Int = -1
            var cursorAnchorIdxInChain: Int = -1
            var cursorPendingValueProperty: String? = null
            var cursorBracketPath: List<Boolean> = emptyList()
            var cursorAnonChain: List<AnonStep> = emptyList()
            var cursorRuleHeadCompound = false
            var cursorRuleHeadWritten: List<String> = emptyList()
            var cursorRuleKeyName: String? = null
            var cursorQualifiedPartial: QualifiedPartial? = null
            var cursorSymbolPartial: SymbolPartial? = null
            var cursorCaptured = false

            fun captureCursor() {
                if (cursorCaptured) return
                cursorCaptured = true
                cursorFrame = stack.lastOrNull()
                val row = cursorFrame as? BodyFrame.Brackets
                cursorRuleHeadCompound = row?.seenAmpersand ?: false
                // A copy, since the scan adds the components after the cursor to the row's list.
                if (row != null && cursorRuleHeadCompound) cursorRuleHeadWritten = row.headNames.toList()
                cursorRuleKeyName = (cursorFrame as? BodyFrame.Brackets)?.rowKey
                val cursorBodyIdx = stack.indexOfLast { it is BodyFrame.Container }
                val cursorBody = if (cursorBodyIdx >= 0) stack[cursorBodyIdx] as BodyFrame.Container else null
                cursorPendingValueProperty = cursorBody?.pendingValueProperty
                cursorBracketPath = if (cursorFrame is BodyFrame.Brackets && cursorBodyIdx < stack.size - 1) {
                    bracketPathOf(stack, cursorBodyIdx + 1, stack.size)
                } else {
                    emptyList()
                }
                cursorBodyChain = stack.filterIsInstance<BodyFrame.Container>()
                cursorBodyIdxInChain = if (cursorBody != null) cursorBodyChain.indexOf(cursorBody) else -1
                cursorAnchorIdxInChain = (cursorBodyIdxInChain downTo 0).firstOrNull {
                    !cursorBodyChain[it].isAnonymous
                } ?: -1
                val anchorIdx = if (cursorAnchorIdxInChain >= 0) {
                    stack.indexOf(cursorBodyChain[cursorAnchorIdxInChain])
                } else -1
                // TODO: Give the last step of the chain the names written after the cursor too, as the last step of
                // an `AnonymousElement` has them. Today `buildAnonChain` copies them here, at the cursor. In
                // `items [{ a 1, x |, b 2 }]`, the step holds `a` and `x` and not `b`, and the choice of a record
                // branch of a union does not read `b`.
                cursorAnonChain = if (anchorIdx >= 0 && anchorIdx < cursorBodyIdx) {
                    buildAnonChain(stack, anchorIdx, cursorBodyIdx)
                } else emptyList()
            }

            while (pos < text.length) {
                if (!cursorCaptured && pos >= cursor) {
                    captureCursor()
                    if (cursorFrame == null) return TopLevel(cursorQualifiedPartial)
                }
                val c = text[pos]
                when {
                    // TODO: Keep the row of a compound head across a newline after its `&`, which the parser accepts
                    // there (`README.md`, "Separators And Newlines"). Today the newline starts a new row. The head
                    // then loses the components before it, and `ruleHeadCompound` is false for a cursor after it.
                    c == '\n' || c == ',' -> {
                        stack.lastOrNull()?.startEntry()
                        pos++
                    }
                    c.isWhitespace() -> pos++
                    c == '{' -> {
                        val kind = when {
                            stack.isEmpty() -> ContainerKind.TopLevel
                            preBraceIdentAtValuePos -> ContainerKind.TypedRecord
                            else -> ContainerKind.Other
                        }
                        val headSnapshot = if (kind == ContainerKind.TypedRecord) {
                            (stack.lastOrNull() as? BodyFrame.Brackets)?.headNames
                                ?.toList()?.takeIf { it.isNotEmpty() }
                                ?: listOf(preBraceIdent ?: "")
                        } else {
                            emptyList()
                        }
                        val ruleKeySnapshot = if (kind == ContainerKind.TypedRecord) {
                            (stack.lastOrNull() as? BodyFrame.Brackets)?.rowKey
                        } else {
                            null
                        }
                        // Read before the `when` below clears the pending property of the body around the block. Only
                        // an anonymous block (`Container.isAnonymous`) reads them.
                        val parentContainerIdx = stack.indexOfLast { it is BodyFrame.Container }
                        val arrivalProperty = if (parentContainerIdx >= 0) {
                            (stack[parentContainerIdx] as BodyFrame.Container).pendingValueProperty
                        } else null
                        val arrivalBracketPath = if (parentContainerIdx >= 0) {
                            bracketPathOf(stack, parentContainerIdx + 1, stack.size)
                        } else emptyList()
                        when (val parent = stack.lastOrNull()) {
                            is BodyFrame.Brackets -> parent.keyCandidateConsumed = true
                            is BodyFrame.Container -> parent.pendingValueProperty = null
                            null -> Unit
                        }
                        stack.addLast(
                            BodyFrame.Container(
                                blockName = preBraceIdent ?: "",
                                kind = kind,
                                atPropertyNamePos = true,
                                headNames = headSnapshot,
                                arrivalProperty = arrivalProperty,
                                arrivalBracketPath = arrivalBracketPath,
                                ruleKeyName = ruleKeySnapshot,
                            )
                        )
                        preBraceIdent = null
                        preBraceIdentAtValuePos = false
                        pos++
                    }
                    c == '}' -> {
                        if (stack.lastOrNull() is BodyFrame.Container) {
                            val popped = stack.removeLast()
                            stack.lastOrNull()?.endValue()
                            preBraceIdent = null
                            preBraceIdentAtValuePos = false
                            pos++
                            // TODO: Read the names written after that block in a body around the block of the cursor.
                            // Today the scan ends when that block closes. In `us [{ nested [{ | }], b 2 }]`, the step
                            // of `us` lacks `b`, and completion in the inner block offers nothing.
                            if (popped === cursorFrame) break
                        } else {
                            pos++
                        }
                    }
                    c == '[' -> {
                        // The pending property of the body stays set until `]`, so that a cursor in the `[ … ]` is at
                        // its value position.
                        stack.addLast(BodyFrame.Brackets())
                        preBraceIdent = null
                        preBraceIdentAtValuePos = false
                        pos++
                    }
                    c == ']' -> {
                        if (stack.lastOrNull() is BodyFrame.Brackets) {
                            val popped = stack.removeLast()
                            stack.lastOrNull()?.endValue()
                            preBraceIdent = null
                            preBraceIdentAtValuePos = false
                            pos++
                            if (popped === cursorFrame) break
                        } else {
                            pos++
                        }
                    }
                    c == '"' -> {
                        val skipEnd = skipStringLiteral(text, pos)
                        if (cursorInStringLiteral(text, pos, skipEnd, cursor)) return NotInBody
                        pos = skipEnd
                        stack.lastOrNull()?.endValue()
                    }
                    // TODO: Read a cursor at the end of a `//` comment, before its newline or at the end of input, as
                    // in the comment. The probe of a `.xdls` document reads it so (`SchemaCompletionContext.probe`).
                    // Today the cursor there is past the comment, and completion offers the names of the body while
                    // the author types the comment.
                    c == '/' && pos + 1 < text.length && text[pos + 1] == '/' -> {
                        val skipEnd = skipLineComment(text, pos)
                        if (cursor in pos..<skipEnd) return NotInBody
                        pos = skipEnd
                    }
                    // In the configuration language, a `&` appears only between the components of a block head.
                    c == '&' -> {
                        (stack.lastOrNull() as? BodyFrame.Brackets)?.seenAmpersand = true
                        pos++
                    }
                    // A `:` followed by an identifier start opens a symbol literal, one token with its dots (`:a.b`),
                    // which is a value and never a head. The probe reads it whole, as it reads a string. Its dots then
                    // make no qualified partial, and a cursor in it is at the value position that it fills.
                    //
                    // Deliberate: the probe reads a `:` right before the cursor the same way, as a literal whose name
                    // is not typed yet. Read as another character, the `:` would leave the cursor at the property-name
                    // position of the body.
                    //
                    // After the key of a row, as in `[k:v]`, the probe reads the `:` as the separator of the row (the
                    // `else` arm below). The lexer of `:xdl-data` reads a symbol there.
                    c == ':' && (pos + 1 == cursor || pos + 1 < text.length && isIdentStart(text[pos + 1])) &&
                        (stack.lastOrNull() as? BodyFrame.Brackets)?.keyCandidateConsumed != true -> {
                        val symbolStart = pos
                        pos++
                        while (pos < text.length && isSymbolPart(text[pos])) pos++
                        preBraceIdent = null
                        preBraceIdentAtValuePos = false
                        if (cursor in symbolStart + 1..pos) {
                            cursorSymbolPartial = SymbolPartial(symbolStart, cursor)
                            if (!cursorCaptured) captureCursor()
                            (stack.lastOrNull() as? BodyFrame.Container)?.atPropertyNamePos = false
                            continue
                        }
                        stack.lastOrNull()?.endValue()
                    }
                    isIdentStart(c) -> {
                        val identStart = pos
                        while (pos < text.length && isIdentPart(text[pos])) pos++
                        // Deliberate: a dotted name is one name here, since a component of a head may be qualified
                        // (`docs/specs/defaults-as-typed-data.md` §3.1). Read as two names, `a.Dep { | }` in a row
                        // would be a compound head of two components, and its body would complete nothing.
                        //
                        // Only a name reaches this arm with a dot that an identifier start follows. A float starts with
                        // a digit, and the probe skips a string. The arm above reads a symbol literal, except after a
                        // row's key.
                        while (pos + 1 < text.length && text[pos] == '.' && isIdentStart(text[pos + 1])) {
                            pos++
                            while (pos < text.length && isIdentPart(text[pos])) pos++
                        }
                        val identEnd = pos
                        // The name that holds the cursor, or ends at it, is the name that the author is typing. It is
                        // not supplied, since the client filters the items by it. Its end is included, so that
                        // `prop tr|` is at the value position of `prop`.
                        //
                        // A dot before the cursor makes the name a qualified partial, and so does a cursor right after
                        // a trailing dot, `x.|`. That case has a condition of its own, since the loop above stops at a
                        // dot that no identifier start follows. The `else` arm then reads the dot.
                        val afterTrailingDot = identEnd < text.length && text[identEnd] == '.' && cursor == identEnd + 1
                        if (cursor in identStart..identEnd || afterTrailingDot) {
                            val runEnd = if (afterTrailingDot) cursor else identEnd
                            cursorQualifiedPartial = qualifiedPartialOf(text, identStart, runEnd, cursor)
                            if (!cursorCaptured) captureCursor()
                            (stack.lastOrNull() as? BodyFrame.Container)?.atPropertyNamePos = false
                            preBraceIdent = null
                            preBraceIdentAtValuePos = false
                            continue
                        }
                        val ident = text.substring(identStart, identEnd)
                        when (val frame = stack.lastOrNull()) {
                            is BodyFrame.Brackets -> {
                                frame.keyCandidateConsumed = true
                                frame.headNames += ident
                                preBraceIdent = ident
                                preBraceIdentAtValuePos = true
                            }
                            is BodyFrame.Container -> {
                                if (frame.atPropertyNamePos) {
                                    frame.suppliedNames.add(ident)
                                    frame.atPropertyNamePos = false
                                    frame.pendingValueProperty = ident
                                    preBraceIdent = ident
                                    preBraceIdentAtValuePos = false
                                } else {
                                    frame.pendingValueProperty = null
                                    preBraceIdent = ident
                                    preBraceIdentAtValuePos = true
                                }
                            }
                            null -> {
                                preBraceIdent = ident
                                preBraceIdentAtValuePos = true
                            }
                        }
                    }
                    else -> {
                        pos++
                        when (val frame = stack.lastOrNull()) {
                            is BodyFrame.Brackets -> {
                                if (c == ':' && frame.keyCandidateConsumed) {
                                    // The separator of the row, after its key. A block after it, as in `[k: { … }]`,
                                    // is the anonymous value of the entry, not a typed record named `k`. A row of a
                                    // list has no `:`.
                                    //
                                    // Deliberate: the key moves from `headNames` to `rowKey`. Left in `headNames`, the
                                    // key would make the head of a named rule compound, which that head never is
                                    // (`docs/specs/presets-spec.md` §4).
                                    frame.rowKey = frame.headNames.singleOrNull()
                                    frame.headNames.clear()
                                    frame.seenRowColon = true
                                    frame.keyCandidateConsumed = false
                                    preBraceIdent = null
                                    preBraceIdentAtValuePos = false
                                } else if (c.isDigit() || c == '-') {
                                    // A digit starts a number. A `-` starts no token of the lexer of `:xdl-data`, and
                                    // the probe reads it as a value too. No other character here starts a value, since
                                    // the arm above reads a symbol literal.
                                    frame.endValue()
                                }
                            }
                            is BodyFrame.Container -> frame.endValue()
                            null -> Unit
                        }
                    }
                }
            }
            if (!cursorCaptured) captureCursor()
            // The probe builds the contexts after the scan, so that the supplied names of the block of the cursor hold
            // those after the cursor too.
            val cursorBodyContext =
                if (cursorBodyIdxInChain < 0) TopLevel(cursorQualifiedPartial)
                else buildBodyContext(cursorBodyChain, cursorBodyIdxInChain)
            val cursorAnchorContext =
                if (cursorAnchorIdxInChain < 0) NotInBody
                else buildBodyContext(cursorBodyChain, cursorAnchorIdxInChain)
            if (cursorPendingValueProperty != null && cursorAnchorContext !is NotInBody) {
                return ValuePosition(
                    cursorPendingValueProperty!!,
                    cursorAnchorContext,
                    cursorBracketPath,
                    cursorAnonChain,
                    cursorRuleHeadCompound,
                    cursorRuleHeadWritten,
                    cursorRuleKeyName,
                    cursorQualifiedPartial,
                    cursorSymbolPartial,
                )
            }
            if (cursorQualifiedPartial != null && cursorBodyContext !is TopLevel) return NoQualifiedName
            return cursorBodyContext
        }

        /**
         * The [QualifiedPartial] of the dotted name from [runStart] to before [runEnd] for a cursor in it, or right
         * after its trailing dot, where [runEnd] is the cursor.
         */
        private fun qualifiedPartialOf(text: String, runStart: Int, runEnd: Int, cursor: Int): QualifiedPartial? {
            val typed = text.substring(runStart, cursor)
            val lastDot = typed.lastIndexOf('.')
            if (lastDot < 0) return null
            return QualifiedPartial(typed.substring(0, lastDot).split('.'), runStart + lastDot + 1, runEnd)
        }
        // endregion

        // region Contexts from frames
        /**
         * The [ValuePosition.anonChain] from the anchor body at [anchorIdx] to the body of the cursor at
         * [cursorBodyIdx]. It has one [AnonStep] for each anonymous block between them, with the names that the block
         * holds at the cursor. It is empty when a named block, or a body with no pending property, stands between them.
         */
        private fun buildAnonChain(
            stack: ArrayDeque<BodyFrame>,
            anchorIdx: Int,
            cursorBodyIdx: Int,
        ): List<AnonStep> {
            val chain = mutableListOf<AnonStep>()
            var prevBodyIdx = anchorIdx
            var i = anchorIdx + 1
            while (i <= cursorBodyIdx) {
                val frame = stack[i]
                when {
                    frame is BodyFrame.Brackets -> i++
                    frame is BodyFrame.Container && frame.kind == ContainerKind.Other && frame.isAnonymous -> {
                        val prev = stack[prevBodyIdx] as? BodyFrame.Container ?: return emptyList()
                        val step = prev.pendingValueProperty ?: return emptyList()
                        val brackets = bracketPathOf(stack, prevBodyIdx + 1, i)
                        chain += AnonStep(step, brackets, frame.suppliedNames.toSet())
                        prevBodyIdx = i
                        i++
                    }
                    else -> return emptyList()
                }
            }
            return chain
        }

        /**
         * The [ValuePosition.bracketPath] of the frames `stack[from until to]`: the
         * [BodyFrame.Brackets.seenRowColon] of each list or map among them, outermost first.
         */
        private fun bracketPathOf(stack: List<BodyFrame>, from: Int, to: Int): List<Boolean> = buildList {
            for (i in from until to) (stack[i] as? BodyFrame.Brackets)?.let { add(it.seenRowColon) }
        }

        /**
         * The context of the body `chain[bodyIdx]`, with the context of each body around it. [chain] holds the body
         * frames at the cursor, outermost first.
         */
        private fun buildBodyContext(chain: List<BodyFrame.Container>, bodyIdx: Int): CompletionContext {
            // Only the call for a parent body reaches this, since the calls in `probe` pass no negative index. A parent
            // body carries no partial of the cursor.
            if (bodyIdx < 0) return TopLevel()
            val frame = chain[bodyIdx]
            if (frame.isAnonymous) return anonymousElementContext(chain, bodyIdx, frame)
            return when (frame.kind) {
                ContainerKind.TopLevel -> TopLevelBody(frame.blockName, frame.suppliedNames.toSet())
                ContainerKind.TypedRecord -> TypedRecordValue(
                    recordName = frame.blockName,
                    suppliedNames = frame.suppliedNames.toSet(),
                    parentBody = buildBodyContext(chain, bodyIdx - 1),
                    // `chain` holds no `Brackets` frame, so the body before this one is the body around the `[ … ]`
                    // that holds the record.
                    enclosingPropertyName = chain.getOrNull(bodyIdx - 1)?.pendingValueProperty,
                    compoundNames = frame.headNames,
                    ruleKeyName = frame.ruleKeyName,
                )
                ContainerKind.Other ->
                    ExtensionBody(frame.blockName, frame.suppliedNames.toSet(), buildBodyContext(chain, bodyIdx - 1))
            }
        }

        /**
         * The context of the anonymous block [frame], which is `chain[bodyIdx]`. It adds one step to the
         * [AnonymousElement] of the body around it, as in `items [{ nested [{ | }] }]`, or starts one at a named body.
         * It is [NotInBody] when the body around it is [NotInBody], and when the block has no
         * [BodyFrame.Container.arrivalProperty], as in `x { { | } }` or at the top level.
         */
        private fun anonymousElementContext(
            chain: List<BodyFrame.Container>,
            bodyIdx: Int,
            frame: BodyFrame.Container,
        ): CompletionContext {
            val arrivalProperty = frame.arrivalProperty ?: return NotInBody
            val hop = AnonStep(arrivalProperty, frame.arrivalBracketPath, frame.suppliedNames.toSet())
            return when (val parent = buildBodyContext(chain, bodyIdx - 1)) {
                is AnonymousElement -> AnonymousElement(parent.anchor, parent.anonChain + hop, frame.suppliedNames.toSet())
                NotInBody -> NotInBody
                else -> AnonymousElement(parent, listOf(hop), frame.suppliedNames.toSet())
            }
        }
        // endregion

        // region Stack frames
        /**
         * A frame of the stack of [probe]: a block, `{ … }`, or a list or a map, `[ … ]`. A `}` closes only a
         * [Container] and a `]` only a [Brackets]. The probe skips a closer that does not match the frame on top.
         */
        private sealed interface BodyFrame {
            /**
             * Starts the next entry of this frame, the next property of a body or the next row of a list or a map. The
             * probe calls it at a newline or a comma.
             */
            fun startEntry()

            /** Records that this frame read a value, such as a string, or a block or a list that closed. */
            fun endValue()

            /** A block, `{ … }`, with the state of the property that it reads. */
            data class Container(
                /** The head of the block as written, the last component of a compound head, or empty with no head. */
                val blockName: String,
                val kind: ContainerKind,
                val suppliedNames: MutableSet<String> = mutableSetOf(),
                var atPropertyNamePos: Boolean,
                /**
                 * The property whose name the block read last, and whose value it has not read yet. A cursor in the
                 * block is then at the value position of the property.
                 */
                var pendingValueProperty: String? = null,
                /**
                 * The components of the head of a [ContainerKind.TypedRecord] block as written, in source order. They
                 * are the [Brackets.headNames] of the row at the `{`, or the name before the `{` outside a row. The
                 * list is empty for any other block.
                 */
                val headNames: List<String> = emptyList(),
                /**
                 * The pending property of the nearest body around the block when its `{` opened. It is null when there
                 * is no such body, or when the body has none (`x { { … } }`). Only an anonymous block ([isAnonymous])
                 * reads it, as the property of its step in the chain of an [AnonymousElement].
                 */
                val arrivalProperty: String? = null,
                /**
                 * The [AnonStep.bracketPath] of the step of [arrivalProperty]: the [Brackets.seenRowColon] of each
                 * frame between the body around the block and the block.
                 */
                val arrivalBracketPath: List<Boolean> = emptyList(),
                /**
                 * The [Brackets.rowKey] of the row at the `{` of a [ContainerKind.TypedRecord] block, or null for any
                 * other block; see [TypedRecordValue.ruleKeyName].
                 */
                val ruleKeyName: String? = null,
            ) : BodyFrame {
                /** Whether the block has no head, as `{ … }` in a list. */
                val isAnonymous: Boolean get() = blockName.isEmpty()

                override fun startEntry() {
                    atPropertyNamePos = true
                    pendingValueProperty = null
                }

                override fun endValue() {
                    atPropertyNamePos = false
                    pendingValueProperty = null
                }
            }

            /** A list or a map, `[ … ]`, with the state of its current row, an element or an entry. */
            data class Brackets(
                /** Whether the row has read a value or a name, after which a `:` is the separator of the row. */
                var keyCandidateConsumed: Boolean = false,
                var seenRowColon: Boolean = false,
                /**
                 * Whether the row has read a `&`, the separator of the components of a compound head. [startEntry]
                 * clears it with the rest of the row.
                 */
                var seenAmpersand: Boolean = false,
                /**
                 * The names that the row has read, as written, in source order. A map's row holds its key until the
                 * probe moves it to [rowKey] at the `:`, then the components of the head of the value. Only a compound
                 * head gives more than one.
                 */
                val headNames: MutableList<String> = mutableListOf(),
                /**
                 * The key of the row, which the probe moves from [headNames] at the `:` of the row when it is one
                 * name. It is null in a list, and in the row of a map before its `:`.
                 */
                var rowKey: String? = null,
            ) : BodyFrame {
                override fun startEntry() {
                    keyCandidateConsumed = false
                    seenRowColon = false
                    seenAmpersand = false
                    headNames.clear()
                    rowKey = null
                }

                override fun endValue() {
                    keyCandidateConsumed = true
                }
            }
        }

        /**
         * How the tokens before a `{` opened a [BodyFrame.Container]: at the top level, at a value position, or
         * otherwise ([Other]). [Other] follows one name at a property-name position, or no name.
         */
        private enum class ContainerKind { TopLevel, TypedRecord, Other }
        // endregion

        // region Character classes
        // The classes of the lexer of `:xdl-data` (`README.md`, "Names And Keywords"), except that these admit letters
        // and digits beyond ASCII.

        private fun isIdentStart(c: Char) = c.isLetter() || c == '_'
        private fun isIdentPart(c: Char) = c.isLetterOrDigit() || c == '_' || c == '-'

        /** Whether [c] continues a symbol literal: a character of an identifier, or a `.`, a trailing one included. */
        private fun isSymbolPart(c: Char) = isIdentPart(c) || c == '.'
        // endregion
    }
}
