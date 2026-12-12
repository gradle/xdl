package xdl.treesitter

import xdl.schema.Parser
import xdl.schema.ParseResult
import xdl.schema.ast.BodyBlock
import xdl.schema.ast.BoolLiteral
import xdl.schema.ast.ComparisonPredicate
import xdl.schema.ast.ExtensionDecl
import xdl.schema.ast.FloatLiteral
import xdl.schema.ast.ImportDecl
import xdl.schema.ast.IntLiteral
import xdl.schema.ast.ListType
import xdl.schema.ast.LiteralValue
import xdl.schema.ast.MapType
import xdl.schema.ast.MatchesPredicate
import xdl.schema.ast.PackageDecl
import xdl.schema.ast.Predicate
import xdl.schema.ast.PrimitiveType
import xdl.schema.ast.PropertyDecl
import xdl.schema.ast.QualifiedName
import xdl.schema.ast.RangeMembershipPredicate
import xdl.schema.ast.RecordDecl
import xdl.schema.ast.RefinedType
import xdl.schema.ast.RootDecl
import xdl.schema.ast.SchemaFile
import xdl.schema.ast.SetMembershipPredicate
import xdl.schema.ast.StringLiteral
import xdl.schema.ast.SymbolLiteral
import xdl.schema.ast.TopLevelDecl
import xdl.schema.ast.TraitDecl
import xdl.schema.ast.TypeAliasDecl
import xdl.schema.ast.TypeExpr
import xdl.schema.ast.TypeRef
import xdl.schema.ast.UnionBranch
import xdl.schema.ast.UnionType

/**
 * The translator of a schema source into the S-expression of its parse by `tree-sitter/tree-sitter-xdls/grammar.js`,
 * which it builds from the [SchemaFile] of `:xdl-schema`'s parser. A change to the named nodes or the fields of that
 * parse requires the same change here. [main] writes the output into the corpus of the grammar, which
 * `tree-sitter test` compares with the parse.
 *
 * The translator writes no node for a hidden rule, since a parse has none.
 */
object XdlsTranslator {
    /**
     * The S-expression of the parse of [source], a source that `:xdl-schema`'s [Parser] accepts.
     *
     * TODO: Write a `(line_comment)` for each `//` comment, as [XdlTranslator] does. Today `tree-sitter test` fails on
     * a scenario with a `//` comment, since the parse of the grammar has a `line_comment` that this translator does not
     * write.
     *
     * @throws IllegalStateException when the [Parser] rejects [source].
     */
    fun translate(source: String): String {
        val result = Parser.parse("scenario", source)
        check(result is ParseResult.Valid) {
            "XdlsTranslator received a source that fails the Kotlin parser; should be filtered upstream"
        }
        currentSource = source
        try {
            return format(emit(result.file))
        } finally {
            currentSource = ""
        }
    }

    /**
     * The source of the call of [translate] in progress, and empty between two calls. [emitStringLiteral] reads the
     * string literals from it.
     *
     * Deliberate: the source is a field, and not a parameter of every emitter, which most emitters would only pass on.
     * [translate] sets it for one call. Two calls of [translate] on two threads at once would share the field. [main]
     * translates one source at a time.
     */
    private var currentSource: String = ""

    private fun emit(file: SchemaFile): Sexp {
        val children = mutableListOf<Sexp>()
        file.pkg?.let { children += emit(it) }
        file.imports.forEach { children += emit(it) }
        file.decls.forEach { decl ->
            // The doc comments and the declaration are children of `source_file`, since `_top_level_decl` is hidden.
            decl.docs.forEach { children += docCommentLines(it.text) }
            children += emitDecl(decl)
        }
        return Sexp("source_file", children = children)
    }

    private fun emit(pkg: PackageDecl): Sexp =
        Sexp("package_decl", children = listOf(emit(pkg.name, field = "name")))

    private fun emit(imp: ImportDecl): Sexp =
        Sexp("import_decl", children = listOf(emit(imp.name, field = "name")))

    private fun emitDecl(decl: TopLevelDecl): Sexp = when (decl) {
        is RootDecl -> emit(decl)
        is RecordDecl -> emit(decl)
        is TraitDecl -> emit(decl)
        is ExtensionDecl -> emit(decl)
        is TypeAliasDecl -> emit(decl)
    }

    private fun emit(decl: RootDecl): Sexp {
        val children = mutableListOf<Sexp>()
        children += identifier(field = "name")
        if (decl.traits.isNotEmpty()) children += traitList(decl.traits, field = "traits")
        children += emit(decl.root, field = "body")
        return Sexp("root_decl", children = children)
    }

    private fun emit(decl: RecordDecl): Sexp {
        val children = mutableListOf<Sexp>()
        children += identifier(field = "name")
        if (decl.traits.isNotEmpty()) children += traitList(decl.traits, field = "traits")
        decl.properties.forEach { children += emit(it) }
        return Sexp("record_decl", children = children)
    }

    private fun emit(decl: TraitDecl): Sexp {
        val children = mutableListOf<Sexp>()
        children += identifier(field = "name")
        decl.properties.forEach { children += emit(it) }
        return Sexp("trait_decl", children = children)
    }

    private fun emit(decl: ExtensionDecl): Sexp {
        val children = mutableListOf<Sexp>()
        children += identifier(field = "name")
        if (decl.traits.isNotEmpty()) children += traitList(decl.traits, field = "traits")
        children += traitList(decl.targetTraits, field = "targets")
        children += emit(decl.root, field = "body")
        return Sexp("extension_decl", children = children)
    }

