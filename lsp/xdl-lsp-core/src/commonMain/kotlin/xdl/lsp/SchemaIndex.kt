package xdl.lsp

import xdl.annotations.StableContract
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.ExtensibleScope
import xdl.eval.QName
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRoot
import xdl.eval.ScopeKey
import xdl.text.SourceMap
import xdl.schema.ast.ExtensionDecl
import xdl.schema.ast.RecordDecl
import xdl.schema.ast.SchemaFile
import xdl.schema.ast.RootDecl
import xdl.schema.ast.TopLevelDecl
import xdl.schema.ast.TraitDecl
import xdl.schema.ast.TypeAliasDecl
import xdl.schema.ast.packageParts

/**
 * The declarations of a set of parsed `.xdls` documents, each with the URI, the source map and the parse of its
 * document. The language features read it for what the registry does not hold, such as where a declaration is
 * written and its `///` docs. It finds a declaration by its qname, and by a simple name that only one declaration of
 * a kind has. The index can hold the schemas of a text that the registry rejects, since [build] checks nothing.
 *
 * Deliberate: this module builds the index, and not the registry build of `:xdl-eval`, which computes no state that
 * only an editor reads.
 */
class SchemaIndex private constructor(
    private val roots: Kind<RootDecl>,
    private val records: Kind<RecordDecl>,
    private val traits: Kind<TraitDecl>,
    private val extensions: Kind<ExtensionDecl>,
    private val typeAliases: Kind<TypeAliasDecl>,
) {
    fun findRoot(qname: QName) = roots.byQName[qname]
    fun findRecord(qname: QName) = records.byQName[qname]
    fun findTrait(qname: QName) = traits.byQName[qname]
    fun findExtension(qname: QName) = extensions.byQName[qname]
    fun findTypeAlias(qname: QName) = typeAliases.byQName[qname]

    fun findRecordBySimpleName(name: String) = records.byUniqueSimpleName[name]

    /**
     * The record that the block head [name] of a configuration names. A qualified head, such as `a.Dep`, names it by
     * its qname ([RuleHeads.absoluteQNameOf]), and a bare head by its simple name.
     */
    fun findRecordByWrittenName(name: String): IndexedDecl<RecordDecl>? {
        val qname = RuleHeads.absoluteQNameOf(name) ?: return findRecordBySimpleName(name)
        return findRecord(qname)
    }

    private fun findTraitBySimpleName(name: String) = traits.byUniqueSimpleName[name]
    private fun findExtensionBySimpleName(name: String) = extensions.byUniqueSimpleName[name]
    private fun findTypeAliasBySimpleName(name: String) = typeAliases.byUniqueSimpleName[name]
    private fun findRootBySimpleName(name: String) = roots.byUniqueSimpleName[name]

    // region All declarations of a kind
    fun allRecords(): Collection<IndexedDecl<RecordDecl>> = records.byQName.values
    fun allTraits(): Collection<IndexedDecl<TraitDecl>> = traits.byQName.values
    fun allTypeAliases(): Collection<IndexedDecl<TypeAliasDecl>> = typeAliases.byQName.values
    fun allRoots(): Collection<IndexedDecl<RootDecl>> = roots.byQName.values

    /**
     * The extensions, whose declared names a `for` clause can name and the type of a property cannot
     * (`docs/specs/extension-targets.md` §2.2).
     */
    fun allExtensions(): Collection<IndexedDecl<ExtensionDecl>> = extensions.byQName.values
    // endregion

    fun allPackageNames(): Set<String> =
        allIndexedDecls().mapNotNull { SchemaDecls.packageOf(it.qname) }.toSet()

    /**
     * Every indexed declaration, kind by kind in the order that the body lists them. Within a kind, the declarations
     * are in the order of the schemas given to [build], and of their text in each schema.
     */
    fun allIndexedDecls(): Sequence<IndexedDecl<TopLevelDecl>> =
        roots.byQName.values.asSequence() +
            records.byQName.values.asSequence() +
            traits.byQName.values.asSequence() +
            extensions.byQName.values.asSequence() +
            typeAliases.byQName.values.asSequence()

    /**
     * The declaration of any kind, in any package, whose simple name is [name]. Null when no kind, or more than one,
     * has exactly one declaration of [name].
     *
     * TODO: Return null when a kind has declarations of [name] in several packages. Today such a kind counts as none,
     * and the name resolves to the only declaration of another kind. With the records `a.Foo` and `b.Foo` and the trait
     * `c.Foo`, `Foo` gives `c.Foo`, where the name is ambiguous.
     */
    fun findAnyBySimpleName(name: String): IndexedDecl<TopLevelDecl>? =
        listOfNotNull(
            findRecordBySimpleName(name),
            findTraitBySimpleName(name),
            findExtensionBySimpleName(name),
            findTypeAliasBySimpleName(name),
            findRootBySimpleName(name),
        ).singleOrNull()

    /**
     * The declaration of [qname]. Only schemas that the registry rejects give one qname to two kinds
     * (`docs/specs/schema-registry.md` §2). The result is then the declaration of the kind that the body reads first.
     */
    fun findAnyByQName(qname: QName): IndexedDecl<TopLevelDecl>? =
        findRecord(qname)
            ?: findTrait(qname)
            ?: findExtension(qname)
            ?: findTypeAlias(qname)
            ?: findRoot(qname)

    /**
     * The declaration that the name [parts] names in the document [fromFile], by the rule of the registry
     * (`docs/specs/schema-registry.md` §4.1). It is null where that rule finds a simple name ambiguous.
     *
     * With [useGlobalFallback], a simple name that neither the document's package nor its imports declare resolves by
     * [findAnyBySimpleName], where the registry reports it unresolved. The fallback serves a feature that only reads,
     * such as navigation, on a text that does not build yet. Without it, the result is null wherever the registry
     * resolves nothing, for a caller that edits the text only where the build resolves the name.
     *
     * Deliberate: the rule of the document comes before the lookup across packages. Two packages can declare one simple
     * name, and [findAnyBySimpleName] then does not give the declaration that the registry resolves in the document's
     * scope.
     */
    @StableContract
    fun resolveFromFile(
        parts: List<String>,
        fromFile: SchemaFile,
        useGlobalFallback: Boolean = true,
    ): IndexedDecl<TopLevelDecl>? {
        if (parts.size > 1) return findAnyByQName(QName(parts))
        val name = parts.single()
        val pkg = fromFile.packageParts
        findAnyByQName(QName(pkg + name))?.let { return it }
        // Two imports of one package do not make a name ambiguous (`docs/specs/schema-registry.md` §4.2).
        val viaImports = fromFile.imports.mapNotNull { imp ->
            findAnyByQName(QName(imp.name.parts.map { it.name } + name))
        }.distinct()
        if (viaImports.size > 1) return null
        viaImports.singleOrNull()?.let { return it }
        return if (useGlobalFallback) findAnyBySimpleName(name) else null
    }

    @StableContract
    fun findScope(scope: ExtensibleScope): IndexedDecl<TopLevelDecl>? = when (scope) {
        is ResolvedRoot -> findRoot(scope.qname)
        is ResolvedRecord -> findRecord(scope.qname)
        is ResolvedExtension -> findExtension(scope.qname)
    }

    /**
     * The declaration that the component at [component] of the head of the defaults rule [entry] names. For a
     * trait-headed rule, it is the trait of that component in the key's [xdl.eval.TraitMembers], the resolved traits in
     * written order. For example, `a.Dup & b.Dup` gives `b.Dup` for its second component. It is null when the key's
     * traits and the head's components differ in number, as they do only for a key built by hand. For any other head,
     * it is the declaration of [EffectiveDefaultsEntry.ownerScope].
     *
     * Deliberate: it reads the declaration in the map of the scope's kind ([findScope]), and not with [findAnyByQName],
     * which gives the first kind with the qname.
     */
    fun indexedForEntryHead(entry: EffectiveDefaultsEntry, component: Int): IndexedDecl<TopLevelDecl>? =
        when (val scope = entry.scope) {
            is ScopeKey.Trait ->
                scope.members.takeIf { it.size == entry.head.size }?.qnames?.getOrNull(component)?.let { findTrait(it) }
            else -> entry.ownerScope?.let { findScope(it) }
        }

    /** The indexed declarations of one kind. */
    private class Kind<D : TopLevelDecl>(
        val byQName: Map<QName, IndexedDecl<D>>,
        val byUniqueSimpleName: Map<String, IndexedDecl<D>>,
    )

    companion object {
        val EMPTY = SchemaIndex(emptyKind(), emptyKind(), emptyKind(), emptyKind(), emptyKind())

        fun build(schemas: List<ParsedSchema>): SchemaIndex {
            val roots = mutableMapOf<QName, IndexedDecl<RootDecl>>()
            val records = mutableMapOf<QName, IndexedDecl<RecordDecl>>()
            val traits = mutableMapOf<QName, IndexedDecl<TraitDecl>>()
            val extensions = mutableMapOf<QName, IndexedDecl<ExtensionDecl>>()
            val typeAliases = mutableMapOf<QName, IndexedDecl<TypeAliasDecl>>()

            for (schema in schemas) {
                val pkgParts = schema.file.packageParts
                for (decl in schema.file.decls) {
                    fun <D : TopLevelDecl> indexed(d: D, ident: xdl.schema.ast.Identifier): IndexedDecl<D> {
                        val qname = QName(pkgParts + ident.name)
                        return IndexedDecl(qname, d, schema.uri, schema.sourceMap, schema.file)
                    }
                    when (decl) {
                        is RootDecl -> indexed(decl, decl.name).also { roots[it.qname] = it }
                        is RecordDecl -> indexed(decl, decl.name).also { records[it.qname] = it }
                        is TraitDecl -> indexed(decl, decl.name).also { traits[it.qname] = it }
                        is ExtensionDecl -> indexed(decl, decl.name).also { extensions[it.qname] = it }
                        is TypeAliasDecl -> indexed(decl, decl.name).also { typeAliases[it.qname] = it }
                    }
                }
            }

            return SchemaIndex(
                roots = Kind(roots, uniqueBySimpleName(roots)),
                records = Kind(records, uniqueBySimpleName(records)),
                traits = Kind(traits, uniqueBySimpleName(traits)),
                extensions = Kind(extensions, uniqueBySimpleName(extensions)),
                typeAliases = Kind(typeAliases, uniqueBySimpleName(typeAliases)),
            )
        }

        private fun <D : TopLevelDecl> uniqueBySimpleName(
            byQName: Map<QName, IndexedDecl<D>>,
        ): Map<String, IndexedDecl<D>> =
            byQName.values
                .groupBy { it.qname.last }
                .mapNotNull { (name, list) -> if (list.size == 1) name to list.single() else null }
                .toMap()

        private fun <D : TopLevelDecl> emptyKind() = Kind<D>(emptyMap(), emptyMap())
    }
}

/** A declaration of a [SchemaIndex], with the document that declares it. */
@StableContract
data class IndexedDecl<out D : TopLevelDecl>(
    val qname: QName,
    val decl: D,
    val uri: String,
    val sourceMap: SourceMap,
    /**
     * The parse of the document that declares [decl], the instance given to [SchemaIndex.build]. A `///` doc
     * reference in [decl]'s docs resolves in the package and the imports of this document
     * (`docs/specs/xdls-doc-references.md` §3). This holds also where a hover in another document shows the docs.
     */
    val file: SchemaFile,
)

/** A parsed `.xdls` document, an input of [SchemaIndex.build]. */
data class ParsedSchema(
    val uri: String,
    val file: SchemaFile,
    val sourceMap: SourceMap,
    /**
     * Whether the editor must not change the document, such as a schema that a dependency's jar holds. It does not bar
     * a feature that only reads the document, such as navigation.
     */
    val readOnly: Boolean = false,
)
