package xdl.eval

import xdl.annotations.StableContract
import xdl.schema.ast.DocComment
import xdl.schema.ast.ExtensionDecl
import xdl.schema.ast.PropertyDecl
import xdl.schema.ast.RecordDecl
import xdl.schema.ast.SchemaFile
import xdl.schema.ast.RootDecl
import xdl.schema.ast.TopLevelDecl
import xdl.schema.ast.TraitDecl
import xdl.schema.ast.TypeAliasDecl
import xdl.schema.ast.UnionType
import xdl.schema.ast.importParts
import xdl.schema.ast.packageParts
import xdl.text.DocKindPrefix
import xdl.text.DocReferenceScanner
import xdl.text.DocReferenceSite
import xdl.text.DocSegment
import xdl.text.DocTextMap
import xdl.text.SourceMap

// region Resolution model
/** The kind of the declaration that a doc reference names. */
@StableContract
enum class DocDeclKind {
    Root,
    Record,
    Extension,
    Trait,
    Union,
    Refinement,

    /**
     * An alias that declares neither a union nor a refinement, such as `type X = Int` or `type Deps = [String: Dep]`.
     * It resolves in a schema, and is the type it aliases, with no type of its own.
     */
    TransparentAlias,
}

/** What a resolved doc reference names. */
@StableContract
sealed interface DocTarget {

    @StableContract
    data class Decl(val qname: QName, val kind: DocDeclKind) : DocTarget

    /** A property of a declaration, which its body declares or a trait it carries supplies. */
    @StableContract
    data class Property(
        val ownerQName: QName,
        val ownerKind: DocDeclKind,
        val name: String,
        /** The trait that supplies the property, or null for a property of the body. */
        val declaringTrait: QName?,
        /**
         * The type of the property, for a caller whose rendering depends on it, such as one that links no quotation
         * slot.
         *
         * Deliberate: looking it up again would walk the merged property list a second time.
         */
        val type: ResolvedType,
    ) : DocTarget

    /**
     * A branch of a union alias, at [index] in its resolved branch list. That list is the declared one only when the
     * union composes no other union (`docs/specs/union-branches.md` §1). A reference addresses a branch by the simple
     * name of its type, or by its shape, `[U.[]]` or `[U.[:]]`, when it has none. Either is a unique address (§2).
     */
    @StableContract
    data class Branch(val unionQName: QName, val index: Int, val branchType: ResolvedType) : DocTarget
}

/** The outcome of resolving one reference site (`docs/specs/xdls-doc-references.md` §3). */
@StableContract
sealed interface DocResolution {

    @StableContract
    data class Resolved(val target: DocTarget) : DocResolution

    /**
     * A reference that did not resolve, with the sentence its author reads, [message], and its W-class [code]. The two
     * failures share this interface, so that a caller reports either with no `when` over them.
     */
    sealed interface Problem : DocResolution {
        val message: String
        val code: String
    }

    data class Ambiguous(val candidates: List<QName>, override val message: String) : Problem {
        override val code: String get() = DiagnosticCodes.W_DOC_AMBIGUOUS_REFERENCE
    }

    /**
     * A name that matches nothing, or an illegal form, such as two member segments or a shape its owner has no branch
     * of (`docs/specs/xdls-doc-references.md` §3).
     */
    data class Unresolved(override val message: String, val suggestions: List<String>) : Problem {
        override val code: String get() = DiagnosticCodes.W_DOC_UNRESOLVED_REFERENCE
    }
}

/**
 * The scope a doc reference resolves in: the package and the imports of the referencing document, and the declaration
 * the doc is in. A bare member name resolves against that declaration. The caller builds the scope from the
 * [SchemaFile], with [of]. `docs/specs/xdls-doc-references.md` §4 says why the registry keeps no such scope, and why
 * the scope holds neither the kind of the declaration nor an enclosing property.
 */
@StableContract
data class DocScope(
    val packageParts: List<String>,
    val imports: List<List<String>>,
    val enclosingDecl: QName? = null,
) {
    companion object {
        fun of(file: SchemaFile, enclosingDecl: QName? = null): DocScope =
            DocScope(file.packageParts, file.importParts, enclosingDecl)
    }
}

