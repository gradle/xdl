package xdl.lsp

import org.eclipse.lsp4j.TypeHierarchyItem
import xdl.eval.DocResolution
import xdl.eval.DocTarget
import xdl.eval.QName
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRefinement
import xdl.eval.ResolvedTrait
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion
import xdl.eval.SchemaRegistry
import xdl.schema.ast.SchemaFile
import xdl.schema.ast.TopLevelDecl
import xdl.schema.ast.TypeRef

/**
 * The type hierarchy of a schema (LSP 3.17). `textDocument/prepareTypeHierarchy` maps a cursor to one declaration, and
 * `typeHierarchy/supertypes` and `typeHierarchy/subtypes` walk the relation from an item that the client sends back.
 *
 * The relation is a relation of the schema. A declaration is a subtype of each trait of its `with` clause, and of each
 * union that admits it as a branch:
 *
 * - a root and an extension have their `with` traits as supertypes;
 * - a record has its `with` traits, then the unions that admit it, as supertypes;
 * - a refinement alias has the unions that admit it as supertypes;
 * - a trait has the roots, then the records, then the extensions that carry it, as subtypes;
 * - a union alias has its named branches, in resolved order, as subtypes;
 * - a transparent alias has neither.
 *
 * The generated Java facades state the same relation where Java can, and do not define it. A branch that a union
 * cannot name in its `permits` clause, one generated in another package or build, is in a nested wrapper record. That
 * changes the Java and not the schema, so nothing here filters by package.
 *
 * The `for` clause is left out in both directions, whatever kind it names (`docs/specs/extension-targets.md` §6).
 *
 * The provider reads the resolved model and not the AST, with two losses. The registry flattens a union nested in a
 * union, so the inner alias is not a subtype of the outer one, while its branches are. A primitive, list or map branch
 * declares nothing, and has no item. The same reading lists only once a branch that two composed unions share, since
 * the registry merges it.
 *
 * Each list has a fixed order, stated at its member, so that two equal requests show the same view.
 */
internal object TypeHierarchyProvider {

    /** The key of the qname of the declaration in the data of an item ([TypeHierarchyItem.getData]). */
    private const val DATA_QNAME = "qname"

    /** The key of the kind of the declaration, which names the table of the index that holds it. */
    private const val DATA_KIND = "kind"

    // region Prepare
    /**
     * The item of the declaration at the cursor, or none. [element] is the element at [cursor] in [file], or null on
     * whitespace or punctuation, which give the enclosing declaration. A name of a declaration gives that declaration,
     * and a reference gives its referent. A position in a body gives the enclosing declaration, as an editor shows the
     * hierarchy of a class from anywhere in it.
     *
     * The ranges come from [index] and not from the buffer, so that an item agrees with itself while the buffer is a
     * keystroke ahead. A declaration that the index does not hold yet gives none.
     */
    fun prepare(
        element: SchemaNamedElement?,
        cursor: Int,
        file: SchemaFile,
        index: SchemaIndex,
    ): List<TypeHierarchyItem> =
        listOfNotNull(declFor(element, cursor, file, index)?.let { itemFor(it) })

    private fun declFor(
        element: SchemaNamedElement?,
        cursor: Int,
        file: SchemaFile,
        index: SchemaIndex,
    ): IndexedDecl<TopLevelDecl>? = when (element) {
        null -> enclosingDecl(cursor, file, index)
        // A declaration name, and its keyword, which gives the same name and kind.
        is SchemaNamedElement.DeclName -> lookup(SchemaDecls.qnameFor(file, element.name), element.kind, index)
        // A position in a body gives the declaration that owns it.
        is SchemaNamedElement.BodyBlockName ->
            lookup(SchemaDecls.qnameFor(file, element.ownerName), element.ownerKind, index)
        is SchemaNamedElement.PropertyDeclName ->
            lookup(SchemaDecls.qnameFor(file, element.ownerName), element.ownerKind, index)
        // A reference resolves as goto-definition resolves it.
        is SchemaNamedElement.TypeRefName -> AstWalk.resolveWrittenName(element.qname, file, index)
        // A `TypeRef` branch gives the declaration it names, and a primitive or structural branch gives its alias.
        is SchemaNamedElement.UnionBranch ->
            (element.type as? TypeRef)?.let { AstWalk.resolveTypeRef(it, file, index) }
                ?: enclosingDecl(cursor, file, index)
        // A doc reference to a declaration gives that declaration. One that names a property or a branch, or did not
        // resolve, gives the declaration whose doc holds it.
        is SchemaNamedElement.DocReference ->
            ((element.resolution as? DocResolution.Resolved)?.target as? DocTarget.Decl)
                ?.let { lookup(it.qname, DocReferenceRefs.declKindOf(it.kind), index) }
                ?: enclosingDecl(cursor, file, index)
    }

