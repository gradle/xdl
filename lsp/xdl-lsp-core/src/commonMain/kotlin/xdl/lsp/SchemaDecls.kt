package xdl.lsp

import xdl.annotations.StableContract
import xdl.lsp.protocol.*
import xdl.eval.ExtensibleScope
import xdl.eval.QName
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRefinement
import xdl.eval.ResolvedRoot
import xdl.eval.ResolvedTrait
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion
import xdl.eval.SchemaRegistry
import xdl.eval.declaredProperties
import xdl.eval.renderTypeName
import xdl.schema.ast.DocComment
import xdl.schema.ast.ExtensionDecl
import xdl.schema.ast.PropertyDecl
import xdl.schema.ast.RecordDecl
import xdl.schema.ast.SchemaFile
import xdl.schema.ast.RootDecl
import xdl.schema.ast.TopLevelDecl
import xdl.schema.ast.TraitDecl
import xdl.schema.ast.TypeAliasDecl
import xdl.schema.ast.TypeExpr
import xdl.schema.ast.TypeRef
import xdl.schema.ast.UnionBranch
import xdl.schema.ast.packageParts
import xdl.schema.ast.surfaceString

/**
 * The readings of a schema declaration that the language features share in `.xdls` and `.xdl` documents. With them,
 * each feature reads a declaration the same way. Its functions read the AST of a declaration through a [SchemaIndex],
 * and some read the resolved scope of the registry too.
 *
 * A `with` clause merges the properties of its traits into the resolved scope ([ExtensibleScope.declaredProperties]),
 * and not into the body of the declaration in the AST. The functions here then read a property that a trait supplies
 * from the trait's declaration ([contributingTrait]).
 */
object SchemaDecls {

    // region Facts about a declaration
    /** The properties that the body of [decl] declares, without those that its traits supply. */
    fun propertiesOf(decl: TopLevelDecl): List<PropertyDecl> = when (decl) {
        is RootDecl -> decl.root.properties
        is ExtensionDecl -> decl.root.properties
        is RecordDecl -> decl.properties
        is TraitDecl -> decl.properties
        is TypeAliasDecl -> emptyList()
    }

    internal fun ownPropertyDecl(decl: TopLevelDecl, propName: String): PropertyDecl? =
        propertiesOf(decl).firstOrNull { it.name.name == propName }

    fun kindOf(decl: TopLevelDecl): DeclKind = when (decl) {
        is RootDecl -> DeclKind.Root
        is RecordDecl -> DeclKind.Record
        is TraitDecl -> DeclKind.Trait
        is ExtensionDecl -> DeclKind.Extension
        is TypeAliasDecl -> DeclKind.TypeAlias
    }

    fun kindOf(scope: ExtensibleScope): DeclKind = when (scope) {
        is ResolvedRoot -> DeclKind.Root
        is ResolvedRecord -> DeclKind.Record
        is ResolvedExtension -> DeclKind.Extension
    }

    fun isClosed(decl: TopLevelDecl): Boolean = when (decl) {
        is RootDecl -> decl.closed
        is RecordDecl -> decl.closed
        is TraitDecl -> decl.closed
        is ExtensionDecl -> decl.closed
        is TypeAliasDecl -> false
    }

    /** The kind of [decl] in the header of a hover, such as `closed root` in `**demo.T** (closed root)`. */
    fun kindDisplay(decl: TopLevelDecl): String = kindDisplay(kindOf(decl), isClosed(decl))

    fun kindDisplay(scope: ExtensibleScope): String = kindDisplay(kindOf(scope), scope.closed)

    private fun kindDisplay(kind: DeclKind, closed: Boolean): String =
        if (closed) "closed ${kind.display}" else kind.display

    fun symbolKindOf(decl: TopLevelDecl): SymbolKind = when (decl) {
        is RootDecl -> SymbolKind.Class
        is RecordDecl -> SymbolKind.Struct
        is TraitDecl -> SymbolKind.Interface
        is ExtensionDecl -> SymbolKind.Class
        is TypeAliasDecl -> SymbolKind.TypeParameter
    }