/** One reference site with its resolution, located in its source document and not in the doc text. */
data class ResolvedDocReference @StableContract constructor(
    val site: DocReferenceSite,
    val resolution: DocResolution,
    val documentName: String,
    /** The start of the form in the source document. */
    val loc: Int,
    /** The exclusive end of the form in the source document. */
    val endLoc: Int,
    /**
     * [DocReferenceSite.segments] with their ranges in the source document, for a caller that highlights or renames one
     * segment.
     *
     * Empty, rather than ranges at wrong offsets, when the source span of a segment is not as long as its text. A
     * `Name` holds no whitespace (`docs/specs/xdls-doc-references.md` §2), so the span of a segment that maps right is
     * as long as its text. No segment spans a line of the run.
     */
    val segments: List<DocSegment>,
)
// endregion

/**
 * The resolver of the references in the `///` comments of a schema, over a built [SchemaRegistry]
 * (`docs/specs/xdls-doc-references.md`). A caller builds one on demand, and the resolver holds no cache.
 * Neither the registry build nor an evaluation calls it (§4), and a wrong reference is a warning that fails no build
 * (§3). A name resolves by the rules of §2 and §3, whose order the `resolve` functions below follow.
 *
 * With [suggest] false, an unresolved reference has no did-you-mean, for a caller that reads only which references
 * resolve. It scores the suggestions against every name in scope, once for each unresolved reference.
 */
class XdlsDocResolver @StableContract constructor(private val registry: SchemaRegistry, private val suggest: Boolean = true) {

    // region One site
    @StableContract
    fun resolve(site: DocReferenceSite, scope: DocScope): DocResolution = resolve(site, scope, ScopeNames(scope))

    private fun resolve(site: DocReferenceSite, scope: DocScope, names: ScopeNames): DocResolution {
        // The lookups slice the path several times, and read only the text of its segments.
        val parts = site.segments.map { it.text }
        val prefix = site.kindPrefix
        if (prefix != null) return resolvePrefixed(site, parts, prefix, scope, names)
        return if (parts.size == 1) resolveBare(site, parts, scope, names)
        else resolveDotted(site, parts, scope, names)
    }

    /** The resolution of a bare `[Name]` (`docs/specs/xdls-doc-references.md` §3). */
    private fun resolveBare(
        site: DocReferenceSite,
        parts: List<String>,
        scope: DocScope,
        names: ScopeNames,
    ): DocResolution {
        memberIn(scope.enclosingDecl, parts[0]).resolution(site)?.let { return it }
        return lookupDeclPath(parts, scope).resolution(site)
            ?: unresolved(site) { names.declNames + memberNames(scope.enclosingDecl) }
    }

    /**
     * The resolution of a dotted name, such as `[Decl.prop]` or `[pkg.sub.Decl]` (`docs/specs/xdls-doc-references.md`
     * §2).
     */
    private fun resolveDotted(
        site: DocReferenceSite,
        segments: List<String>,
        scope: DocScope,
        names: ScopeNames,
    ): DocResolution {
        lookupDeclPath(segments, scope).resolution(site)?.let { return it }
        val member = segments.last()
        when (val owner = lookupDeclPath(segments.dropLast(1), scope)) {
            is Lookup.Found -> return memberIn(owner.value, member).resolution(site)
                ?: unresolved(site, member) { memberNames(owner.value.qname) }
            else -> owner.resolution(site)?.let { return it }
        }
        // When a shorter prefix names a declaration, the name has more than one member segment, as in
        // `[Decl.prop.sub]`, and the message says so (`docs/specs/xdls-doc-references.md` §3).
        for (length in segments.size - 2 downTo 1) {
            if (lookupDeclPath(segments.take(length), scope) is Lookup.Found) {
                return DocResolution.Unresolved(
                    "unresolved doc reference '${site.name}'; a doc reference names at most one " +
                        "member after the declaration — name the property's type instead",
                    emptyList(),
                )
            }
        }
        return unresolved(site) { names.declNames }
    }

