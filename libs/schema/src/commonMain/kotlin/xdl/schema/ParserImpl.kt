package xdl.schema

import xdl.schema.ast.BodyBlock
import xdl.schema.ast.BoolLiteral
import xdl.schema.ast.ComparisonOp
import xdl.schema.ast.ComparisonPredicate
import xdl.schema.ast.DocComment
import xdl.schema.ast.ExtensionDecl
import xdl.schema.ast.FloatLiteral
import xdl.schema.ast.Identifier
import xdl.schema.ast.ImportDecl
import xdl.schema.ast.IntLiteral
import xdl.schema.ast.ListType
import xdl.schema.ast.LiteralValue
import xdl.schema.ast.MapType
import xdl.schema.ast.MatchesPredicate
import xdl.schema.ast.PackageDecl
import xdl.schema.ast.Predicate
import xdl.schema.ast.PredicateSubject
import xdl.schema.ast.PrimitiveKind
import xdl.schema.ast.PrimitiveType
import xdl.schema.ast.PropertyDecl
import xdl.schema.ast.QualifiedName
import xdl.schema.ast.RangeMembershipPredicate
import xdl.schema.ast.RecordDecl
import xdl.schema.ast.RefinedType
import xdl.schema.ast.SchemaFile
import xdl.schema.ast.SetMembershipPredicate
import xdl.schema.ast.StringLiteral
import xdl.schema.ast.SymbolLiteral
import xdl.schema.ast.RootDecl
import xdl.schema.ast.TopLevelDecl
import xdl.schema.ast.TraitDecl
import xdl.schema.ast.TypeAliasDecl
import xdl.schema.ast.TypeExpr
import xdl.schema.ast.TypeRef
import xdl.schema.ast.UnionBranch
import xdl.schema.ast.UnionType
import xdl.text.TokenCursor
import xdl.text.TokenList

/**
 * The recursive-descent parser of the schema language, one instance per [Parser.parse] call, over the tokens of
 * [Lexer]. It builds the [SchemaFile] AST, and stops at the first error with a located [xdl.text.ParseException],
 * which [Parser] returns as a [ParseResult.Invalid]. The position, the token reads and the failures are those of
 * [TokenCursor]; the reads of a [TokenKind], the error helpers and the grammar are here.
 */