    /**
     * The top-level declaration whose range holds [cursor]. Top-level declarations do not nest, and `minByOrNull`
     * takes the smallest anyway, so that the result does not depend on that.
     */
    private fun enclosingDecl(cursor: Int, file: SchemaFile, index: SchemaIndex): IndexedDecl<TopLevelDecl>? {
        val decl = file.decls
            .filter { cursor in it.loc..it.endLoc }
            .minByOrNull { it.endLoc - it.loc }
            ?: return null
        return lookup(SchemaDecls.qnameFor(file, decl.name.name), SchemaDecls.kindOf(decl), index)
    }
    // endregion

    // region Supertypes and subtypes
    /**
     * The supertypes of [item]: its traits, sorted by qname, and for a record the unions that admit it after them. The
     * traits come first, since a `with` clause is in the text of the declaration, and a union in the text of another
     * declaration.
     */
    fun supertypes(item: TypeHierarchyItem, registry: SchemaRegistry, index: SchemaIndex): List<TypeHierarchyItem> {
        val (qname, kind) = decode(item) ?: return emptyList()
        return when (kind) {
            DeclKind.Root -> traitItems(registry.resolveRootByQName(qname)?.traits, index)
            DeclKind.Record -> {
                val record = registry.resolveRecord(qname) ?: return emptyList()
                traitItems(record.traits, index) + unionsAdmitting(registry, index) { it === record }
            }
            DeclKind.Extension -> traitItems(registry.resolveExtensionByQName(qname)?.traits, index)
            DeclKind.Trait -> emptyList() // a trait has no `with` clause
            DeclKind.TypeAlias -> when (registry.typeAliases()[qname]) {
                // The match is by alias qname and not by identity, since the branch is another `ResolvedRefinement`,
                // stamped with the same alias name.
                is ResolvedRefinement ->
                    unionsAdmitting(registry, index) { it is ResolvedRefinement && it.aliasName == qname }
                else -> emptyList()
            }
        }
    }

    /**
     * The subtypes of [item]. For a trait, they are its carriers: the roots, by block name, then the records and the
     * extensions, by qname. Each list is in the sorted order of the registry. For a union alias, they are its named
     * branches in resolved order, which is the written order only when it composes no other union. A nested alias gives
     * its branches at the position where it is written, and a type reached twice keeps its first position.
     */
    fun subtypes(item: TypeHierarchyItem, registry: SchemaRegistry, index: SchemaIndex): List<TypeHierarchyItem> {
        val (qname, kind) = decode(item) ?: return emptyList()
        return when (kind) {
            DeclKind.Trait -> {
                val trait = registry.resolveTrait(qname) ?: return emptyList()
                val roots = registry.allRoots().filter { trait in it.traits }
                    .mapNotNull { index.findRoot(it.qname) }
                val records = registry.allRecords().filter { trait in it.traits }
                    .mapNotNull { index.findRecord(it.qname) }
                // `it.traits` is the `with` clause. The `for` clause, `targetTraits`, is left out
                // (`docs/specs/extension-targets.md` §6).
                val extensions = registry.allExtensions().filter { trait in it.traits }
                    .mapNotNull { index.findExtension(it.qname) }
                (roots + records + extensions).map { itemFor(it) }
            }
            DeclKind.TypeAlias -> (registry.typeAliases()[qname] as? ResolvedUnion)
                ?.branches.orEmpty()
                .mapNotNull { branchDecl(it, index) }
                .map { itemFor(it) }
            else -> emptyList()
        }
    }