    /**
     * The resolution of `[root:Name]` or `[extension:Name]`: a declared name of that kind first, then a block name,
     * which only a prefixed name reaches (`docs/specs/xdls-doc-references.md` §3).
     */
    private fun resolvePrefixed(
        site: DocReferenceSite,
        parts: List<String>,
        prefix: DocKindPrefix,
        scope: DocScope,
        names: ScopeNames,
    ): DocResolution {
        val kind = when (prefix) {
            DocKindPrefix.Root -> DocDeclKind.Root
            DocKindPrefix.Extension -> DocDeclKind.Extension
        }
        lookupDeclPath(parts, scope) { it.kind == kind }.resolution(site)?.let { return it }
        // A block name is a single identifier.
        if (parts.size == 1) {
            val blockName = parts[0]
            // Several extensions or roots can share a block name (`docs/specs/xdls-doc-references.md` §3). The message
            // names each declarer, whose declared name resolves.
            val declarers = when (kind) {
                DocDeclKind.Root -> registry.rootsWithBlockName(blockName).map { it.qname }
                else -> registry.findExtensionsByBlockName(blockName).map { it.qname }
            }
            if (declarers.size == 1) return DocResolution.Resolved(DocTarget.Decl(declarers[0], kind))
            if (declarers.size > 1) {
                val qnames = declarers.sortedBy { it.toString() }
                return DocResolution.Ambiguous(
                    qnames,
                    "ambiguous doc reference '${site.name}'; the block name is declared by " +
                        qnames.joinToString(", ") { "'$it'" },
                )
            }
        }
        return unresolved(site, site.path) { prefixedCandidates(kind, scope).map { it.first } }
    }
    // endregion

    // region Whole document
    /**
     * Every reference of the `///` runs of [file] ([docPositions]), with its resolution and its ranges in the source
     * text of [sourceMap]. It maps the offsets of a run through [DocTextMap], since the text of a run is not a
     * substring of the source.
     */
    fun resolveDocument(
        documentName: String,
        file: SchemaFile,
        sourceMap: SourceMap,
    ): List<ResolvedDocReference> {
        val out = ArrayList<ResolvedDocReference>()
        // One did-you-mean pool, which every run of the file shares; see `ScopeNames`.
        val names = ScopeNames(DocScope.of(file))
        for ((doc, scope) in docPositions(file)) {
            resolveRun(documentName, sourceMap.text, doc, scope, names, out)
        }
        return out
    }

    /**
     * The references of the `///` run that holds [cursor], with their resolutions as [resolveDocument] gives them. It
     * serves a request about one position, which reads at most one reference, and resolves no other run.
     */
    fun resolveAt(
        documentName: String,
        file: SchemaFile,
        sourceMap: SourceMap,
        cursor: Int,
    ): List<ResolvedDocReference> {
        val (doc, scope) = docPositions(file)
            .firstOrNull { (doc, _) -> cursor >= doc.loc && cursor <= doc.endLoc }
            ?: return emptyList()
        val out = ArrayList<ResolvedDocReference>()
        resolveRun(documentName, sourceMap.text, doc, scope, ScopeNames(scope), out)
        return out
    }

    /** Adds to [out] the references of the run [doc], resolved in [scope], with their ranges in [source]. */
    private fun resolveRun(
        documentName: String,
        source: String,
        doc: DocComment,
        scope: DocScope,
        names: ScopeNames,
        out: MutableList<ResolvedDocReference>,
    ) {
        val sites = DocReferenceScanner.scan(doc.text)
        if (sites.isEmpty()) return
        val map = DocTextMap.of(source, doc.loc)
        for (site in sites) {
            out += ResolvedDocReference(
                site = site,
                resolution = resolve(site, scope, names),
                documentName = documentName,
                loc = map.sourceOffset(site.start),
                endLoc = map.sourceOffset(site.end),
                segments = sourceSegments(site, map),
            )
        }
    }