    /**
     * The [CompletionItemKind] of a declaration of [kind]. It has the name of the kind that [symbolKindOf] gives, for
     * each kind but a type alias, which is `Enum` here and `TypeParameter` there.
     */
    fun completionKindOf(kind: DeclKind): CompletionItemKind = when (kind) {
        DeclKind.Root -> CompletionItemKind.Class
        DeclKind.Record -> CompletionItemKind.Struct
        DeclKind.Trait -> CompletionItemKind.Interface
        DeclKind.Extension -> CompletionItemKind.Class
        DeclKind.TypeAlias -> CompletionItemKind.Enum
    }
    // endregion

    // region Qualified names
    fun packageOf(qname: QName): String? =
        qname.parts.dropLast(1).takeIf { it.isNotEmpty() }?.joinToString(".")

    fun qnameFor(file: SchemaFile, simpleName: String): QName =
        QName(file.packageParts + simpleName)
    // endregion

    // region Where a property is declared
    /**
     * The declaration of [propName] in [scope], in the body of [ownerDecl] or else in the trait that supplies it
     * ([contributingTrait]). Null when neither declares it, or when the index has no parse of the trait.
     * [locationOfProperty] looks in the same two places, so that the docs and the location of a property come from
     * one declaration.
     */
    @StableContract
    fun propertyDeclFor(
        propName: String,
        ownerDecl: TopLevelDecl?,
        scope: ExtensibleScope?,
        index: SchemaIndex,
    ): PropertyDecl? {
        ownerDecl?.let { owner -> ownPropertyDecl(owner, propName)?.let { return it } }
        val trait = scope?.let { contributingTrait(propName, it) } ?: return null
        return index.findTrait(trait.qname)?.let { ownPropertyDecl(it.decl, propName) }
    }

    /**
     * The indexed declaration in whose document the `///` docs of [propName] in [scope] are written. It is the trait
     * that supplies the property ([contributingTrait]) when the index holds it, else [scope]'s own declaration. A doc
     * reference in those docs resolves in the package and the imports of that document
     * (`docs/specs/xdls-doc-references.md` §3), which only its [IndexedDecl] holds.
     */
    @StableContract
    fun docOwnerOf(propName: String, scope: ExtensibleScope?, index: SchemaIndex): IndexedDecl<TopLevelDecl>? =
        scope?.let { declaringDecl(propName, it, index) ?: index.findScope(it) }

    private fun declaringDecl(
        propName: String,
        scope: ExtensibleScope,
        index: SchemaIndex,
    ): IndexedDecl<TopLevelDecl>? {
        val own = index.findScope(scope)
        if (own != null && ownPropertyDecl(own.decl, propName) != null) return own
        return contributingTrait(propName, scope)?.let { index.findTrait(it.qname) }
    }

    /**
     * The trait of [scope]'s `with` clause that supplies [propName], or null when no trait supplies it, as for a
     * property of the scope's body. At most one trait supplies a name, by the rule of the registry build
     * (`docs/specs/schema-registry.md` §2).
     */
    fun contributingTrait(propName: String, scope: ExtensibleScope): ResolvedTrait? =
        scope.traits.singleOrNull { trait -> trait.properties.any { it.name == propName } }

    fun contributingTraitName(propName: String, scope: ExtensibleScope): String? =
        contributingTrait(propName, scope)?.qname?.last

    /**
     * The declaration that owns [propName] in [scope], as its qname and its kind: the trait that supplies the property
     * ([contributingTrait]), else [scope]. A property that a trait supplies then has one owner in every scope that
     * carries the trait.
     */
    fun propertyOwner(scope: ExtensibleScope, propName: String): Pair<QName, DeclKind> =
        contributingTrait(propName, scope)?.let { it.qname to DeclKind.Trait }
            ?: (scope.qname to kindOf(scope))
    // endregion

