package xdl.format

import xdl.schema.ast.BodyBlock
import xdl.schema.ast.BoolLiteral
import xdl.schema.ast.ComparisonOp
import xdl.schema.ast.ComparisonPredicate
import xdl.schema.ast.ExtensionDecl
import xdl.schema.ast.FloatLiteral
import xdl.schema.ast.Identifier
import xdl.schema.ast.ImportDecl
import xdl.schema.ast.IntLiteral
import xdl.schema.ast.ListType
import xdl.schema.ast.LiteralValue
import xdl.schema.ast.MapType
import xdl.schema.ast.MatchesPredicate
import xdl.schema.ast.Predicate
import xdl.schema.ast.PredicateSubject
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
import xdl.schema.ast.UnionType

/**
 * The printer of the schema language, which builds the [Doc] of a [SchemaFile] from its AST. [Formatter] makes one for
 * each document. The `//` comments and the [`///` runs][xdl.schema.ast.DocComment] come from [comments].
 */
internal class XdlsPrinter(
    private val source: String,
    private val comments: CommentTracker,
) {

    fun print(file: SchemaFile): Doc {
        val sections = mutableListOf<Doc>()
        val pkg = file.pkg
        if (pkg != null) {
            sections += comments.flushUntil(pkg.loc) + text("package ") + qualifiedName(pkg.name)
        }
        if (file.imports.isNotEmpty()) {
            val first = file.imports.first()
            val leading = comments.flushUntil(first.loc)
            // TODO: Drain the comments between two imports. Today a later drain prints them after the last import.
            val items = file.imports.map { importDecl(it) }
            sections += leading + join(items, line)
        }
        for (decl in file.decls) {
            sections += comments.flushUntil(decl.loc) + topLevelDecl(decl)
        }
        return withTrailingComments(join(sections, blankLine), comments)
    }

    private fun importDecl(imp: ImportDecl): Doc =
        text("import ") + qualifiedName(imp.name)

    private fun topLevelDecl(decl: TopLevelDecl): Doc = when (decl) {
        is RootDecl -> rootDecl(decl)
        is RecordDecl -> recordDecl(decl)
        is TraitDecl -> traitDecl(decl)
        is ExtensionDecl -> extensionDecl(decl)
        is TypeAliasDecl -> typeAliasDecl(decl)
    }

    private fun closedModifier(closed: Boolean): Doc = if (closed) text("closed ") else Doc.Empty

    private fun declarationHead(closed: Boolean, keyword: String, name: Identifier): Doc =
        closedModifier(closed) + text("$keyword ") + text(name.name)

    private fun rootDecl(decl: RootDecl): Doc {
        val header = declarationHead(decl.closed, "root", decl.name) + withClause(decl.traits) + text(" {")
        return bodyBlockBraces(header, decl.root, closingGlyphOf(decl))
    }

    private fun recordDecl(decl: RecordDecl): Doc {
        val header = declarationHead(decl.closed, "record", decl.name) + withClause(decl.traits) + text(" {")
        // TODO: Keep a comment that the author writes in an empty record inside the record. Today this function prints
        // the empty form of the record with no drain of `comments`, and the next drain prints the comment after the
        // declaration.
        if (decl.properties.isEmpty()) return header + line + text("}")
        return chooseBracedBlock(
            header, decl.properties, closingGlyphOf(decl), ::propertyDecl, source, comments,
        )
    }

    private fun traitDecl(decl: TraitDecl): Doc {
        val head = declarationHead(decl.closed, "trait", decl.name)
        // TODO: Keep a comment that the author writes in an empty trait inside the trait. Today this function prints
        // the empty form of the trait with no drain of `comments`, and the next drain prints the comment after the
        // declaration.
        if (decl.properties.isEmpty()) return head
        return chooseBracedBlock(
            head + text(" {"), decl.properties, closingGlyphOf(decl), ::propertyDecl, source, comments,
        )
    }

    private fun extensionDecl(decl: ExtensionDecl): Doc {
        val header = declarationHead(decl.closed, "extension", decl.name) +
            withClause(decl.traits) +
            forClause(decl.targetTraits) +
            text(" {")
        return bodyBlockBraces(header, decl.root, closingGlyphOf(decl))
    }

    /**
     * The braces of a root or an extension declaration around its body block [root], with the `}` at [close]. It is the
     * dispatch of [chooseBracedBlock] over the body block. But its multi-line form keeps no empty line before the body
     * block, and drains no comment pending ([CommentTracker.hasPendingBefore]) before it.
     *
     * TODO: Drain the comments pending before the body block. Today a later drain prints them inside the body block, or
     * after it when it is empty.
     */
    private fun bodyBlockBraces(header: Doc, root: BodyBlock, close: Int): Doc {
        if (blockFitsInline(source, listOf(root), close, comments)) {
            return inlineBracedBlock(header, listOf(bodyBlock(root)))
        }
        return header + nest(INDENT, line + bodyWithClosingComments(root, close)) + line + text("}")
    }

    /**
     * The body block [root], then the comments pending ([CommentTracker.hasPendingBefore]) before the `}` of the
     * declaration at [close] ([closingComments]).
     *
     * Deliberate: it builds the body block first, because a drain at [close] would also take the comments inside the
     * body block.
     */
    private fun bodyWithClosingComments(root: BodyBlock, close: Int): Doc {
        val body = bodyBlock(root)
        return body + closingComments(comments, close)
    }

    private fun typeAliasDecl(decl: TypeAliasDecl): Doc {
        val head = text("type ") + text(decl.name.name)
        val rhs = decl.type
        if (rhs is UnionType && isMultiLineUnion(rhs)) {
            return head + text(" =") + nest(INDENT, line + multiLineUnion(rhs))
        }
        return head + text(" = ") + typeExpr(rhs)
    }

    /**
     * Whether the union [t] takes its multi-line form. A [`///` run][xdl.schema.ast.DocComment] on a branch requires
     * it, since a run takes lines of its own.
     *
     * TODO: Drain the comments inside a union that does not take its multi-line form. Today a later drain prints them
     * after the alias.
     */
    private fun isMultiLineUnion(t: UnionType): Boolean =
        hasTrailingPipe(t) || t.branches.any { it.docs.isNotEmpty() }

    private fun multiLineUnion(t: UnionType): Doc {
        val keepTrailingPipe = hasTrailingPipe(t)
        val lastIndex = t.branches.size - 1
        var doc: Doc = Doc.Empty
        for ((i, branch) in t.branches.withIndex()) {
            if (i > 0) doc += line
            doc += comments.flushUntil(branch.type.loc) + typeExpr(branch.type)
            if (i < lastIndex || keepTrailingPipe) doc += text(" |")
        }
        return doc
    }

    private fun bodyBlock(block: BodyBlock): Doc {
        // TODO: Keep a comment that the author writes in an empty body block inside the body block. Today this function
        // prints the name and `{}` with no drain of `comments`, and the next drain prints the comment after the body
        // block.
        if (block.properties.isEmpty()) return text(block.blockName.name) + text(" {}")
        return chooseBracedBlock(
            text(block.blockName.name) + text(" {"), block.properties, closingGlyphOf(block),
            ::propertyDecl, source, comments,
        )
    }

    private fun propertyDecl(decl: PropertyDecl): Doc {
        val type = typeExpr(decl.type) + if (decl.optional) text("?") else Doc.Empty
        val base = text(decl.name.name) + text(": ") + type
        val default = decl.default
        return if (default != null) base + text(" = ") + literal(default) else base
    }

    private fun typeExpr(t: TypeExpr): Doc = when (t) {
        is PrimitiveType -> text(t.kind.name)
        is TypeRef -> qualifiedName(t.name)
        is ListType -> text("[") + typeExpr(t.element) + text("]")
        is MapType -> text("[") + typeExpr(t.key) + text(": ") + typeExpr(t.value) + text("]")
        is UnionType -> unionType(t)
        is RefinedType -> refinedType(t)
    }

    /**
     * The refinement [t], `Base where <predicate>` on one line when it fits the width, and with the `where` clause on
     * the next line otherwise. The clause is on the next line also when the predicate is a set with a trailing `,`,
     * which puts the set on several lines. A comment pending ([CommentTracker.hasPendingBefore]) in the set, or a
     * string literal that spans lines, puts the `where` clause on the next line too.
     */
    private fun refinedType(t: RefinedType): Doc {
        val whereClause = text("where ") + predicate(t.predicate)
        val pred = t.predicate
        if (pred is SetMembershipPredicate && hasTrailingComma(pred)) {
            return typeExpr(t.base) + nest(INDENT, line + whereClause)
        }
        return group(typeExpr(t.base) + nest(INDENT, softline + whereClause))
    }

    private fun predicate(p: Predicate): Doc = when (p) {
        is ComparisonPredicate ->
            text(subjectText(p.subject)) + text(" ") + text(comparisonOpText(p.op)) +
                text(" ") + literal(p.value)
        is RangeMembershipPredicate ->
            text(subjectText(p.subject)) + text(" in ") + literal(p.lo) + text("..") + literal(p.hi)
        is SetMembershipPredicate ->
            text("it in ") + setLiteral(p)
        is MatchesPredicate ->
            text("it matches ") + literal(p.pattern)
    }

    private fun subjectText(s: PredicateSubject): String = when (s) {
        PredicateSubject.Value -> "it"
        PredicateSubject.Length -> "length"
    }

    private fun comparisonOpText(op: ComparisonOp): String = when (op) {
        ComparisonOp.EQ -> "=="
        ComparisonOp.NEQ -> "!="
        ComparisonOp.LT -> "<"
        ComparisonOp.LE -> "<="
        ComparisonOp.GT -> ">"
        ComparisonOp.GE -> ">="
    }

    private fun setLiteral(p: SetMembershipPredicate): Doc {
        if (p.values.isEmpty()) return text("[]")
        return bracketGroup(
            items = p.values,
            formatItem = { literal(it) },
            closeBracket = closingGlyphOf(p),
            source = source,
            comments = comments,
        )
    }

    private fun hasTrailingComma(p: SetMembershipPredicate): Boolean {
        val last = p.values.lastOrNull() ?: return false
        return hasTrailingMarker(source, last.endLoc, closingGlyphOf(p), ',')
    }

    private fun unionType(t: UnionType): Doc =
        separatedGroup(t.branches.map { typeExpr(it.type) }, "|")

    private fun separatedGroup(items: List<Doc>, delim: String): Doc =
        if (items.isEmpty()) Doc.Empty
        else group(nest(INDENT, join(items, text(" $delim") + softline)))

    private fun hasTrailingPipe(t: UnionType): Boolean {
        val lastBranch = t.branches.lastOrNull() ?: return false
        return hasTrailingMarker(source, lastBranch.endLoc, t.endLoc, '|')
    }

    private fun withClause(traits: List<TypeRef>): Doc =
        if (traits.isEmpty()) Doc.Empty
        else text(" with ") + traitList(traits)

    private fun forClause(traits: List<TypeRef>): Doc =
        if (traits.isEmpty()) Doc.Empty
        else text(" for ") + traitList(traits)

    private fun traitList(traits: List<TypeRef>): Doc =
        separatedGroup(traits.map { qualifiedName(it.name) }, "&")

    private fun qualifiedName(q: QualifiedName): Doc =
        text(q.parts.joinToString(".") { it.name })

    private fun literal(lit: LiteralValue): Doc = when (lit) {
        is BoolLiteral -> text(if (lit.value) "true" else "false")
        is IntLiteral -> text(lit.value.toString())
        is FloatLiteral -> floatLexeme(source, lit)
        is StringLiteral -> stringLexeme(source, lit)
        is SymbolLiteral -> text(":" + lit.value)
    }
}
