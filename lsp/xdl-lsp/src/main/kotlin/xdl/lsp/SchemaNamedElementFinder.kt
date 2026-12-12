package xdl.lsp

import xdl.eval.ResolvedDocReference
import xdl.text.SourceMap
import xdl.schema.ast.BodyBlock
import xdl.schema.ast.ExtensionDecl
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

/**
 * The named element of a schema at a cursor. The walk descends into type expressions. For example, it finds a type
 * reference nested in `[String: [Bar]]`.
 */
internal object SchemaNamedElementFinder {

    /**
     * The element at [cursor]. [docReferences] are the `///` references of the document, resolved by
     * `xdl.eval.XdlsDocResolver.resolveDocument`, since resolving one reads the registry, which this walk does not
     * have. The walk tests them first. No other element overlaps them, since a doc comment is outside every name and
     * outside the range of the declaration that it documents.
     *
     * Deliberate: [docReferences] has no default value, so that a caller with none passes an empty list and does not
     * leave the argument out by mistake.
     */
    fun find(
        file: SchemaFile,
        cursor: Int,
        sm: SourceMap,
        docReferences: List<ResolvedDocReference>,
    ): SchemaNamedElement? {
        docReferenceAt(docReferences, cursor, sm)?.let { return it }
        for (decl in file.decls) {
            val r = visitTopLevel(decl, cursor, sm)
            if (r != null) return r
        }
        return null
    }

    private fun docReferenceAt(
        references: List<ResolvedDocReference>,
        cursor: Int,
        sm: SourceMap,
    ): SchemaNamedElement.DocReference? {
        val ref = references.firstOrNull { cursor >= it.loc && cursor < it.endLoc } ?: return null
        return SchemaNamedElement.DocReference(ref, Positions.rangeFor(ref.loc, ref.endLoc, sm))
    }

    private fun visitTopLevel(decl: xdl.schema.ast.TopLevelDecl, cursor: Int, sm: SourceMap): SchemaNamedElement? {
        if (cursor !in decl.loc..decl.endLoc) return null
        val ident = decl.name
        if (cursor in ident.loc..<ident.endLoc) {
            return SchemaNamedElement.DeclName(ident.name, SchemaDecls.kindOf(decl), ident.rangeIn(sm))
        }
        // The keyword of a declaration hovers as the declaration. A client that reads only the line of a link
        // `[Name](file:///…#L<line>:<character>)` puts the caret at column 0, on the keyword
        // (`docs/specs/xdls-doc-references.md` §5). The range of a declaration starts at its keyword, or at its
        // `closed` modifier, after its `///` run (`TopLevelDecl`). The span from the start of the declaration to before
        // its name then holds the keyword, any `closed` before it and the spaces after it, and never a doc comment.
        if (cursor in decl.loc..<ident.loc) {
            return SchemaNamedElement.DeclName(
                ident.name, SchemaDecls.kindOf(decl), ident.rangeIn(sm), hoverOnly = true,
            )
        }
        return when (decl) {
            is RootDecl -> visitRoot(decl, cursor, sm)
            is RecordDecl -> visitRecord(decl, cursor, sm)
            is TraitDecl -> visitTrait(decl, cursor, sm)
            is ExtensionDecl -> visitExtension(decl, cursor, sm)
            is TypeAliasDecl -> visitTypeAlias(decl, cursor, sm)
        }
    }

    private fun visitRoot(decl: RootDecl, cursor: Int, sm: SourceMap): SchemaNamedElement? {
        visitTypeRefsInline(decl.traits, cursor, sm)?.let { return it }
        return visitBody(decl.root, decl.name.name, DeclKind.Root, cursor, sm)
    }

    private fun visitRecord(decl: RecordDecl, cursor: Int, sm: SourceMap): SchemaNamedElement? {
        visitTypeRefsInline(decl.traits, cursor, sm)?.let { return it }
        return visitProps(
            decl.properties, decl.name.name, DeclKind.Record, cursor, sm,
            bodyStart = decl.traits.lastOrNull()?.endLoc ?: decl.name.endLoc,
        )
    }

    private fun visitTrait(decl: TraitDecl, cursor: Int, sm: SourceMap): SchemaNamedElement? {
        return visitProps(
            decl.properties, decl.name.name, DeclKind.Trait, cursor, sm, bodyStart = decl.name.endLoc,
        )
    }

    private fun visitExtension(decl: ExtensionDecl, cursor: Int, sm: SourceMap): SchemaNamedElement? {
        visitTypeRefsInline(decl.traits, cursor, sm)?.let { return it }
        visitTypeRefsInline(decl.targetTraits, cursor, sm)?.let { return it }
        return visitBody(decl.root, decl.name.name, DeclKind.Extension, cursor, sm)
    }