    // region Doc comments
    fun docsForProperty(
        propName: String,
        ownerDecl: TopLevelDecl?,
        scope: ExtensibleScope?,
        index: SchemaIndex,
    ): List<DocComment> = propertyDeclFor(propName, ownerDecl, scope, index)?.docs.orEmpty()

    fun docsForQName(index: SchemaIndex, qname: QName): List<DocComment> =
        index.findAnyByQName(qname)?.decl?.docs.orEmpty()

    /**
     * The docs of a property's completion item, those of the first step that gives any. The steps:
     *
     * 1. The property's `///` docs, also where a trait declares it ([propertyDeclFor]).
     * 2. The docs of the declaration that [resolvedType] names, found by the qname of a [ResolvedRecord] or by the
     *    `aliasName` of a union or a refinement. A lookup by qname finds the right declaration when two packages
     *    declare its simple name.
     * 3. The docs of the declaration that the property's [TypeRef] names, found in the index by its name. The step
     *    looks up a single-part name with [SchemaIndex.findAnyBySimpleName] (see its `TODO`).
     *
     * Step 3 comes last, since it reads a written name where step 2 reads a resolved type. It finds the docs of a
     * transparent alias, such as `type Id = String` or `type Names = [String]`, whose name the resolved type does not
     * keep. A null [resolvedType] skips step 2, for an item built from the parse of a typed record, with no resolved
     * type.
     *
     * Deliberate: the function does not join the docs of the steps, since the docs of the more precise step are the
     * whole answer.
     *
     * Deliberate: no step reads the docs of a container's element type, which describe an element and not the
     * container. For example, `deps: [Dependency]` does not take the docs of `Dependency`. The resolved type of a list
     * or a map has no name to look up. A container-typed property still reaches step 3 when its type is written as an
     * alias.
     */
    fun docsForPropertyItem(
        decl: PropertyDecl?,
        resolvedType: ResolvedType?,
        index: SchemaIndex,
    ): List<DocComment> =
        decl?.docs?.takeIf { it.isNotEmpty() }
            ?: docsForResolvedTypeName(resolvedType, index).takeIf { it.isNotEmpty() }
            ?: docsForSurfaceTypeRef(decl?.type, index)

    fun docsForPropertyItem(
        propName: String,
        resolvedType: ResolvedType,
        ownerDecl: TopLevelDecl?,
        scope: ExtensibleScope?,
        index: SchemaIndex,
    ): List<DocComment> =
        docsForPropertyItem(propertyDeclFor(propName, ownerDecl, scope, index), resolvedType, index)

    /** Step 2 of [docsForPropertyItem]. */
    private fun docsForResolvedTypeName(type: ResolvedType?, index: SchemaIndex): List<DocComment> = when (type) {
        is ResolvedRecord -> docsForQName(index, type.qname)
        is ResolvedUnion -> docsForQName(index, type.aliasName)
        is ResolvedRefinement -> docsForQName(index, type.aliasName)
        else -> emptyList()
    }

    /** Step 3 of [docsForPropertyItem]. */
    private fun docsForSurfaceTypeRef(type: TypeExpr?, index: SchemaIndex): List<DocComment> {
        val parts = (type as? TypeRef)?.name?.parts?.map { it.name } ?: return emptyList()
        val indexed =
            if (parts.size > 1) index.findAnyByQName(QName(parts)) else index.findAnyBySimpleName(parts.single())
        return indexed?.decl?.docs.orEmpty()
    }
    // endregion

    // region Locations
    fun locationOfDecl(indexed: IndexedDecl<*>): Location =
        Location(indexed.uri, indexed.decl.name.rangeIn(indexed.sourceMap))

    /**
     * The location of the name of [propName]'s declaration in [scope], in [scope]'s body or else in the trait that
     * supplies it ([contributingTrait]). Null when neither declares it, or when the index has no parse of the
     * declaration that declares it.
     */
    fun locationOfProperty(scope: ExtensibleScope, propName: String, index: SchemaIndex): Location? {
        val declaring = declaringDecl(propName, scope, index) ?: return null
        val propDecl = ownPropertyDecl(declaring.decl, propName) ?: return null
        return Location(declaring.uri, propDecl.name.rangeIn(declaring.sourceMap))
    }
    // endregion

