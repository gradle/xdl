package xdl.lsp

import xdl.eval.DocDeclKind
import xdl.eval.DocResolution
import xdl.eval.DocTarget
import xdl.eval.ResolvedDocReference
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedType
import xdl.schema.ast.BodyBlock
import xdl.schema.ast.ExtensionDecl
import xdl.schema.ast.Identifier
import xdl.schema.ast.ListType
import xdl.schema.ast.MapType
import xdl.schema.ast.PrimitiveType
import xdl.schema.ast.PropertyDecl
import xdl.schema.ast.RecordDecl
import xdl.schema.ast.SchemaFile
import xdl.schema.ast.RootDecl
import xdl.schema.ast.TraitDecl
import xdl.schema.ast.TypeAliasDecl
import xdl.schema.ast.TypeExpr
import xdl.schema.ast.TypeRef
import xdl.schema.ast.UnionType
import xdl.text.DocReferenceScanner
import xdl.text.SourceMap

/** The refinement pass of [SemanticTokens] over the AST of a schema and over its resolved `///` doc references. */
object SemanticTokensXdls {

    /**
     * The tokens of the names and the refinement keywords of [file], keyed by offset. A resolved reference of
     * [docReferences] gets the token of the name it spells (`docs/specs/xdls-doc-references.md` §5), which splits the
     * comment token around it (`mergeAndSort` in `SemanticTokens.kt`). An unresolved reference gets no token (§5).
     *
     * @throws IllegalArgumentException when a token starts outside the text of [sm].
     */
    fun refine(
        file: SchemaFile,
        sm: SourceMap,
        docReferences: List<ResolvedDocReference>,
    ): Map<Int, SemanticToken> {
        val out = HashMap<Int, SemanticToken>()
        for (ref in docReferences) emitDocReference(ref, sm, out)
        file.pkg?.let { out.putQualified(it.name.parts, sm, SemanticTokensLegend.TYPE_NAMESPACE) }
        for (imp in file.imports) out.putQualified(imp.name.parts, sm, SemanticTokensLegend.TYPE_NAMESPACE)
        for (decl in file.decls) {
            when (decl) {
                is RootDecl -> visitRoot(decl, sm, out)
                is RecordDecl -> visitRecord(decl, sm, out)
                is TraitDecl -> visitTrait(decl, sm, out)
                is ExtensionDecl -> visitExtension(decl, sm, out)
                is TypeAliasDecl -> visitTypeAlias(decl, sm, out)
            }
        }
        return out
    }

    /**
     * Puts one token over the path of [ref] when [ref] resolves, from its first segment to its last identifier. The
     * segments are those of the target, never of the display of a two-part reference, and a kind prefix is not one of
     * them. A shape, `[]` or `[:]`, is a segment and not an identifier, so the token stops before it.
     *
     * A reference with no identifier among its segments gets no token. Such a reference is only a shape, as `[[]]`.
     */
    private fun emitDocReference(
        ref: ResolvedDocReference,
        sm: SourceMap,
        out: MutableMap<Int, SemanticToken>,
    ) {
        val target = (ref.resolution as? DocResolution.Resolved)?.target ?: return
        val named = ref.segments.filter { it.text != DocReferenceScanner.LIST_SHAPE && it.text != DocReferenceScanner.MAP_SHAPE }
        if (named.isEmpty()) return
        val loc = named.first().start
        out.put(loc, sm, named.last().end - loc, docReferenceType(target), SemanticTokensLegend.MOD_DOCUMENTATION)
    }

    /**
     * The token type of a reference to [target]. A reference to an alias is `type`, as a type reference is, though the
     * declared name of the alias is `class` ([emitDeclName]).
     */
    private fun docReferenceType(target: DocTarget): Int = when (target) {
        is DocTarget.Property -> SemanticTokensLegend.TYPE_PROPERTY
        is DocTarget.Branch -> branchType(target.branchType)
        is DocTarget.Decl -> when (target.kind) {
            DocDeclKind.Root, DocDeclKind.Record, DocDeclKind.Extension, DocDeclKind.Trait ->
                SemanticTokensLegend.TYPE_CLASS
            DocDeclKind.Union, DocDeclKind.Refinement, DocDeclKind.TransparentAlias ->
                SemanticTokensLegend.TYPE_TYPE
        }
    }

    private fun branchType(type: ResolvedType): Int =
        if (type is ResolvedRecord) SemanticTokensLegend.TYPE_CLASS else SemanticTokensLegend.TYPE_TYPE

    private fun emitDeclName(name: Identifier, sm: SourceMap, out: MutableMap<Int, SemanticToken>) {
        out.put(name.loc, sm, name.name.length,
            SemanticTokensLegend.TYPE_CLASS, SemanticTokensLegend.MOD_DECLARATION)
    }

    private fun visitRoot(decl: RootDecl, sm: SourceMap, out: MutableMap<Int, SemanticToken>) {
        emitDeclName(decl.name, sm, out)
        for (traitRef in decl.traits) out.putQualified(traitRef.name.parts, sm, SemanticTokensLegend.TYPE_TYPE)
        visitBody(decl.root, sm, out)
    }

    private fun visitRecord(decl: RecordDecl, sm: SourceMap, out: MutableMap<Int, SemanticToken>) {
        emitDeclName(decl.name, sm, out)
        for (prop in decl.properties) visitPropertyDecl(prop, sm, out)
    }