    /**
     * The element of a type alias. In a union, a cursor in a branch gives the branch
     * ([SchemaNamedElement.UnionBranch]), and not the declaration it names. The reason is that the `///` of a branch
     * is written only on the right side of the alias. The branch spans its type expression only, and a cursor in
     * its `///` run gives nothing, apart from a doc reference, which [find] tests first.
     *
     * A name nested in a structural branch, such as `[A]` or `[K: V]`, gives its [SchemaNamedElement.TypeRefName],
     * the only element that navigates or renames there. A `TypeRef` branch gives the branch. Its hover adds the hover
     * of the declaration it names ([SchemaHoverProvider]), and its goto, references and rename are those of the type
     * reference.
     */
    private fun visitTypeAlias(decl: TypeAliasDecl, cursor: Int, sm: SourceMap): SchemaNamedElement? {
        val aliasType = decl.type
        if (aliasType !is UnionType) return visitTypeExpr(aliasType, cursor, sm)
        for ((i, branch) in aliasType.branches.withIndex()) {
            val branchType = branch.type
            if (cursor !in branchType.loc..branchType.endLoc) continue
            if (branchType !is TypeRef) visitTypeExpr(branchType, cursor, sm)?.let { return it }
            return SchemaNamedElement.UnionBranch(
                decl.name.name, i, branchType, branchType.rangeIn(sm),
            )
        }
        return null
    }

    private fun visitBody(
        body: BodyBlock,
        ownerName: String,
        ownerKind: DeclKind,
        cursor: Int,
        sm: SourceMap,
    ): SchemaNamedElement? {
        if (cursor !in body.loc..body.endLoc) return null
        if (cursor in body.blockName.loc..<body.blockName.endLoc) {
            return SchemaNamedElement.BodyBlockName(
                body.blockName.name, ownerName, ownerKind, body.blockName.rangeIn(sm),
            )
        }
        return visitProps(body.properties, ownerName, ownerKind, cursor, sm, body.blockName.endLoc)
    }

    /**
     * The element among [props]. [bodyStart] is the offset after which the properties start, which [isOnIndentationOf]
     * reads for the first property. It is the end of the block name of a root or an extension. For a record, it is the
     * end of its last `with` trait, or else of its name. For a trait, it is the end of its name.
     */
    private fun visitProps(
        props: List<PropertyDecl>,
        ownerName: String,
        ownerKind: DeclKind,
        cursor: Int,
        sm: SourceMap,
        bodyStart: Int,
    ): SchemaNamedElement? {
        var precedingEnd = bodyStart
        for (prop in props) {
            if (isOnIndentationOf(prop, cursor, precedingEnd, sm)) {
                return SchemaNamedElement.PropertyDeclName(
                    prop.name.name, ownerName, ownerKind, prop.name.rangeIn(sm), hoverOnly = true,
                )
            }
            precedingEnd = prop.endLoc
            if (cursor !in prop.loc..prop.endLoc) continue
            if (cursor in prop.name.loc..<prop.name.endLoc) {
                return SchemaNamedElement.PropertyDeclName(
                    prop.name.name, ownerName, ownerKind, prop.name.rangeIn(sm),
                )
            }
            val r = visitTypeExpr(prop.type, cursor, sm)
            if (r != null) return r
        }
        return null
    }

    /**
     * Whether [cursor] is on the indentation of the line of [prop], where [precedingEnd] is the end of what comes
     * before [prop] in its body.
     *
     * A link to `[Decl.prop]` puts the caret, in a client that reads only the line, at column 0 of the property's
     * line, on its indentation. The indentation then hovers as the property, as the keyword of a declaration hovers
     * as the declaration. The span runs from the start of the line to the first property name on it. Properties are
     * separated by whitespace, so one line can hold several, as in `{ a: Int b: String }`. Only the first has a line
     * start after [precedingEnd]. The test then refuses `b`, and every property of `record A { x: Int }`, and gives
     * the space between two properties of one line to neither. A `///` run ends with its newline and is outside the
     * property, so the span never holds a doc comment.
     *
     * Deliberate: the function tests the two bounds before it computes the line start. `sm.resolve` then runs only for
     * a cursor before the name of the property, and not for every property of every hover.
     */
    private fun isOnIndentationOf(prop: PropertyDecl, cursor: Int, precedingEnd: Int, sm: SourceMap): Boolean {
        if (cursor <= precedingEnd || cursor >= prop.name.loc) return false
        val lineStart = prop.name.loc - (sm.resolve(prop.name.loc).column - 1)
        return lineStart > precedingEnd && cursor >= lineStart
    }

    private fun visitTypeExpr(t: TypeExpr, cursor: Int, sm: SourceMap): SchemaNamedElement? {
        if (cursor !in t.loc..t.endLoc) return null
        return when (t) {
            is TypeRef -> SchemaNamedElement.TypeRefName(t.name, t.rangeIn(sm))
            is ListType -> visitTypeExpr(t.element, cursor, sm)
            is MapType -> visitTypeExpr(t.key, cursor, sm) ?: visitTypeExpr(t.value, cursor, sm)
            is UnionType -> t.branches.firstNotNullOfOrNull { visitTypeExpr(it.type, cursor, sm) }
            is xdl.schema.ast.RefinedType -> visitTypeExpr(t.base, cursor, sm)
            is PrimitiveType -> null
        }
    }

    private fun visitTypeRefInline(ref: TypeRef, cursor: Int, sm: SourceMap): SchemaNamedElement? {
        if (cursor !in ref.loc..ref.endLoc) return null
        return SchemaNamedElement.TypeRefName(ref.name, ref.rangeIn(sm))
    }

    /** The element in the `with` or `for` clause [refs]. */
    private fun visitTypeRefsInline(refs: List<TypeRef>, cursor: Int, sm: SourceMap): SchemaNamedElement? =
        refs.firstNotNullOfOrNull { visitTypeRefInline(it, cursor, sm) }
}