    /**
     * The warnings of the references of [file], one for each unresolved or ambiguous site, at the range of its form
     * (`docs/specs/xdls-doc-references.md` §3). A caller that also reads the references calls [resolveDocument] and
     * [warnings].
     */
    @StableContract
    fun warningsFor(documentName: String, file: SchemaFile, sourceMap: SourceMap): List<RegistryWarning> =
        warnings(resolveDocument(documentName, file, sourceMap))

    @StableContract
    fun warnings(references: List<ResolvedDocReference>): List<RegistryWarning> =
        references.mapNotNull { ref ->
            (ref.resolution as? DocResolution.Problem)?.let {
                RegistryWarning(
                    loc = ref.loc,
                    endLoc = ref.endLoc,
                    documentName = ref.documentName,
                    message = it.message,
                    code = it.code,
                )
            }
        }
    // endregion

    // region Declarations
    /**
     * The outcome of a lookup of a name among the declarations, or among the members of one. After [None], the caller
     * reads the name another way. The message of an ambiguity names the packages of the candidates, which [ambiguous]
     * derives where it writes the sentence.
     */
    private sealed interface Lookup<out T : DocTarget> {
        data class Found<out T : DocTarget>(val value: T) : Lookup<T>
        data class Ambiguous(val candidates: List<QName>) : Lookup<Nothing>
        data object None : Lookup<Nothing>
    }

    private fun Lookup<DocTarget>.resolution(site: DocReferenceSite): DocResolution? = when (this) {
        is Lookup.Found -> DocResolution.Resolved(value)
        is Lookup.Ambiguous -> ambiguous(site, candidates)
        Lookup.None -> null
    }

    /**
     * The declaration that [parts] names in [scope] and that [accept] admits (`docs/specs/xdls-doc-references.md` §3).
     * A repeated import, which the registry build warns about, is redundant and not an ambiguity.
     */
    private fun lookupDeclPath(
        parts: List<String>,
        scope: DocScope,
        accept: (DocTarget.Decl) -> Boolean = { true },
    ): Lookup<DocTarget.Decl> {
        if (parts.isEmpty()) return Lookup.None
        if (parts.size > 1) {
            val decl = declAt(QName(parts))?.takeIf(accept) ?: return Lookup.None
            return Lookup.Found(decl)
        }
        val name = parts[0]
        declAt(QName(scope.packageParts + name))?.takeIf(accept)?.let { return Lookup.Found(it) }
        val viaImports = scope.imports
            .mapNotNull { pkg -> declAt(QName(pkg + name))?.takeIf(accept) }
            .distinct()
        return when (viaImports.size) {
            0 -> Lookup.None
            1 -> Lookup.Found(viaImports[0])
            else -> Lookup.Ambiguous(viaImports.map { it.qname })
        }
    }

    /**
     * The declaration at [qname], of any kind. The declared names of a registry are one namespace, in which a duplicate
     * across kinds is an error (`docs/specs/xdls-doc-references.md` §3). At most one of these lookups finds a
     * declaration.
     */
    private fun declAt(qname: QName): DocTarget.Decl? {
        registry.resolveRootByQName(qname)?.let { return DocTarget.Decl(qname, DocDeclKind.Root) }
        registry.resolveRecord(qname)?.let { return DocTarget.Decl(qname, DocDeclKind.Record) }
        registry.resolveExtensionByQName(qname)?.let { return DocTarget.Decl(qname, DocDeclKind.Extension) }
        registry.resolveTrait(qname)?.let { return DocTarget.Decl(qname, DocDeclKind.Trait) }
        registry.typeAliases()[qname]?.let { return DocTarget.Decl(qname, aliasKind(it, qname)) }
        return null
    }