    private fun visitTrait(decl: TraitDecl, sm: SourceMap, out: MutableMap<Int, SemanticToken>) {
        emitDeclName(decl.name, sm, out)
        for (prop in decl.properties) visitPropertyDecl(prop, sm, out)
    }

    private fun visitExtension(decl: ExtensionDecl, sm: SourceMap, out: MutableMap<Int, SemanticToken>) {
        emitDeclName(decl.name, sm, out)
        for (target in decl.targetTraits) out.putQualified(target.name.parts, sm, SemanticTokensLegend.TYPE_TYPE)
        visitBody(decl.root, sm, out)
    }

    private fun visitTypeAlias(decl: TypeAliasDecl, sm: SourceMap, out: MutableMap<Int, SemanticToken>) {
        emitDeclName(decl.name, sm, out)
        visitTypeExpr(decl.type, sm, out)
    }

    private fun visitBody(body: BodyBlock, sm: SourceMap, out: MutableMap<Int, SemanticToken>) {
        out.put(body.blockName.loc, sm, body.blockName.name.length,
            SemanticTokensLegend.TYPE_PROPERTY, SemanticTokensLegend.MOD_DECLARATION)
        for (prop in body.properties) visitPropertyDecl(prop, sm, out)
    }

    private fun visitPropertyDecl(prop: PropertyDecl, sm: SourceMap, out: MutableMap<Int, SemanticToken>) {
        out.put(prop.name.loc, sm, prop.name.name.length,
            SemanticTokensLegend.TYPE_PROPERTY, SemanticTokensLegend.MOD_DECLARATION)
        visitTypeExpr(prop.type, sm, out)
    }

    private fun visitTypeExpr(t: TypeExpr, sm: SourceMap, out: MutableMap<Int, SemanticToken>) {
        when (t) {
            is TypeRef -> out.putQualified(t.name.parts, sm, SemanticTokensLegend.TYPE_TYPE)
            is ListType -> visitTypeExpr(t.element, sm, out)
            is MapType -> { visitTypeExpr(t.key, sm, out); visitTypeExpr(t.value, sm, out) }
            is UnionType -> for (b in t.branches) visitTypeExpr(b.type, sm, out)
            is xdl.schema.ast.RefinedType -> {
                visitTypeExpr(t.base, sm, out)
                // `where` opens a clause, as `with` and `for` do, and takes their token type.
                out.put(t.whereLoc, sm, KW_WHERE_LEN, SemanticTokensLegend.TYPE_KEYWORD)
                visitPredicate(t.predicate, sm, out)
            }
            is PrimitiveType -> Unit  // the base pass types it
        }
    }

    /**
     * Puts the tokens of the refinement keywords of [p] (`RefinementKeyword` in `:xdl-schema`), which the lexer reads
     * as identifiers. Their token types follow the captures of `tree-sitter/tree-sitter-xdls/queries/highlights.scm`:
     *
     * - `matches` and `in` are `operator`, as are the comparison operators and `..`, which the base pass types;
     * - `it` and `length`, the subject of the predicate, are `variable` with `defaultLibrary`, the LSP 3.17 modifier
     *   for a symbol of the standard library.
     *
     * [visitTypeExpr] puts the token of `where`.
     */
    private fun visitPredicate(p: xdl.schema.ast.Predicate, sm: SourceMap, out: MutableMap<Int, SemanticToken>) {
        when (p) {
            is xdl.schema.ast.ComparisonPredicate ->
                emitSubject(p.subject, p.loc, sm, out)
            is xdl.schema.ast.RangeMembershipPredicate -> {
                emitSubject(p.subject, p.loc, sm, out)
                out.put(p.inLoc, sm, KW_IN_LEN, SemanticTokensLegend.TYPE_OPERATOR)
            }
            is xdl.schema.ast.SetMembershipPredicate -> {
                // The subject of a set membership, which its node does not hold, is always `it`, since a set
                // membership has no `length` form.
                emitSubject(xdl.schema.ast.PredicateSubject.Value, p.loc, sm, out)
                out.put(p.inLoc, sm, KW_IN_LEN, SemanticTokensLegend.TYPE_OPERATOR)
            }
            is xdl.schema.ast.MatchesPredicate -> {
                emitSubject(xdl.schema.ast.PredicateSubject.Value, p.loc, sm, out)
                out.put(p.matchesLoc, sm, KW_MATCHES_LEN, SemanticTokensLegend.TYPE_OPERATOR)
                // The pattern is a string literal, which the base pass types.
            }
        }
    }

    private fun emitSubject(
        subject: xdl.schema.ast.PredicateSubject,
        subjectLoc: Int,
        sm: SourceMap,
        out: MutableMap<Int, SemanticToken>,
    ) {
        val length = when (subject) {
            xdl.schema.ast.PredicateSubject.Value -> KW_IT_LEN
            xdl.schema.ast.PredicateSubject.Length -> KW_LENGTH_LEN
        }
        out.put(
            subjectLoc, sm, length,
            SemanticTokensLegend.TYPE_VARIABLE, SemanticTokensLegend.MOD_DEFAULT_LIBRARY,
        )
    }

    private const val KW_IT_LEN = 2
    private const val KW_IN_LEN = 2
    private const val KW_WHERE_LEN = 5
    private const val KW_LENGTH_LEN = 6
    private const val KW_MATCHES_LEN = 7
}