internal class ParserImpl(
    source: String,
    tokens: TokenList,
) : TokenCursor(source, tokens) {
    /** The number of list and map types the current token is inside; see [nested]. */
    private var depth = 0

    fun parseFile(): SchemaFile {
        val pkg = if (at(TokenKind.PACKAGE)) parsePackageDecl() else null
        val imports = ArrayList<ImportDecl>()
        while (at(TokenKind.IMPORT)) imports += parseImportDecl()
        val decls = ArrayList<TopLevelDecl>()
        while (canStartDecl(peekKind())) {
            decls += parseTopLevelDecl()
        }
        if (!at(TokenKind.EOF)) {
            val anythingParsed = pkg != null || imports.isNotEmpty() || decls.isNotEmpty()
            val expected = if (anythingParsed) "end of input" else "a top-level declaration"
            failTok(peek(), "unexpected '${tokenDisplay(peek())}'; expected $expected")
        }
        return SchemaFile(pkg = pkg, imports = imports, decls = decls, loc = 0, endLoc = source.length)
    }

    private fun parsePackageDecl(): PackageDecl {
        val keyword = advance()
        val name = parseQualifiedName()
        return PackageDecl(name = name, loc = locOf(keyword), endLoc = name.endLoc)
    }

    private fun parseImportDecl(): ImportDecl {
        val keyword = advance()
        val name = parseQualifiedName()
        return ImportDecl(name = name, loc = locOf(keyword), endLoc = name.endLoc)
    }

    /**
     * A top-level declaration, with the [`///` run][DocComment] and the `closed` modifier before it, if any. The run
     * comes first, since it documents the declaration, which the modifier is part of. Before any token but the
     * keyword of a declaration that may have it ([TopLevelDecl], [takesClosed]), `closed` is a syntax error.
     *
     * Deliberate: it passes the modifier to the parse functions as its token index, not as a flag, because the
     * declaration's range starts at it ([declStart]).
     */
    private fun parseTopLevelDecl(): TopLevelDecl {
        val docs = collectDocComments()
        val modifier = if (at(TokenKind.CLOSED)) advance() else NO_MODIFIER
        val kind = peekKind()
        if (modifier != NO_MODIFIER && !takesClosed(kind)) {
            failTok(
                peek(),
                "unexpected '${tokenDisplay(peek())}' after 'closed'; " +
                    "expected 'root', 'record', 'trait' or 'extension'",
            )
        }
        return when (kind) {
            TokenKind.ROOT -> parseRootDecl(docs, modifier)
            TokenKind.RECORD -> parseRecordDecl(docs, modifier)
            TokenKind.TRAIT -> parseTraitDecl(docs, modifier)
            TokenKind.EXTENSION -> parseExtensionDecl(docs, modifier)
            TokenKind.TYPE -> parseTypeAliasDecl(docs)
            else -> failTok(peek(), "unexpected '${tokenDisplay(peek())}'; expected a top-level declaration")
        }
    }

    private fun canStartDecl(kind: TokenKind): Boolean =
        kind == TokenKind.DOC_COMMENT || kind == TokenKind.CLOSED || isDeclarationKeyword(kind)

    /** Whether the declaration a token of [kind] opens may have the `closed` modifier. */
    private fun takesClosed(kind: TokenKind): Boolean = when (kind) {
        TokenKind.ROOT, TokenKind.RECORD, TokenKind.TRAIT, TokenKind.EXTENSION -> true
        else -> false
    }

    /** The start of a declaration's range; see [TopLevelDecl]. */
    private fun declStart(modifier: Int, keyword: Int): Int =
        locOf(if (modifier == NO_MODIFIER) keyword else modifier)

    private fun parseRootDecl(docs: List<DocComment>, modifier: Int): RootDecl {
        val keyword = advance()
        // TODO: Say "root name" in the two messages of this name, as the other declarations say "<kind> name". Today
        // they say "block name", but this token is the root's declared name, such as `JavaLibrary`. The block name is
        // the name that `parseBodyBlock` reads.
        val name = expectIdentifier("expected block name")
        val traits = parseOptionalWithClause()
        if (!at(TokenKind.LBRACE)) failExpectedAfter("expected '{' after block name")
        advance()
        val body = parseBodyBlock()
        if (!at(TokenKind.RBRACE)) failExpectingClose("}")
        val close = advance()
        return RootDecl(
            docs = docs, name = name, traits = traits, root = body,
            loc = declStart(modifier, keyword), endLoc = endOf(close), closed = modifier != NO_MODIFIER,
        )
    }

    private fun parseRecordDecl(docs: List<DocComment>, modifier: Int): RecordDecl {
        val keyword = advance()
        val name = expectIdentifier("expected record name")
        val traits = parseOptionalWithClause()
        if (!at(TokenKind.LBRACE)) failExpectedAfter("expected '{' after record name")
        advance()
        val properties = parsePropertyList()
        if (!at(TokenKind.RBRACE)) failExpectingClose("}")
        val close = advance()
        return RecordDecl(
            docs = docs, name = name, traits = traits, properties = properties,
            loc = declStart(modifier, keyword), endLoc = endOf(close), closed = modifier != NO_MODIFIER,
        )
    }

    private fun parseTraitDecl(docs: List<DocComment>, modifier: Int): TraitDecl {
        val keyword = advance()
        val name = expectIdentifier("expected trait name")
        val (properties, end) = if (at(TokenKind.LBRACE)) {
            advance()
            val props = parsePropertyList()
            if (!at(TokenKind.RBRACE)) failExpectingClose("}")
            val close = advance()
            props to endOf(close)
        } else emptyList<PropertyDecl>() to name.endLoc
        return TraitDecl(
            docs = docs, name = name, properties = properties,
            loc = declStart(modifier, keyword), endLoc = end, closed = modifier != NO_MODIFIER,
        )
    }

    private fun parseExtensionDecl(docs: List<DocComment>, modifier: Int): ExtensionDecl {
        val keyword = advance()
        val name = expectIdentifier("expected extension name")
        val traits = parseOptionalWithClause()
        if (!at(TokenKind.FOR)) failExpectedAfter("expected 'for' after extension name")
        advance()
        val targetTraits = parseTraitList()
        if (!at(TokenKind.LBRACE)) failExpectedAfter("expected '{' after extension target")
        advance()
        val body = parseBodyBlock()
        if (!at(TokenKind.RBRACE)) failExpectingClose("}")
        val close = advance()
        return ExtensionDecl(
            docs = docs, name = name, traits = traits, targetTraits = targetTraits, root = body,
            loc = declStart(modifier, keyword), endLoc = endOf(close), closed = modifier != NO_MODIFIER,
        )
    }

    private fun parseOptionalWithClause(): List<TypeRef> =
        if (at(TokenKind.WITH)) {
            advance()
            parseTraitList()
        } else emptyList()

    private fun parseTraitList(): List<TypeRef> {
        val refs = ArrayList<TypeRef>()
        refs += parseTypeRef()
        while (at(TokenKind.AMP)) {
            advance()
            refs += parseTypeRef()
        }
        return refs
    }

    private fun parseTypeAliasDecl(docs: List<DocComment>): TypeAliasDecl {
        val keyword = advance()
        val name = expectIdentifier("expected type alias name")
        if (!at(TokenKind.EQUALS)) failExpectedAfter("expected '=' after type alias name")
        advance()
        val type = parseAliasRhs()
        return TypeAliasDecl(docs = docs, name = name, type = type, loc = locOf(keyword), endLoc = type.endLoc)
    }

    /**
     * The type on the right of `type X = …`, which may be a [UnionType] or a [RefinedType]; see each for when the
     * parser builds one. A `|` that no branch follows ends the union with no error.
     */
    private fun parseAliasRhs(): TypeExpr {
        if (!canStartBranch(peekKind())) failExpectedAfter("expected a type after '='")
        val first = parseUnionBranch()
        if (!at(TokenKind.PIPE)) {
            if (first.docs.isEmpty() && atIdent(RefinementKeyword.WHERE)) {
                return parseRefinement(first.type)
            }
            return if (first.docs.isEmpty()) first.type
            else UnionType(branches = listOf(first), loc = first.loc, endLoc = first.endLoc)
        }
        val branches = ArrayList<UnionBranch>().apply { add(first) }
        var unionEnd = first.endLoc
        while (at(TokenKind.PIPE)) {
            val pipe = advance()
            unionEnd = endOf(pipe)
            // The `///` run before a declaration that follows the `|` documents the declaration; see
            // `canStartBranchAfterDocs`.
            if (!canStartBranchAfterDocs()) break
            val next = parseUnionBranch()
            branches += next
            unionEnd = next.endLoc
        }
        // For why the parser refines no union, see `RefinedType`.
        if (atIdent(RefinementKeyword.WHERE)) {
            failTok(peek(), "refinement clauses (`where ...`) cannot follow a union type")
        }
        return UnionType(branches = branches, loc = first.loc, endLoc = unionEnd)
    }

    /**
     * The refinement of [base] by the clause `where <subject> <predicate>`, whose `where` is the current token. For
     * the subject, see [PredicateSubject].
     */
    private fun parseRefinement(base: TypeExpr): RefinedType {
        val whereTok = advance()
        val (subject, subjectLoc) = when {
            atIdent(RefinementKeyword.IT) -> {
                val t = advance()
                PredicateSubject.Value to locOf(t)
            }
            atIdent(RefinementKeyword.LENGTH) -> {
                val t = advance()
                PredicateSubject.Length to locOf(t)
            }
            else -> failExpectedAfter("expected 'it' or 'length' after 'where'")
        }
        val predicate = when {
            atIdent(RefinementKeyword.MATCHES) -> parseMatchesPredicate(subjectLoc, subject)
            atIdent(RefinementKeyword.IN) -> parseInPredicate(subjectLoc, subject)
            isComparisonOp(peekKind()) -> parseComparisonPredicate(subjectLoc, subject)
            else -> failExpectedAfter(
                "expected 'matches', 'in', or a comparison operator after subject"
            )
        }
        return RefinedType(
            base = base, predicate = predicate, whereLoc = locOf(whereTok),
            loc = base.loc, endLoc = predicate.endLoc,
        )
    }

    /** The predicate whose `matches` is the current token. */
    private fun parseMatchesPredicate(
        itStartLoc: Int,
        subject: PredicateSubject,
    ): MatchesPredicate {
        if (subject != PredicateSubject.Value) {
            failTok(peek(), "'matches' requires 'it' as subject (got 'length')")
        }
        val matchesTok = advance()
        if (!at(TokenKind.STRING_LIT)) failExpectedAfter("expected a string literal after 'matches'")
        val patTok = advance()
        val pattern = StringLiteral(
            value = payloadOf(patTok) as String,
            loc = locOf(patTok), endLoc = endOf(patTok),
        )
        return MatchesPredicate(
            pattern = pattern, matchesLoc = locOf(matchesTok),
            loc = itStartLoc, endLoc = endOf(patTok),
        )
    }

    /** The predicate whose `in` is the current token. */
    private fun parseInPredicate(
        itStartLoc: Int,
        subject: PredicateSubject,
    ): Predicate {
        val inTok = advance()
        if (at(TokenKind.LBRACKET)) {
            if (subject == PredicateSubject.Length) {
                failTok(peek(), "set membership is not supported on 'length' (use a range like `1..5`)")
            }
            return parseSetMembership(itStartLoc, locOf(inTok))
        }
        if (canStartLiteralValue()) {
            return parseRangeMembership(itStartLoc, subject, locOf(inTok))
        }
        failExpectedAfter("expected '[' (set) or a literal (range bound) after 'in'")
    }

    /** The set membership predicate whose `[` is the current token. */
    private fun parseSetMembership(
        itStartLoc: Int,
        inLoc: Int,
    ): SetMembershipPredicate {
        val open = advance()
        val values = ArrayList<LiteralValue>()
        if (!at(TokenKind.RBRACKET)) {
            values += parseLiteral()
            while (at(TokenKind.COMMA)) {
                advance()
                if (at(TokenKind.RBRACKET)) break
                values += parseLiteral()
            }
        }
        if (!at(TokenKind.RBRACKET)) failExpectingClose("]")
        val close = advance()
        if (values.isEmpty()) {
            fail(locOf(open), endOf(close),
                "empty set is not allowed in 'it in [...]' — no values can satisfy the predicate")
        }
        return SetMembershipPredicate(
            values = values, inLoc = inLoc,
            loc = itStartLoc, endLoc = endOf(close),
        )
    }

    private fun parseRangeMembership(
        itStartLoc: Int,
        subject: PredicateSubject,
        inLoc: Int,
    ): RangeMembershipPredicate {
        val lo = parseLiteral()
        if (!at(TokenKind.DOT_DOT)) failExpectedAfter("expected '..' after range lower bound")
        advance()
        if (!canStartLiteralValue()) failExpectedAfter("expected a literal as range upper bound after '..'")
        val hi = parseLiteral()
        return RangeMembershipPredicate(
            subject = subject, lo = lo, hi = hi, inLoc = inLoc,
            loc = itStartLoc, endLoc = hi.endLoc,
        )
    }

    private fun parseComparisonPredicate(
        itStartLoc: Int,
        subject: PredicateSubject,
    ): ComparisonPredicate {
        val opTok = advance()
        val op = when (kindOf(opTok)) {
            TokenKind.EQ_EQ -> ComparisonOp.EQ
            TokenKind.NOT_EQ -> ComparisonOp.NEQ
            TokenKind.LT -> ComparisonOp.LT
            TokenKind.LE -> ComparisonOp.LE
            TokenKind.GT -> ComparisonOp.GT
            TokenKind.GE -> ComparisonOp.GE
            else -> error("unreachable — caller verified isComparisonOp")
        }
        if (!canStartLiteralValue()) failExpectedAfter("expected a literal after comparison operator")
        val value = parseLiteral()
        return ComparisonPredicate(
            subject = subject, op = op, value = value,
            loc = itStartLoc, endLoc = value.endLoc,
        )
    }

    private fun isComparisonOp(kind: TokenKind): Boolean = when (kind) {
        TokenKind.EQ_EQ, TokenKind.NOT_EQ,
        TokenKind.LT, TokenKind.LE,
        TokenKind.GT, TokenKind.GE -> true
        else -> false
    }

    private fun canStartLiteralValue(): Boolean = when (peekKind()) {
        TokenKind.TRUE, TokenKind.FALSE,
        TokenKind.INT_LIT, TokenKind.FLOAT_LIT,
        TokenKind.STRING_LIT, TokenKind.SYMBOL_LIT -> true
        else -> false
    }

    /** Whether the current token is the identifier [name], the test that reads a [RefinementKeyword]. */
    private fun atIdent(name: String): Boolean {
        val t = peek()
        return kindOf(t) == TokenKind.IDENT && payloadOf(t) == name
    }

    private fun parseUnionBranch(): UnionBranch {
        val docs = collectDocComments()
        val type = parseAtomType()
        val branchLoc = if (docs.isNotEmpty()) docs[0].loc else type.loc
        return UnionBranch(docs = docs, type = type, loc = branchLoc, endLoc = type.endLoc)
    }

    private fun canStartBranch(kind: TokenKind): Boolean =
        kind == TokenKind.DOC_COMMENT || canStartBranchType(kind)

    private fun canStartBranchType(kind: TokenKind): Boolean = when (kind) {
        TokenKind.BOOL_KW, TokenKind.INT_KW, TokenKind.FLOAT_KW, TokenKind.STRING_KW, TokenKind.SYMBOL_KW,
        TokenKind.LBRACKET,
        -> true
        else -> opensTypeRef(kind)
    }

    /** Whether a token of [kind] can start a type reference, such as the `for` of `x: for.type`. */
    private fun opensTypeRef(kind: TokenKind): Boolean =
        kind == TokenKind.IDENT || isStructuralKeyword(kind)

    /**
     * Whether a union branch starts at the current token, after a `|`, past any [`///` run][DocComment], which this
     * function does not consume.
     *
     * A [structural keyword][isStructuralKeyword] there may name a branch (`type X = A | record`), or start the
     * declaration after a trailing `|`, which ends the union. The keyword starts a declaration when a
     * [name token][isNameToken] follows it, since a declaration is a keyword followed by its name. Before any other
     * token, such as `|`, `.`, `{`, a `///` run or the end of input, it names a branch.
     *
     * A branch spelled with a structural keyword can stand right before a declaration. This function then reads the
     * keyword as the start of that declaration (`README.md`, "Names And Keywords"). It does the same with a branch
     * named `closed`, which [parseTopLevelDecl] reads as the modifier. For example, `type U = A | closed` followed by
     * `type X = Int` is a syntax error.
     *
     * The skip of a `///` run stops, and a token follows each structural keyword, since the last token is a
     * [TokenKind.EOF] ([Lexer.tokenize]). That token is neither a `///` run nor a keyword.
     *
     * `namesSomething` in `PublicLexer.kt` has a case for the same name position, and a change to the position is
     * made in both.
     */
    private fun canStartBranchAfterDocs(): Boolean {
        var i = pos
        while (tokens.kind(i) == TokenKind.DOC_COMMENT) i++
        val kind = tokens.kind(i)
        return if (isStructuralKeyword(kind)) !isNameToken(tokens.kind(i + 1))
        else canStartBranchType(kind)
    }

    private fun collectDocComments(): List<DocComment> {
        if (!at(TokenKind.DOC_COMMENT)) return emptyList()
        val docs = ArrayList<DocComment>()
        while (at(TokenKind.DOC_COMMENT)) {
            val t = advance()
            docs += DocComment(text = payloadOf(t) as String, loc = locOf(t), endLoc = endOf(t))
        }
        return docs
    }

    private fun parseTypeRef(): TypeRef {
        val name = parseQualifiedName()
        return TypeRef(name = name, loc = name.loc, endLoc = name.endLoc)
    }

    private fun parseQualifiedName(): QualifiedName {
        val first = expectIdentifier("expected identifier")
        val parts = ArrayList<Identifier>()
        parts += first
        var lastEnd = first.endLoc
        while (at(TokenKind.DOT)) {
            advance()
            val next = expectIdentifier("expected identifier after '.'")
            parts += next
            lastEnd = next.endLoc
        }
        return QualifiedName(parts = parts, loc = first.loc, endLoc = lastEnd)
    }

    private fun parseBodyBlock(): BodyBlock {
        val blockName = expectIdentifier("expected body block name")
        if (!at(TokenKind.LBRACE)) failExpectedAfter("expected '{' after body block name")
        advance()
        val properties = parsePropertyList()
        if (!at(TokenKind.RBRACE)) failExpectingClose("}")
        val close = advance()
        return BodyBlock(blockName = blockName, properties = properties, loc = blockName.loc, endLoc = endOf(close))
    }

    /**
     * The declarations of a braced property list: the body block of a root or an extension, a record or a trait.
     *
     * A comma is an optional separator, before, between and after the declarations, and in runs (`README.md`,
     * "Properties"). It skips the commas as `consumeSeparators` in `:xdl-data`'s `ParserImpl.kt` skips separators in a
     * configuration, but a newline is not a token here. Elsewhere, a comma is a syntax error, except in the
     * set of a refinement predicate.
     */
    private fun parsePropertyList(): List<PropertyDecl> {
        val properties = ArrayList<PropertyDecl>()
        skipCommas()
        while (canStartProperty()) {
            properties += parsePropertyDecl()
            skipCommas()
        }
        return properties
    }

    private fun skipCommas() {
        while (at(TokenKind.COMMA)) advance()
    }

    /**
     * Whether a property declaration, `name: Type`, starts at the current token. A
     * [structural keyword][isStructuralKeyword] starts one only before a `:`. For example, the `record` of a
     * declaration written inside a body is not a property, and the parser reports the body as missing its `}`.
     *
     * The token at `pos + 1` exists, because a keyword is not the last token, a [TokenKind.EOF] ([Lexer.tokenize]).
     *
     * `namesSomething` in `PublicLexer.kt` has a case for the same name position, and a change to the position is
     * made in both.
     */
    private fun canStartProperty(): Boolean = when (val kind = peekKind()) {
        TokenKind.IDENT, TokenKind.DOC_COMMENT -> true
        else -> isStructuralKeyword(kind) && tokens.kind(pos + 1) == TokenKind.COLON
    }

    /** A property declaration, with the [`///` run][DocComment] before it, if any. */
    private fun parsePropertyDecl(): PropertyDecl {
        val docs = collectDocComments()
        // A comma between the `///` run and its declaration is a separator, so the run still documents the
        // declaration, as in `:xdl-data`'s parser.
        if (docs.isNotEmpty()) skipCommas()
        val name = expectIdentifier("expected property name")
        if (!at(TokenKind.COLON)) failExpectedAfter("expected ':' after property name '${name.name}'")
        advance()
        val type = parseTypeExpr()
        var endLoc = type.endLoc
        val optional = at(TokenKind.QUESTION).also {
            if (it) {
                val q = advance()
                endLoc = endOf(q)
            }
        }
        val default = if (at(TokenKind.EQUALS)) {
            if (optional) failTok(peek(), "optional property '${name.name}' cannot have a default value")
            advance()
            parseLiteral().also { endLoc = it.endLoc }
        } else null
        return PropertyDecl(
            docs = docs,
            name = name,
            type = type,
            optional = optional,
            default = default,
            loc = name.loc,
            endLoc = endLoc,
        )
    }

    /**
     * The type of a property, of a list element, or of a map key or value. See [TypeExpr] for why it is never a
     * union.
     */
    private fun parseTypeExpr(): TypeExpr {
        val type = parseAtomType()
        if (at(TokenKind.PIPE)) {
            failTok(peek(), "unexpected '|'; union types must be declared via 'type' alias")
        }
        return type
    }

    /** A type with no `|`, which [parseUnionBranch] reads for a branch, and [parseTypeExpr] for any other type. */
    private fun parseAtomType(): TypeExpr {
        val t = peek()
        return when (val kind = kindOf(t)) {
            TokenKind.BOOL_KW -> { advance(); PrimitiveType(PrimitiveKind.Bool, locOf(t), endOf(t)) }
            TokenKind.INT_KW -> { advance(); PrimitiveType(PrimitiveKind.Int, locOf(t), endOf(t)) }
            TokenKind.FLOAT_KW -> { advance(); PrimitiveType(PrimitiveKind.Float, locOf(t), endOf(t)) }
            TokenKind.STRING_KW -> { advance(); PrimitiveType(PrimitiveKind.String, locOf(t), endOf(t)) }
            TokenKind.SYMBOL_KW -> { advance(); PrimitiveType(PrimitiveKind.Symbol, locOf(t), endOf(t)) }
            TokenKind.LBRACKET -> parseListOrMapType()
            else -> if (opensTypeRef(kind)) parseTypeRef()
            else failTok(t, "expected a type, got '${tokenDisplay(t)}'")
        }
    }

    private fun parseListOrMapType(): TypeExpr {
        val open = advance()
        return nested(open) {
            if (at(TokenKind.RBRACKET)) {
                failTok(peek(), "expected a type before ']'")
            }
            val first = parseTypeExpr()
            if (at(TokenKind.COLON)) {
                advance()
                val value = parseTypeExpr()
                if (!at(TokenKind.RBRACKET)) failExpectingClose("]")
                val close = advance()
                MapType(key = first, value = value, loc = locOf(open), endLoc = endOf(close))
            } else {
                if (!at(TokenKind.RBRACKET)) failExpectingClose("]")
                val close = advance()
                ListType(element = first, loc = locOf(open), endLoc = endOf(close))
            }
        }
    }

    private fun parseLiteral(): LiteralValue {
        val t = peek()
        return when (kindOf(t)) {
            TokenKind.TRUE -> { advance(); BoolLiteral(true, locOf(t), endOf(t)) }
            TokenKind.FALSE -> { advance(); BoolLiteral(false, locOf(t), endOf(t)) }
            TokenKind.INT_LIT -> { advance(); IntLiteral(payloadOf(t) as Long, locOf(t), endOf(t)) }
            TokenKind.FLOAT_LIT -> { advance(); FloatLiteral(payloadOf(t) as Double, locOf(t), endOf(t)) }
            TokenKind.STRING_LIT -> { advance(); StringLiteral(payloadOf(t) as String, locOf(t), endOf(t)) }
            TokenKind.SYMBOL_LIT -> { advance(); SymbolLiteral(payloadOf(t) as String, locOf(t), endOf(t)) }
            TokenKind.COLON -> failTok(t, "expected symbol name after ':'")
            TokenKind.INVALID -> failTok(t, payloadOf(t) as String)
            else -> failTok(t, "expected a literal, got '${tokenDisplay(t)}'")
        }
    }

    // region Nesting guard
    /**
     * The result of [body], which parses the inside of the list or map type that the `[` at [open] opens. Past
     * [MAX_NESTING_DEPTH] nested types, the parse fails at that `[` with a located [xdl.text.ParseException].
     * Increments [depth] before [body] runs and decrements it after, so that many list types side by side do not
     * add up to a deep nesting.
     *
     * Without the limit, a deep enough nesting such as `[[[…Int…]]]` would overflow the stack. A stack
     * overflow is not a `ParseException`, so it would escape the `catch` of [Parser.parse].
     */
    private inline fun <T> nested(open: Int, body: () -> T): T {
        if (++depth > MAX_NESTING_DEPTH) failTok(open, "nesting too deep")
        try {
            return body()
        } finally {
            depth--
        }
    }
    // endregion

    // region Kind reads
    private fun peekKind(): TokenKind = tokens.kind(pos)

    /**
     * Whether the current token is of [kind].
     *
     * Deliberate: it compares the stored ordinal, with no lookup of the [TokenKind] as in [peekKind]. Most kind
     * tests of the parser are calls to it.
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

    /**
     * The name at the current token: an identifier or a [structural keyword][isStructuralKeyword]. Consumes the
     * token. Reads the text of a keyword from the source, since its token has no payload.
     */
    private fun expectIdentifier(message: String): Identifier {
        val t = peek()
        val kind = kindOf(t)
        if (kind == TokenKind.IDENT) {
            advance()
            return Identifier(name = payloadOf(t) as String, loc = locOf(t), endLoc = endOf(t))
        }
        if (isStructuralKeyword(kind)) {
            advance()
            return Identifier(name = tokenText(t), loc = locOf(t), endLoc = endOf(t))
        }
        if (isReservedKeyword(kind)) failTok(t, "'${tokenText(t)}' is a reserved keyword")
        failTok(t, message)
    }

    private fun tokenDisplay(i: Int): String = when (kindOf(i)) {
        TokenKind.EOF -> "end of input"
        else -> tokenText(i)
    }
    // endregion

    /** The constants of [ParserImpl]. It is internal so that the tests of this module can read [MAX_NESTING_DEPTH]. */
    internal companion object {
        /** The modifier token index of a declaration with no `closed` modifier, an index no token has. */
        private const val NO_MODIFIER = -1

        /**
         * The deepest nesting of list and map types that [nested] accepts. The `.xdls` files tracked in the repository
         * nest them at most 2 deep.
         *
         * It is far below the depths at which the recursion overflowed a default thread stack in a measurement. With
         * the limit raised, the parser read nested list and map types with Temurin 17.0.20.1 on aarch64 Linux. Each
         * parse ran on a new thread with the default stack, 2040 KB. The first parse of a JVM overflowed at about 3,700
         * nested map types and 4,000 nested list types. A parse after 4,000 parses at a depth of 50 overflowed at about
         * 31,000 nested map types and 35,400 nested list types.
         */
        const val MAX_NESTING_DEPTH = 512
    }
}

/**
 * The keywords of a refinement clause, such as `where`, `it` and `in` in `type Port = Int where it in 1..65535`.
 * The lexer reads a refinement keyword as a [TokenKind.IDENT], and a [structural keyword][isStructuralKeyword] as a
 * keyword. [ParserImpl] reads a refinement keyword as a keyword only where a refinement clause can stand, after the
 * type of an alias and within the clause. Everywhere else, a refinement keyword is an ordinary name.
 */
internal object RefinementKeyword {
    const val WHERE = "where"
    const val IT = "it"
    const val LENGTH = "length"
    const val MATCHES = "matches"
    const val IN = "in"
}