    // region Hovers
    /**
     * The Markdown of the hover of the property [propName] of [scope]. A null [scope] leaves the owner out of the
     * property's qname in the title, for a caller that could not resolve the owner. [valueTail] holds, for example, the
     * value of the property and its provenance.
     */
    fun formatPropertyHover(
        scope: ExtensibleScope?,
        propName: String,
        propType: ResolvedType,
        index: SchemaIndex,
        valueTail: String? = null,
        links: DocLinks? = null,
    ): String {
        val optional = scope?.declaredProperties?.firstOrNull { it.name == propName }?.optional == true
        val typeStr = renderTypeName(propType) + if (optional) "?" else ""
        val qualifier = scope?.qname?.let { "$it." } ?: ""
        val origin = traitAttribution(scope?.let { contributingTraitName(propName, it) })
        val tail = valueTail?.let { " $it" } ?: ""
        val ownerDecl = scope?.let { index.findScope(it) }?.decl
        return formatHover(
            "**$qualifier$propName**: `$typeStr`$origin$tail",
            docsForProperty(propName, ownerDecl, scope, index),
            links,
        )
    }

    /**
     * The hover of [formatPropertyHover], with the type as written, for the declaration [prop] of a property. It is for
     * a position with no resolved scope, such as a property of a `.xdls` document or a `[Decl.prop]` doc reference.
     * [declaringTrait] names the trait that supplies the property, as in [formatPropertyHover].
     */
    fun formatPropertyDeclHover(
        ownerQName: QName,
        prop: PropertyDecl,
        declaringTrait: QName? = null,
        links: DocLinks? = null,
    ): String = formatHover(
        "**$ownerQName.${prop.name.name}**: `${renderPropertyType(prop)}`" + traitAttribution(declaringTrait?.last),
        prop.docs,
        links,
    )

    private fun traitAttribution(traitName: String?): String = traitName?.let { " *(from $it)*" } ?: ""

    /**
     * The hover of the union branch [branch]. It is the hover of a `[U.Branch]` doc reference and that of the branch in
     * its alias declaration ([SchemaNamedElement.UnionBranch]), so that the two read alike. [unionQName] is the union
     * that the title names.
     */
    fun formatBranchHover(branch: UnionBranch, unionQName: QName, links: DocLinks? = null): String =
        formatHover("**${renderTypeExpr(branch.type)}** (branch of $unionQName)", branch.docs, links)

    /**
     * The hover of the indexed declaration [indexed]: its qname and its kind ([kindDisplay]), then its docs. An
     * extension has the hover of [formatExtensionHover], whose `applies to` line [registry] gives.
     *
     * Deliberate: [registry] has no default value, so that a call site cannot leave it out by mistake. A call site that
     * has no registry passes null.
     */
    fun formatScopeHover(indexed: IndexedDecl<*>, registry: SchemaRegistry?, links: DocLinks? = null): String =
        formatDeclHover(indexed.qname, indexed.decl, registry, links)

    /**
     * The hover of [formatScopeHover] for the declaration [decl] of qname [qname], which the caller holds as an AST.
     * It can be the parse of the current text of a `.xdls` document, which the index may not hold yet.
     */
    fun formatDeclHover(qname: QName, decl: TopLevelDecl, registry: SchemaRegistry?, links: DocLinks? = null): String =
        when (decl) {
            is ExtensionDecl -> formatExtensionHover(qname, decl, registry, links)
            else -> formatHover(declTitle(qname, decl), decl.docs, links)
        }

    private fun declTitle(qname: QName, decl: TopLevelDecl): String = "**$qname** (${kindDisplay(decl)})"