    /**
     * The kind of the alias [qname], from its resolved [type].
     *
     * TODO: Read an alias of a union or refinement alias, such as `type AP = Port` or `type AU = U`, as a
     * [DocDeclKind.TransparentAlias] (`docs/specs/xdls-doc-references.md` §3 and §5). Today
     * [SchemaRegistry.typeAliases] holds, for each alias of a union or a refinement, the carrier with that alias's
     * name, an alias of an alias included. Such an alias reads as a [DocDeclKind.Refinement] or a
     * [DocDeclKind.Union], though it declares neither. The carrier has the same form for the two kinds of alias, so the
     * fix reads the right-hand side that the alias declares.
     */
    private fun aliasKind(type: ResolvedType, qname: QName): DocDeclKind = when {
        type is ResolvedUnion && type.aliasName == qname -> DocDeclKind.Union
        type is ResolvedRefinement && type.aliasName == qname -> DocDeclKind.Refinement
        else -> DocDeclKind.TransparentAlias
    }
    // endregion

    // region Members
    private fun memberIn(owner: QName?, name: String): Lookup<DocTarget> {
        val decl = owner?.let { declAt(it) } ?: return Lookup.None
        return memberIn(decl, name)
    }

    private fun memberIn(owner: DocTarget.Decl, name: String): Lookup<DocTarget> {
        if (owner.kind == DocDeclKind.Union) return branchIn(owner.qname, name)
        val properties = propertiesOf(owner) ?: return Lookup.None
        val property = properties.firstOrNull { it.name == name } ?: return Lookup.None
        return Lookup.Found(
            DocTarget.Property(
                ownerQName = owner.qname,
                ownerKind = owner.kind,
                name = property.name,
                declaringTrait = declaringTraitOf(owner, property),
                type = property.type,
            )
        )
    }

    /**
     * The branch of [union] that [name] addresses, by simple name or by shape ([branchName]); see [DocTarget.Branch].
     * One lookup serves both, since no declared name has the spelling of a shape.
     *
     * Two hits are unreachable in a built registry, whose unions give each branch a distinct label
     * (`docs/specs/union-branches.md` §2). The arm reports them as ambiguous rather than take one.
     */
    private fun branchIn(union: QName, name: String): Lookup<DocTarget> {
        val branches = (registry.typeAliases()[union] as? ResolvedUnion)?.branches ?: return Lookup.None
        val hits = branches.withIndex().filter { (_, type) -> branchName(type) == name }
        return when (hits.size) {
            0 -> Lookup.None
            1 -> Lookup.Found(DocTarget.Branch(union, hits[0].index, hits[0].value))
            else -> Lookup.Ambiguous(hits.mapNotNull { (_, type) -> branchQName(type) })
        }
    }

    /** The properties of [owner] as the registry merged them, those of its traits included, or null for an alias. */
    private fun propertiesOf(owner: DocTarget.Decl): List<ResolvedProperty>? = when (owner.kind) {
        DocDeclKind.Root -> registry.resolveRootByQName(owner.qname)?.rootProperties
        DocDeclKind.Record -> registry.resolveRecord(owner.qname)?.properties
        DocDeclKind.Extension -> registry.resolveExtensionByQName(owner.qname)?.rootProperties
        DocDeclKind.Trait -> registry.resolveTrait(owner.qname)?.properties
        else -> null
    }

    /**
     * The trait that supplied [property] to [owner], or null when [owner] declares it. The test is by identity, since a
     * carrier holds the trait's own instances (`mergeOwnAndTraitProperties` in `RegistryBuilder.kt`).
     */
    private fun declaringTraitOf(owner: DocTarget.Decl, property: ResolvedProperty): QName? {
        val traits = when (owner.kind) {
            DocDeclKind.Root -> registry.resolveRootByQName(owner.qname)?.traits
            DocDeclKind.Record -> registry.resolveRecord(owner.qname)?.traits
            DocDeclKind.Extension -> registry.resolveExtensionByQName(owner.qname)?.traits
            else -> null
        } ?: return null
        return traits.firstOrNull { trait -> trait.properties.any { it === property } }?.qname
    }
    // endregion

    // region Messages
    private fun ambiguous(site: DocReferenceSite, candidates: List<QName>): DocResolution =
        DocResolution.Ambiguous(
            candidates,
            // The sentence of an ambiguous type reference in a schema (`docs/specs/xdls-doc-references.md` §3).
            "ambiguous doc reference '${site.name}'; defined in " +
                candidates.map { it.parts.dropLast(1).joinToString(".") }
                    .distinct().sorted().joinToString(", ") { "'$it'" },
        )

