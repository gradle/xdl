package xdl.lsp

import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.SymbolKind
import xdl.schema.ast.ExtensionDecl
import xdl.schema.ast.PropertyDecl
import xdl.schema.ast.RecordDecl
import xdl.schema.ast.SchemaFile
import xdl.schema.ast.RootDecl
import xdl.schema.ast.TopLevelDecl
import xdl.schema.ast.TraitDecl
import xdl.schema.ast.TypeAliasDecl
import xdl.schema.ast.TypeRef
import xdl.schema.ast.packageParts
import xdl.text.SourceMap

/**
 * The outline of a schema (`textDocument/documentSymbol`): a symbol for each top-level declaration, with its property
 * declarations as children. A body block name has no level of its own, since it repeats the declaration in the
 * outline. The `range` of a symbol spans the declaration, which an editor highlights when the caret enters it. Its
 * `selectionRange` spans the name, where an editor puts the caret.
 *
 * The properties that the traits of a `with` clause supply are shown, in groups. The registry merges them into the
 * carrier, whose properties are then more than its body holds, and the AST holds only the body. Each trait of the
 * clause gets one [SymbolKind.Interface] group, the icon of a trait in the outline, with the trait's properties as
 * children. The groups follow the declaration's own properties, in the order of the clause.
 *
 * Deliberate: the properties of a trait are grouped, and not listed beside the declaration's own. LSP has no marker
 * for an inherited symbol, and two traits can supply properties.
 *
 * A trait resolves by [SchemaIndex.resolveFromFile], as goto-definition resolves it, so a group shows while the text
 * is edited, with no built registry. A reference that resolves to nothing, or not to a trait, gives no group, and the
 * diagnostics report it.
 *
 * Each range of a group is in the outlined document, at the reference to the trait. An LSP `DocumentSymbol` has its
 * ranges in that document, and the range of a child in its parent's. A trait is often declared in another document. A
 * click on a group or on one of its properties puts the caret on `with Foo`, from where goto-definition
 * reaches the trait.
 *
 * Deliberate: the group takes the range of the reference, and each of its properties an empty range at its start, and
 * not the same range. A breadcrumb resolver keeps the last symbol whose range holds the caret, as
 * LSP4IJ's `LSPDocumentSymbolUtils.getContainingDocumentSymbolDatas` does. With one range, the breadcrumbs of a caret
 * on `with Foo` would show the last property of the trait. With the empty ranges, only the group holds a caret inside
 * the name, and the breadcrumbs read `Server › Named`.
 *
 * Deliberate: the empty range is at the start of the reference and not at its end, since after typing a name the caret
 * is at its end. LSP4IJ and VS Code test a range inclusively at both ends, so on the first character of the reference
 * the breadcrumbs still show the last property of the trait.
 */
internal object SchemaDocumentSymbols {

    fun build(file: SchemaFile, sourceMap: SourceMap, index: SchemaIndex): List<DocumentSymbol> =
        file.decls.map { decl -> symbolFor(decl, file, sourceMap, index) }

    private fun symbolFor(
        decl: TopLevelDecl,
        file: SchemaFile,
        sm: SourceMap,
        index: SchemaIndex,
    ): DocumentSymbol {
        val nameId = decl.name
        return DocumentSymbol(
            nameId.name,
            SchemaDecls.symbolKindOf(decl),
            decl.rangeIn(sm),
            nameId.rangeIn(sm),
            null,
            propertyChildren(decl, sm) + traitGroups(decl, file, sm, index),
        )
    }

    private fun propertyChildren(decl: TopLevelDecl, sm: SourceMap): List<DocumentSymbol> =
        SchemaDecls.propertiesOf(decl).map { prop ->
            propertySymbol(prop, prop.rangeIn(sm), prop.name.rangeIn(sm))
        }

    private fun traitsOf(decl: TopLevelDecl): List<TypeRef> = when (decl) {
        is RootDecl -> decl.traits
        is RecordDecl -> decl.traits
        is ExtensionDecl -> decl.traits
        is TraitDecl, is TypeAliasDecl -> emptyList()
    }

    /**
     * The groups of the `with` clause of [decl]. The `for` clause of an extension gives none, since a target supplies
     * no property to the body of the extension (`docs/specs/extension-targets.md` §6).
     */
    private fun traitGroups(
        decl: TopLevelDecl,
        file: SchemaFile,
        sm: SourceMap,
        index: SchemaIndex,
    ): List<DocumentSymbol> =
        traitsOf(decl).mapNotNull { ref -> traitGroup(ref, file, sm, index) }

    private fun traitGroup(
        ref: TypeRef,
        file: SchemaFile,
        sm: SourceMap,
        index: SchemaIndex,
    ): DocumentSymbol? {
        val indexed = AstWalk.resolveTypeRef(ref, file, index) ?: return null
        val trait = indexed.decl as? TraitDecl ?: return null
        val anchor = ref.rangeIn(sm)
        // The children take an empty range at the start of the reference; see `SchemaDocumentSymbols`.
        val childAnchor = Range(anchor.start, anchor.start)
        return DocumentSymbol(
            indexed.qname.last,
            SchemaDecls.symbolKindOf(trait),
            anchor,
            anchor,
            crossPackageDetail(indexed.qname.let(SchemaDecls::packageOf), file),
            // A trait with no property still gets a group, which shows that the declaration carries the trait.
            trait.properties.map { prop -> propertySymbol(prop, childAnchor, childAnchor) },
        )
    }

    /** The package of the trait as the detail of its group, or null when it is the package of the outlined document. */
    private fun crossPackageDetail(traitPackage: String?, file: SchemaFile): String? {
        val ownPackage = file.packageParts.joinToString(".").takeIf { it.isNotEmpty() }
        return traitPackage.takeIf { it != ownPackage }
    }

    /**
     * The symbol of [prop], with the ranges that the caller gives. A property of the body takes the ranges of its
     * declaration. A property of a trait takes the empty range of its group (see [SchemaDocumentSymbols]).
     */
    private fun propertySymbol(prop: PropertyDecl, range: Range, selectionRange: Range): DocumentSymbol =
        DocumentSymbol(
            prop.name.name,
            SymbolKind.Property,
            range,
            selectionRange,
            renderPropertyType(prop),
            null,
        )
}