    /**
     * The hover of the extension [decl]: its title, then two bullet lines, then its docs. The hover is where the
     * language server shows the targets of an extension (`docs/specs/extension-targets.md` §6). The two lines:
     *
     * - `- for …` is the `for` clause as written, each name spelled as the author spelled it, joined by ` & `.
     *   [ExtensionDecl.targetTraits] holds every name of the clause, the named bodies included.
     * - `- applies to: …` lists, sorted, the scopes of [ResolvedExtension.targetScopes] for which
     *   [SchemaRegistry.extensionsFor] lists the extension. Each is named as it is written in a configuration
     *   ([appliesToLabels]). With no scope, it reads `applies to: nothing`, so that the line of an
     *   extension that applies to no body is there and says so.
     *
     * It leaves out the `applies to` line when [registry] is null or has no extension [qname]. An example is a
     * declaration in a text that the registry has not built yet.
     *
     * Deliberate: the function builds the line from [SchemaRegistry.extensionsFor], the view by which the evaluator
     * applies an extension (`docs/specs/extension-targets.md` §3.1), and not only from
     * [ResolvedExtension.targetScopes]. The cases where the two differ:
     *
     * - `for T & X`, where the named body `T` does not carry the trait `X` (§2.3);
     * - `for X & Y`, of traits only, at a scope that carries only one of the two (§2.3 and §3.2);
     * - a block name that two extensions declare in one scope (§3.4).
     *
     * A closed carrier is in neither (§3.1 and §3.3).
     *
     * Deliberate: the two lines are bullets and not plain lines, since Markdown joins adjacent lines into one
     * paragraph. [withDefaultsSection] writes the lines of its section as bullets too.
     */
    fun formatExtensionHover(
        qname: QName,
        decl: ExtensionDecl,
        registry: SchemaRegistry?,
        links: DocLinks? = null,
    ): String {
        val forLine = decl.targetTraits.joinToString(" & ", prefix = "- for ") { "`${it.surfaceString()}`" }
        val appliesTo = registry?.resolveExtensionByQName(qname)?.let { ext ->
            "- applies to: " + appliesToLabels(ext, registry).ifEmpty { listOf("nothing") }.joinToString(", ")
        }
        val title = declTitle(qname, decl) + "\n\n" + listOfNotNull(forLine, appliesTo).joinToString("\n")
        return formatHover(title, decl.docs, links)
    }

    /**
     * The labels of the `applies to` line of [ext], sorted, each in a code span ([formatExtensionHover]).
     *
     * Scopes that can share a label:
     *
     * - two records of one simple name in two packages;
     * - roots and extensions that share a block name;
     * - a root or an extension whose block name is the simple name of a record.
     *
     * It qualifies a label that occurs more than once, at each occurrence, as `` `label` (<kind> <qname>) ``. A qname
     * is unique in a registry. A label that occurs once stays bare. The rule is that of [xdl.eval.renderScopeLabel]
     * (`docs/specs/root-block-names.md` §7), with a qualified form of this function's own.
     *
     * Deliberate: the function does not merge the scopes of one label, since the merged entry would hide a scope that
     * the extension applies to.
     */
    private fun appliesToLabels(ext: ResolvedExtension, registry: SchemaRegistry): List<String> {
        val scopes = ext.targetScopes.filter { scope -> registry.extensionsFor(scope).any { it === ext } }
        val occurrences = scopes.groupingBy { configurationName(it) }.eachCount()
        return scopes
            .map { scope ->
                val label = configurationName(scope)
                if (occurrences[label] == 1) "`$label`"
                else "`$label` (${kindOf(scope).display} ${scope.qname})"
            }
            .sorted()
    }

    /**
     * The name with which [scope] is written in a configuration: a block name, or the simple name of a record's typed
     * head.
     */
    private fun configurationName(scope: ExtensibleScope): String = when (scope) {
        is ResolvedRoot -> scope.blockName
        is ResolvedExtension -> scope.blockName
        is ResolvedRecord -> scope.qname.last
    }
    // endregion
}