    private fun unresolved(
        site: DocReferenceSite,
        unknown: String = site.name,
        candidates: () -> List<String>,
    ): DocResolution {
        val suggestions = if (suggest) DidYouMean.suggestNames(unknown, candidates().distinct()) else emptyList()
        return DocResolution.Unresolved(
            "unresolved doc reference '${site.name}'" + (DidYouMean.formatSuffix(suggestions) ?: ""),
            suggestions,
        )
    }
    // endregion

    /** The segments of [site] with their ranges in the source; see [ResolvedDocReference.segments]. */
    private fun sourceSegments(site: DocReferenceSite, map: DocTextMap): List<DocSegment> {
        val out = ArrayList<DocSegment>(site.segments.size)
        for (segment in site.segments) {
            val loc = map.sourceOffset(segment.start)
            val endLoc = map.sourceOffset(segment.end)
            if (endLoc - loc != segment.text.length) return emptyList()
            out += DocSegment(segment.index, segment.text, loc, endLoc)
        }
        return out
    }

    // region Candidate pools
    // These are the candidates of a name at a reference position. `docs/specs/xdls-doc-references.md` §4 and §5
    // limit them to what could resolve there.

    /**
     * Every declaration a bare `[Name]` resolves to in [scope] when no member of the enclosing declaration has its
     * name. It leaves out a simple name that two imports declare, since it would resolve as ambiguous.
     */
    fun declsInScope(scope: DocScope): List<DocTarget.Decl> =
        ScopeNames(scope).declNames.distinct().mapNotNull { declFor(listOf(it), scope) }

    fun declFor(path: List<String>, scope: DocScope): DocTarget.Decl? =
        (lookupDeclPath(path, scope) as? Lookup.Found)?.value

    /**
     * What `[Owner.member]` can address on [owner]: its properties, those its traits supply included, or a union's
     * branches.
     */
    fun membersOf(owner: QName): List<DocTarget> {
        val decl = declAt(owner) ?: return emptyList()
        if (decl.kind == DocDeclKind.Union) {
            val branches = (registry.typeAliases()[owner] as? ResolvedUnion)?.branches ?: return emptyList()
            return branches.withIndex().mapNotNull { (i, type) ->
                if (branchName(type) == null) null else DocTarget.Branch(owner, i, type)
            }
        }
        return propertiesOf(decl).orEmpty().map {
            DocTarget.Property(owner, decl.kind, it.name, declaringTraitOf(decl, it), it.type)
        }
    }

    /**
     * The names that can follow `[root:` or `[extension:`, each with the declaration it reaches
     * (`docs/specs/xdls-doc-references.md` §3 and §5). A name that is the declaration's simple name is its declared
     * name, and any other name its block name, as §3 reads them. It offers a block name that two roots share for
     * neither.
     *
     * TODO: Offer only the names that resolve (§5). Today it pairs a block name that two extensions share with each
     * extension that declares it. It also pairs a declared name of [kind] that two imports declare and the package of
     * [scope] does not, with each declaration. Each such name then resolves as ambiguous, and the did-you-mean of an
     * unresolved reference after the prefix offers it too.
     */
    fun prefixedCandidates(kind: DocDeclKind, scope: DocScope): List<Pair<String, DocTarget.Decl>> {
        val declared: List<Pair<QName, String>> = when (kind) {
            DocDeclKind.Root -> registry.allRoots().map { it.qname to it.blockName }
            else -> registry.allExtensions().map { it.qname to it.blockName }
        }
        val packages = scopePackages(scope)
        val out = ArrayList<Pair<String, DocTarget.Decl>>(declared.size * 2)
        for ((qname, _) in declared) {
            if (qname.parts.dropLast(1) in packages) out += qname.last to DocTarget.Decl(qname, kind)
        }
        for ((qname, blockName) in declared) {
            if (kind == DocDeclKind.Root && registry.resolveRoot(blockName)?.qname != qname) continue
            out += blockName to DocTarget.Decl(qname, kind)
        }
        return out
    }
    // endregion