    private fun emit(decl: TypeAliasDecl): Sexp {
        val children = mutableListOf<Sexp>()
        children += identifier(field = "name")
        children += emitType(decl.type, field = "type")
        return Sexp("type_alias_decl", children = children)
    }

    private fun emit(body: BodyBlock, field: String? = null): Sexp {
        val children = mutableListOf<Sexp>()
        children += identifier(field = "name")
        body.properties.forEach { children += emit(it) }
        return Sexp("body_block", field = field, children = children)
    }

    private fun emit(prop: PropertyDecl): Sexp {
        val children = mutableListOf<Sexp>()
        prop.docs.forEach { children += docCommentLines(it.text) }
        children += identifier(field = "name")
        children += emitType(prop.type, field = "type")
        // The translator writes no node for `?`, though the grammar gives it the field `optional`. It is an anonymous
        // node, which the S-expression omits (see `Sexp`). A query reaches it as `(property_decl optional: "?")`.
        prop.default?.let { children += emitLiteral(it, field = "default") }
        return Sexp("property_decl", children = children)
    }

    private fun emitType(type: TypeExpr, field: String? = null): Sexp = when (type) {
        is PrimitiveType -> Sexp("primitive_type", field = field)
        is TypeRef -> emit(type, field)
        is ListType -> Sexp(
            "list_type",
            field = field,
            children = listOf(emitType(type.element, field = "element")),
        )
        is MapType -> Sexp(
            "map_type",
            field = field,
            children = listOf(
                emitType(type.key, field = "key"),
                emitType(type.value, field = "value"),
            ),
        )
        is UnionType -> emit(type, field)
        is RefinedType -> emit(type, field)
    }

    private fun emit(refined: RefinedType, field: String? = null): Sexp = Sexp(
        "refined_type",
        field = field,
        children = listOf(
            emitType(refined.base, field = "base"),
            emitPredicate(refined.predicate, field = "predicate"),
        ),
    )

    private fun emitPredicate(p: Predicate, field: String?): Sexp = when (p) {
        is ComparisonPredicate -> Sexp(
            "comparison_predicate", field = field,
            children = listOf(emitLiteral(p.value, field = "value")),
        )
        is RangeMembershipPredicate -> Sexp(
            "range_membership_predicate", field = field,
            children = listOf(
                emitLiteral(p.lo, field = "lo"),
                emitLiteral(p.hi, field = "hi"),
            ),
        )
        is SetMembershipPredicate -> Sexp(
            "set_membership_predicate", field = field,
            children = p.values.map { emitLiteral(it) },
        )
        is MatchesPredicate -> Sexp(
            "matches_predicate", field = field,
            children = listOf(emitLiteral(p.pattern, field = "pattern")),
        )
    }

    private fun emit(ref: TypeRef, field: String? = null): Sexp =
        Sexp("type_ref", field = field, children = listOf(emit(ref.name)))

    private fun traitList(refs: List<TypeRef>, field: String): Sexp =
        Sexp("trait_list", field = field, children = refs.map { emit(it) })

    private fun emit(union: UnionType, field: String? = null): Sexp {
        val children = union.branches.map { emit(it) }
        return Sexp("union_type", field = field, children = children)
    }

    private fun emit(branch: UnionBranch): Sexp {
        val children = mutableListOf<Sexp>()
        branch.docs.forEach { children += docCommentLines(it.text) }
        children += emitType(branch.type)
        return Sexp("union_branch", children = children)
    }

    private fun emit(name: QualifiedName, field: String? = null): Sexp {
        val children = name.parts.map { identifier() }
        return Sexp("qualified_name", field = field, children = children)
    }

    private fun emitLiteral(literal: LiteralValue, field: String? = null): Sexp = when (literal) {
        is BoolLiteral -> Sexp("bool_literal", field = field)
        is IntLiteral -> Sexp("int_literal", field = field)
        is FloatLiteral -> Sexp("float_literal", field = field)
        is StringLiteral -> emitStringLiteral(literal, field)
        is SymbolLiteral -> Sexp("symbol_literal", field = field)
    }

    /**
     * The node of [literal], as in the parse of the grammar. A `\` before a line break is an escape here, as in the
     * Kotlin lexers, and an error in the grammar (see `escape_sequence` in `tree-sitter/tree-sitter-xdls/grammar.js`).
     */
    private fun emitStringLiteral(literal: StringLiteral, field: String?): Sexp {
        val nodeName = stringLiteralNodeName(currentSource, literal.loc)
        if (nodeName == "raw_string_literal") return Sexp(nodeName, field = field)
        val children = collectEscapeSequences(literal.loc, literal.endLoc)
        return Sexp(nodeName, field = field, children = children)
    }

    /**
     * One `(escape_sequence)` for each `\` and the character after it in the regular string literal from [openingQuote]
     * to [endLoc]. It reads them from the source, since the AST holds only the decoded value of the literal.
     */
    private fun collectEscapeSequences(openingQuote: Int, endLoc: Int): List<Sexp> {
        val children = mutableListOf<Sexp>()
        var i = openingQuote + 1
        val closingQuote = endLoc - 1
        while (i < closingQuote) {
            if (currentSource[i] == '\\' && i + 1 < closingQuote) {
                children += Sexp("escape_sequence")
                i += 2
            } else {
                i++
            }
        }
        return children
    }
}