    private fun traitItems(traits: Set<ResolvedTrait>?, index: SchemaIndex): List<TypeHierarchyItem> =
        traits.orEmpty()
            .sortedBy { it.qname.toString() }
            .mapNotNull { index.findTrait(it.qname) }
            .map { itemFor(it) }

    /**
     * The unions that have a branch that [branch] matches, sorted by qname. `typeAliases()` is in the order of the
     * build, which follows the order in which the documents were read.
     */
    private fun unionsAdmitting(
        registry: SchemaRegistry,
        index: SchemaIndex,
        branch: (ResolvedType) -> Boolean,
    ): List<TypeHierarchyItem> =
        registry.typeAliases().entries
            .filter { (_, type) -> type is ResolvedUnion && type.branches.any(branch) }
            .sortedBy { it.key.toString() }
            .mapNotNull { index.findTypeAlias(it.key) }
            .map { itemFor(it) }

    /**
     * The declaration that a union branch names, a record or a refinement alias, or null for a primitive, list or map
     * branch.
     */
    private fun branchDecl(branch: ResolvedType, index: SchemaIndex): IndexedDecl<TopLevelDecl>? = when (branch) {
        is ResolvedRecord -> index.findRecord(branch.qname)
        is ResolvedRefinement -> index.findTypeAlias(branch.aliasName)
        else -> null
    }
    // endregion

    // region Items and their payload
    /**
     * The item of [indexed]. Its `detail` holds the kind and the package, if any, so that two declarations of one name
     * in two packages differ in the view. Its kind is [SchemaDecls.symbolKindOf], so that its icon is the icon of the
     * outline. Its data holds the qname and the kind of the declaration, which find it again in any universe.
     */
    fun itemFor(indexed: IndexedDecl<TopLevelDecl>): TypeHierarchyItem {
        val kind = SchemaDecls.kindOf(indexed.decl)
        val pkg = SchemaDecls.packageOf(indexed.qname)
        return TypeHierarchyItem(
            indexed.qname.last,
            SchemaDecls.symbolKindOf(indexed.decl),
            indexed.uri,
            indexed.decl.rangeIn(indexed.sourceMap),
            indexed.decl.name.rangeIn(indexed.sourceMap),
            if (pkg == null) kind.display else "${kind.display} ($pkg)",
        ).apply {
            data = mapOf(DATA_QNAME to indexed.qname.toString(), DATA_KIND to kind.name)
        }
    }

    /**
     * The qname and the kind that [itemFor] writes into the data of [item], or null for an item that this server did
     * not write. The data is a `com.google.gson.JsonObject` after a JSON round trip, and a `Map` for a client in the
     * same process, and [JsonArgs.readObjectField] reads both. No segment of a qname holds a `.`, so a split on it
     * inverts `QName.toString`.
     */
    private fun decode(item: TypeHierarchyItem): Pair<QName, DeclKind>? {
        val data = item.data ?: return null
        val qname = JsonArgs.readString(JsonArgs.readObjectField(data, DATA_QNAME)) ?: return null
        val kindName = JsonArgs.readString(JsonArgs.readObjectField(data, DATA_KIND)) ?: return null
        val kind = DeclKind.entries.firstOrNull { it.name == kindName } ?: return null
        val parts = qname.split('.')
        if (parts.any { it.isEmpty() }) return null
        return QName(parts) to kind
    }

    /**
     * The declaration of [qname] in the table of [kind].
     *
     * Deliberate: it does not call [SchemaIndex.findAnyByQName], which gives the first table that holds a qname that
     * two kinds share, while the item carries its kind.
     */
    private fun lookup(qname: QName, kind: DeclKind, index: SchemaIndex): IndexedDecl<TopLevelDecl>? = when (kind) {
        DeclKind.Root -> index.findRoot(qname)
        DeclKind.Record -> index.findRecord(qname)
        DeclKind.Trait -> index.findTrait(qname)
        DeclKind.Extension -> index.findExtension(qname)
        DeclKind.TypeAlias -> index.findTypeAlias(qname)
    }
    // endregion
}