    // region Did-you-mean pools
    /**
     * The did-you-mean pool of one document, which its first use builds. It depends only on the package and the imports
     * of the scope, not on the enclosing declaration. [resolveDocument] builds one, which every run of the file shares.
     * A file whose references all resolve then never enumerates the registry, and a file with several failures
     * enumerates it once. A failed prefixed reference is the exception, whose pool [prefixedCandidates] builds for each
     * site.
     */
    private inner class ScopeNames(scope: DocScope) {
        private val packages: Set<List<String>> = scopePackages(scope)

        val declNames: List<String> by lazy {
            val out = ArrayList<String>(registry.allRecords().size + registry.allTraits().size + 8)
            fun take(qname: QName) {
                if (qname.parts.dropLast(1) in packages) out += qname.last
            }
            registry.allRoots().forEach { take(it.qname) }
            registry.allRecords().forEach { take(it.qname) }
            registry.allExtensions().forEach { take(it.qname) }
            registry.allTraits().forEach { take(it.qname) }
            registry.typeAliases().keys.forEach { take(it) }
            out
        }
    }

    /** The packages a simple name reaches from [scope] (`docs/specs/xdls-doc-references.md` §3). */
    private fun scopePackages(scope: DocScope): Set<List<String>> =
        HashSet<List<String>>(scope.imports.size + 1).apply {
            add(scope.packageParts)
            addAll(scope.imports)
        }

    /** The names of the members of [owner], for the did-you-mean of a member reference. */
    private fun memberNames(owner: QName?): List<String> {
        val decl = owner?.let { declAt(it) } ?: return emptyList()
        propertiesOf(decl)?.let { return it.map { p -> p.name } }
        if (decl.kind == DocDeclKind.Union) {
            return (registry.typeAliases()[decl.qname] as? ResolvedUnion)
                ?.branches
                ?.mapNotNull { branchName(it) }
                .orEmpty()
        }
        return emptyList()
    }
    // endregion

    companion object {
        /**
         * Every `///` run that the schema grammar attaches to an item, with the [DocScope] its references resolve in
         * (`docs/specs/xdls-doc-references.md` §3). It reads only the AST.
         *
         * It is public for other modules, which find the run at an offset in this list, with no second walk of the
         * grammar (§4).
         */
        fun docPositions(file: SchemaFile): List<Pair<DocComment, DocScope>> {
            val out = ArrayList<Pair<DocComment, DocScope>>()
            val pkg = file.packageParts
            for (decl in file.decls) {
                val scope = DocScope.of(file, QName(pkg + decl.name.name))
                for (doc in decl.docs) out += doc to scope
                for (property in decl.docProperties) for (doc in property.docs) out += doc to scope
                val type = (decl as? TypeAliasDecl)?.type
                if (type is UnionType) for (b in type.branches) for (doc in b.docs) out += doc to scope
            }
            return out
        }

        private val TopLevelDecl.docProperties: List<PropertyDecl>
            get() = when (this) {
                is RootDecl -> root.properties
                is ExtensionDecl -> root.properties
                is RecordDecl -> properties
                is TraitDecl -> properties
                is TypeAliasDecl -> emptyList()
            }

        /**
         * The label of a union branch of [type] (`docs/specs/union-branches.md` §2), or null for a type that no
         * reference can spell.
         */
        @StableContract
        fun branchName(type: ResolvedType): String? = when (type) {
            is ResolvedRecord -> type.qname.last
            is ResolvedRefinement -> type.aliasName.last
            is ResolvedPrimitive -> type.kind.name
            is ResolvedList -> DocReferenceScanner.LIST_SHAPE
            is ResolvedMap -> DocReferenceScanner.MAP_SHAPE
            else -> null
        }

        fun branchQName(type: ResolvedType): QName? = when (type) {
            is ResolvedRecord -> type.qname
            is ResolvedRefinement -> type.aliasName
            else -> null
        }
    }
}
