package xdl.eval

import xdl.annotations.StableContract
import xdl.eval.internal.RegistryBuilder
import xdl.eval.internal.BlockNames
import xdl.eval.internal.formatLocation
import xdl.eval.internal.oxfordList
import xdl.eval.internal.sortedByDeclarationSite

/** The source text of a schema, the input of [SchemaRegistry.build]. */
@StableContract
data class NamedSchema(
    /** The name of the document in each diagnostic, and the key of its source map. */
    val documentName: String,
    val source: String,
)

/**
 * A schema parsed to its AST and its source map, the input of [SchemaRegistry.buildFromParsed], which does not parse it
 * again.
 */
data class ParsedNamedSchema @StableContract constructor(
    val documentName: String,
    val file: xdl.schema.ast.SchemaFile,
    val sourceMap: xdl.text.SourceMap,
) {
    companion object {
        /**
         * The parse of [schema]. A caller given null builds with [SchemaRegistry.build] instead, which reports the
         * syntax error as the error of the build. A caller may parse a set of schemas on several threads, since a
         * parse shares no state.
         */
        @StableContract
        fun parse(schema: NamedSchema): ParsedNamedSchema? =
            when (val result = xdl.schema.Parser.parse(schema.documentName, schema.source)) {
                is xdl.schema.ParseResult.Valid -> ParsedNamedSchema(schema.documentName, result.file, result.sourceMap)
                is xdl.schema.ParseResult.Invalid -> null
            }
    }
}

/**
 * A warning located in a document, a W-class diagnostic (`docs/specs/defaults-as-typed-data.md` §0). It is about a set
 * of schemas, or about the defaults composed over them, and not about one evaluation, whose warnings are
 * [EvalWarning]s.
 */
@StableContract
data class RegistryWarning(
    val loc: Int,
    val documentName: String,
    val message: String,
    /** The exclusive end of the range; see [EvalError.endLoc]. */
    val endLoc: Int = loc,
    /** The code of the warning ([DiagnosticCodes]). */
    val code: String? = null,
    /** The locations of the contributors the message names; see [EvalError.related]. */
    val related: List<RelatedLocation> = emptyList(),
)

/**
 * The symbol table of a set of schemas, each declaration resolved, which [build] and [buildFromParsed] return. The
 * evaluator reads it for each configuration, and other modules read it to resolve a name as the evaluator does.
 *
 * No member changes its state after the build, so that several evaluations read the registry at once with no
 * coordination (`docs/specs/schema-registry.md` §7.1).
 */
class SchemaRegistry internal constructor(
    /**
     * The roots of each block name, in declaration order. A block name that several roots declare keeps them all, and
     * each view on this table lists every declared root.
     */
    private val rootsByBlockName: Map<String, List<ResolvedRoot>>,
    private val recordsByQName: Map<QName, ResolvedRecord>,
    private val applicableExtensions: Map<ExtensibleScope, List<ResolvedExtension>>,
    private val extensionsByBlockName: Map<String, List<ResolvedExtension>>,
    private val collidingByScope: Map<ExtensibleScope, Map<String, List<ResolvedExtension>>>,
    private val warnings: List<RegistryWarning>,
    private val schemaSourceMaps: Map<String, xdl.text.SourceMap>,
    private val traitsByQName: Map<QName, ResolvedTrait>,
    private val scopesByTrait: Map<ResolvedTrait, List<ExtensibleScope>>,
    private val typeAliasesByQName: Map<QName, ResolvedType>,
) {
    /**
     * The acceptable keys of each extensible scope: its declared properties and the block names of the extensions
     * applicable to it (`docs/specs/extension-targets.md` §3.6). Structural inference reads them for each record
     * branch it tests ([recordBranchAcceptsKeys], [recordBranchScore]). The registry computes them at its construction,
     * so that no evaluation builds a set for a test.
     *
     * The evaluator's check of an unknown property does not read them. It finds an unknown property by exclusion, from
     * the matching of the declared properties and the applicable extensions that it does anyway.
     */
    private val acceptableKeysByScope: Map<ExtensibleScope, Set<String>> = run {
        val scopes: List<ExtensibleScope> =
            rootsByBlockName.values.flatten() + recordsByQName.values + extensionsByBlockName.values.flatten()
        scopes.associateWith { scope ->
            val declared = scope.declaredProperties
            val exts = applicableExtensions[scope].orEmpty()
            val keys = HashSet<String>(declared.size + 4)
            for (i in declared.indices) keys += declared[i].name
            for (i in exts.indices) keys += exts[i].blockName
            keys
        }
    }

    // region Self-referential records
    /**
     * The qnames of the self-referential records ([isSelfReferentialRecord]). The build constructs the registry after
     * it fills the properties of every record.
     */
    private val selfReferentialRecordQNames: Set<QName> = run {
        val adjacency = HashMap<QName, Set<QName>>(recordsByQName.size)
        for ((qname, record) in recordsByQName) {
            val refs = LinkedHashSet<QName>()
            for (prop in record.properties) collectRecordRefs(prop.type, refs)
            adjacency[qname] = refs
        }
        recordsByQName.keys.filterTo(HashSet()) { start ->
            val seen = HashSet<QName>()
            val stack = ArrayDeque(adjacency[start].orEmpty())
            var reachesSelf = false
            while (stack.isNotEmpty()) {
                val n = stack.removeLast()
                if (n == start) { reachesSelf = true; break }
                if (seen.add(n)) stack.addAll(adjacency[n].orEmpty())
            }
            reachesSelf
        }
    }

    private fun collectRecordRefs(type: ResolvedType, out: MutableSet<QName>) {
        when (type) {
            is ResolvedRecord -> out += type.qname
            is ResolvedList -> collectRecordRefs(type.element, out)
            is ResolvedMap -> { collectRecordRefs(type.key, out); collectRecordRefs(type.value, out) }
            is ResolvedUnion -> type.branches.forEach { collectRecordRefs(it, out) }
            is ResolvedRefinement, is ResolvedPrimitive, is ResolvedRoot, is ResolvedExtension, ResolvedDefaultRule -> {}
        }
    }

    /**
     * Whether [record] reaches itself through the types of its properties, directly, through other records, or through
     * a list, a map or a union. The evaluator materializes such a record only where it is written in the configuration,
     * and never from defaults (`docs/specs/composable-defaults-spec.md` §7.2).
     */
    fun isSelfReferentialRecord(record: ResolvedRecord): Boolean = record.qname in selfReferentialRecordQNames
    // endregion

    // region Root block names
    /**
     * The root that declares [blockName], or null when none does or when several do (`docs/specs/root-block-names.md`
     * §3). A null is not the test of whether [blockName] is a root block name; [rootsWithBlockName] is.
     */
    @StableContract
    fun resolveRoot(blockName: String): ResolvedRoot? = rootsByBlockName[blockName]?.singleOrNull()

    /** The roots that declare [blockName], in declaration order. */
    @StableContract
    fun rootsWithBlockName(blockName: String): List<ResolvedRoot> =
        rootsByBlockName[blockName] ?: emptyList()

    /**
     * The roots that a top-level head written as [parts] names, by its block name, bare or qualified
     * (`docs/specs/root-block-names.md` §2.1). The result is empty when nothing matches, and holds several roots when
     * the head does not separate them. Reads no preset.
     */
    fun rootsAtTopLevel(parts: List<String>): List<ResolvedRoot> {
        val declarers = rootsWithBlockName(parts[parts.size - 1])
        if (parts.size == 1) return declarers
        val pkg = parts.subList(0, parts.size - 1)
        return declarers.filter { it.qname.parts.size == parts.size && it.qname.parts.subList(0, pkg.size) == pkg }
    }

    /**
     * The only root that a top-level head written as [text] names, or null when it names none or several; see
     * [rootsAtTopLevel].
     */
    @StableContract
    fun rootAtTopLevel(text: String): ResolvedRoot? =
        if ('.' in text) rootsAtTopLevel(text.split('.')).singleOrNull() else resolveRoot(text)

    /**
     * The qualified block name of [root], `p.blockName`, written as a top-level head to reach [root] whatever other
     * roots share its block name. It is null when [root] has none, when it is in no package or when its package
     * declares its block name more than once.
     */
    fun qualifiedBlockNameOf(root: ResolvedRoot): String? =
        BlockNames.spellingOf(root, rootsWithBlockName(root.blockName))
    // endregion

    // region Quotation slots
    /**
     * The assignment of [body] to the `[default]`-typed property of its root. It finds the property by its declared
     * type and not by its name (`docs/specs/defaults-as-typed-data.md` §4.2), and reads [body] as a top-level body. It
     * is null when the head of [body] names no single root, when the root declares none, or when [body] does not assign
     * it.
     *
     * The registry build accepts a root that declares two such properties. The result is then the first of them that
     * [body] assigns (`docs/specs/defaults-as-typed-data.md` §4.2, where what a second slot should do is open).
     *
     * The modules that read the rules of a host, their extraction included, find them here, so that each reads the same
     * property. [host], when given, is the root that it reads [body] as, whatever is written in its head. A caller
     * passes it when the role of a document gives its host, also when another root shares the block name of that host.
     * The caller resolves [host], so that the registry names no declaration of any one schema.
     */
    @StableContract
    fun defaultRuleProperty(
        body: xdl.data.ast.NamedBlock,
        host: ResolvedRoot? = null,
    ): xdl.data.ast.PropertyAssignment? =
        ruleProperty(body, host) { it is ResolvedList && it.element == ResolvedDefaultRule }

    /**
     * The assignment of [body] to the `[String: default]`-typed property of its root, its map of presets
     * (`docs/specs/presets-spec.md` §9). It finds the property as [defaultRuleProperty] says, also for a root that
     * declares two such properties, and is null in the same cases. It reads [host] the same way.
     */
    @StableContract
    fun presetRuleProperty(
        body: xdl.data.ast.NamedBlock,
        host: ResolvedRoot? = null,
    ): xdl.data.ast.PropertyAssignment? =
        ruleProperty(body, host) { it is ResolvedMap && it.value == ResolvedDefaultRule }

    /**
     * The first assignment of [body] whose property the root declares with a type that satisfies [matches]. The two
     * quotation slots differ only in [matches].
     *
     * With no [host], it reads the head of [body] as the evaluator reads the block name of a top-level head
     * (`docs/specs/root-block-names.md` §6.1). A caller then finds the rules of a host document under every block name
     * that evaluates, and under no other head.
     */
    private inline fun ruleProperty(
        body: xdl.data.ast.NamedBlock,
        host: ResolvedRoot?,
        matches: (ResolvedType) -> Boolean,
    ): xdl.data.ast.PropertyAssignment? {
        val root = host ?: run {
            val head = body.soleName ?: return null
            if (head.isQualified) rootsAtTopLevel(head.parts.map { it.name }).singleOrNull()
            else resolveRoot(head.last.name)
        } ?: return null
        for (prop in body.properties) {
            val declared = root.rootProperties.firstOrNull { it.name == prop.name.name } ?: continue
            if (matches(declared.type)) return prop
        }
        return null
    }
    // endregion

    fun resolveRecord(qname: QName): ResolvedRecord? = recordsByQName[qname]

    // region Declared-qname lookups
    // A `///` reference and a qualified rule head are written as the declared qname that these lookups read.

    fun resolveRootByQName(qname: QName): ResolvedRoot? =
        rootsWithSimpleName(qname.last).firstOrNull { it.qname == qname }

    fun resolveExtensionByQName(qname: QName): ResolvedExtension? =
        extensionsWithSimpleName(qname.last).firstOrNull { it.qname == qname }

    fun resolveTrait(qname: QName): ResolvedTrait? = traitsByQName[qname]
    // endregion

    fun knownBlockNames(): List<String> = rootsByBlockName.keys.sorted()

    // region Catalog enumeration
    /** Every root, sorted by block name and then by qname, the declarers of a shared block name included. */
    @StableContract
    fun allRoots(): List<ResolvedRoot> =
        rootsByBlockName.values.flatten().sortedWith(compareBy({ it.blockName }, { it.qname.toString() }))
    @StableContract
    fun allExtensions(): List<ResolvedExtension> =
        extensionsByBlockName.values.flatten().distinct().sortedBy { it.qname.toString() }
    fun allTraits(): List<ResolvedTrait> = traitsByQName.values.sortedBy { it.qname.toString() }
    @StableContract
    fun allRecords(): List<ResolvedRecord> = recordsByQName.values.sortedBy { it.qname.toString() }

    /**
     * Every declared type alias, by qname, in its resolved form. A union or refinement alias, or an alias of one, such
     * as `type AP = Port`, maps to its [ResolvedUnion] or [ResolvedRefinement], whose alias name is this qname. Any
     * other alias is transparent, such as `type Name = Int` or `type Deps = [String: Dep]`. It maps to the type it
     * aliases, which carries no trace of the alias.
     *
     * The build resolves every declaration, whether a property names it or not. This map is the only place where a
     * caller can read an alias that no property names. Elsewhere, only the types of the properties that name an alias
     * hold it.
     */
    @StableContract
    fun typeAliases(): Map<QName, ResolvedType> = typeAliasesByQName
    // endregion

    /**
     * The extensions applicable to [scope], in registry order (`docs/specs/extension-targets.md` §3.1). The list is
     * empty for a [closed][ExtensibleScope.closed] scope.
     */
    @StableContract
    fun extensionsFor(scope: ExtensibleScope): List<ResolvedExtension> =
        applicableExtensions[scope] ?: emptyList()

    // region Structural inference
    /**
     * The only record branch of [union] whose acceptable keys ([acceptableKeysByScope]) hold every key of
     * [configKeys], or null when none or several do (`README.md`, "Structural Inference"). A second accepting branch
     * is a tie, since the score of every accepting branch is the size of [configKeys].
     *
     * The evaluator does not call it, and accepts a lone record branch with no test of its keys
     * (`selectUnionRecordBranch` in `EvaluatorImpl.kt`).
     */
    fun selectUniqueBestRecordBranch(union: ResolvedUnion, configKeys: Set<String>): ResolvedRecord? {
        var best: ResolvedRecord? = null
        var bestScore = -1
        var tied = false
        for (i in union.branches.indices) {
            val branch = union.branches[i]
            if (branch !is ResolvedRecord) continue
            val keys = acceptableKeysByScope[branch] ?: continue
            if (!keys.containsAll(configKeys)) continue
            val score = configKeys.count { it in keys }
            when {
                score > bestScore -> { best = branch; bestScore = score; tied = false }
                score == bestScore -> tied = true
            }
        }
        return if (tied) null else best
    }

    fun recordBranchAcceptsKeys(configKeys: Set<String>, record: ResolvedRecord): Boolean =
        (acceptableKeysByScope[record] ?: return false).containsAll(configKeys)

    fun recordBranchScore(configKeys: Set<String>, record: ResolvedRecord): Int {
        val keys = acceptableKeysByScope[record] ?: return 0
        return configKeys.count { it in keys }
    }
    // endregion

    /**
     * The extensions that declare [blockName], applicable to a given scope or not. [unknownPropertyMessage] reads them
     * to say why an extension that a body names does not apply there.
     */
    fun findExtensionsByBlockName(blockName: String): List<ResolvedExtension> =
        extensionsByBlockName[blockName] ?: emptyList()

    // region Defaults-rule namespace
    // The resolution of a rule head reads these maps (`docs/specs/defaults-as-typed-data.md` §3.1), and so do the tools
    // that resolve a name as it does. A map keys a declaration by its declared name, the last segment of its qname. The
    // names of the members call it the simple name or the type name.
    //
    // Deliberate: each of the four maps is `lazy`, and its first read builds it, not the construction of the registry
    // (`docs/specs/schema-registry.md` §7.1).

    /**
     * The declared traits by declared name, a trait that no scope carries included. Several traits under one name are
     * in different packages, and a bare head that names them is ambiguous.
     */
    private val traitsBySimpleName: Map<String, List<ResolvedTrait>> by lazy {
        traitsByQName.values.groupBy { it.qname.last }
    }

    private val recordsBySimpleName: Map<String, List<ResolvedRecord>> by lazy {
        recordsByQName.values.groupBy { it.qname.last }
    }

    /**
     * The roots by declared name, such as `JavaLibrary` for the block name `javaLib`. A rule head may name a root by
     * either name (`docs/specs/defaults-as-typed-data.md` §3.1), and both give the same [ResolvedRoot].
     */
    private val rootsByTypeName: Map<String, List<ResolvedRoot>> by lazy {
        rootsByBlockName.values.flatten().groupBy { it.qname.last }
    }

    /** The extensions by declared name; see [rootsByTypeName]. */
    private val extensionsByTypeName: Map<String, List<ResolvedExtension>> by lazy {
        extensionsByBlockName.values.flatten().groupBy { it.qname.last }
    }

    /** The roots whose declared name, not block name, is [name]. */
    fun rootsWithSimpleName(name: String): List<ResolvedRoot> = rootsByTypeName[name] ?: emptyList()

    /** The extensions whose declared name, not block name, is [name]. */
    fun extensionsWithSimpleName(name: String): List<ResolvedExtension> = extensionsByTypeName[name] ?: emptyList()

    /** The traits whose declared name is [name]; see [traitsBySimpleName]. */
    fun traitsWithSimpleName(name: String): List<ResolvedTrait> = traitsBySimpleName[name] ?: emptyList()

    /**
     * The traits whose declared name is [name] and that are not quotation-only ([isQuotationOnly]), the traits that a
     * solo rule head names (`docs/specs/defaults-as-typed-data.md` §3.1). The registry holds the filter so that the
     * resolution of a rule head and a tool that offers rule heads read one set. What the tool offers then resolves.
     *
     * A compound head (`A & B`) reads [traitsWithSimpleName]. A quotation-only trait selects scopes there as any trait
     * does, since the body of an intersection assigns the properties of the other components.
     */
    fun ruleHeadTraitsWithSimpleName(name: String): List<ResolvedTrait> =
        traitsWithSimpleName(name).filterNot { it.isQuotationOnly() }

    /**
     * The scopes whose `with` clause carries [trait], a closed scope included. It is the relation of carrying a trait,
     * and not of applicability (`docs/specs/extension-targets.md` §3.3). Unlike the maps of the region
     * "Defaults-rule namespace", the registry build computes it before any read.
     */
    fun scopesWithTrait(trait: ResolvedTrait): List<ExtensibleScope> = scopesByTrait[trait] ?: emptyList()

    /** The records whose declared name is [name]; see [traitsBySimpleName]. */
    fun recordsWithSimpleName(name: String): List<ResolvedRecord> = recordsBySimpleName[name] ?: emptyList()

    /**
     * The declared names of the traits, sorted, the quotation-only traits included ([ruleHeadTraitsWithSimpleName]).
     * They are the candidates of the did-you-mean, and of a caller that offers a name, at a component of a compound
     * rule head. Only a trait may stand there, since a record in an intersection is an error
     * (`docs/specs/defaults-as-typed-data.md` §3.1).
     */
    fun knownTraitNames(): List<String> = traitsBySimpleName.keys.sorted()

    /**
     * Every name that a solo rule head can write, sorted (`docs/specs/defaults-as-typed-data.md` §3.1). They are the
     * candidates of the did-you-mean at an unknown rule head, and of a caller that offers a name at an ambient rule
     * head.
     *
     * It leaves out a block name that several roots share ([unsharedBlockNames]), and a quotation-only trait
     * ([ruleHeadTraitNames]). Neither heads a solo rule without an error. [knownTraitNames] keeps the quotation-only
     * traits.
     */
    fun knownRuleHeadNames(): List<String> =
        (unsharedBlockNames() + rootsByTypeName.keys +
            extensionsByBlockName.keys + extensionsByTypeName.keys +
            ruleHeadTraitNames() + recordsBySimpleName.keys).distinct().sorted()

    /**
     * The root block names that only one root declares. No pool of rule heads offers a shared block name, since a head
     * written as a shared block name is ambiguous (`docs/specs/root-block-names.md` §6.1).
     */
    private fun unsharedBlockNames(): List<String> =
        rootsByBlockName.mapNotNull { (blockName, declarers) -> blockName.takeIf { declarers.size == 1 } }

    private fun ruleHeadTraitNames(): List<String> =
        traitsBySimpleName.keys.filter { ruleHeadTraitsWithSimpleName(it).isNotEmpty() }

    /**
     * The candidates of the did-you-mean at an unknown preset head. The head of a named rule names a root, an extension
     * or a record (`docs/specs/presets-spec.md` §4).
     */
    fun knownConcreteRuleHeadNames(): List<String> =
        (unsharedBlockNames() + rootsByTypeName.keys +
            extensionsByBlockName.keys + extensionsByTypeName.keys +
            recordsBySimpleName.keys).distinct().sorted()

    fun knownExtensionBlockNames(): List<String> = extensionsByBlockName.keys.sorted()
    // endregion

    /**
     * The extensions applicable to [scope] that share [blockName], or null when fewer than two do. No body can activate
     * any of them in [scope]. A body with the block name written there gets an error that names them.
     */
    fun findCollidingExtensions(scope: ExtensibleScope, blockName: String): List<ResolvedExtension>? =
        collidingByScope[scope]?.get(blockName)

    @StableContract
    fun warnings(): List<RegistryWarning> = warnings

    fun schemaSourceMaps(): Map<String, xdl.text.SourceMap> = schemaSourceMaps

    // region Shared diagnostic messages
    // A module that checks a body, such as the body of a rule, reads these messages to word a mistake as the evaluator
    // does.

    /**
     * The message for an unknown property [name] in a body of [recordType], which has no such property and no
     * extension of that block name that the body can activate. [extraCandidates] joins the candidates of its
     * did-you-mean, such as the preset names valid at the position (`docs/specs/presets-spec.md` §6.1).
     */
    fun unknownPropertyMessage(name: String, recordType: ResolvedType, extraCandidates: List<String> = emptyList()): String {
        if (recordType !is ExtensibleScope) {
            return "unknown property '$name'"
        }
        val colliding = findCollidingExtensions(recordType, name)
        if (colliding != null) return collisionMessage(name, colliding)

        val candidates = findExtensionsByBlockName(name)
        if (candidates.isEmpty()) {
            return "unknown property '$name'" + (DidYouMean.formatSuffix(unknownPropertySuggestions(name, recordType, extraCandidates)) ?: "")
        }
        val reasons = candidates.joinToString("; ") { ext -> applicabilityFailureReason(ext, recordType) }
        return "unknown property '$name'; $reasons"
    }

    /**
     * The candidates that the did-you-mean of [unknownPropertyMessage] names, for the [DiagnosticData.Suggestions] of
     * its diagnostic ([DiagnosticCodes.C_DID_YOU_MEAN]). A producer reads them here, and not from the text of the
     * message.
     */
    fun unknownPropertySuggestions(name: String, recordType: ResolvedType, extraCandidates: List<String> = emptyList()): List<String> {
        if (recordType !is ExtensibleScope) return emptyList()
        if (findCollidingExtensions(recordType, name) != null) return emptyList()
        if (findExtensionsByBlockName(name).isNotEmpty()) return emptyList()
        val declaredProperties = recordType.declaredProperties.map { it.name }
        val applicableNames = extensionsFor(recordType).map { it.blockName }
        return DidYouMean.suggestNames(name, declaredProperties + applicableNames + extraCandidates)
    }

    fun extensionApplicabilityError(ext: ResolvedExtension, scope: ExtensibleScope): String? =
        if (ext in extensionsFor(scope)) null else applicabilityFailureReason(ext, scope)

    private fun collisionMessage(blockName: String, colliding: List<ResolvedExtension>): String =
        "extension '$blockName' is invalid: ${declarersOf(colliding)} this block name"

    private fun declarersOf(colliding: List<ResolvedExtension>): String {
        val sorted = colliding.sortedByDeclarationSite()
        val quantifier = if (sorted.size == 2) "both" else "all"
        val parts = sorted.map { "'${it.qname.last}' (at ${it.formatLocation(schemaSourceMaps)})" }
        return "${oxfordList(parts)} $quantifier declare"
    }

    /**
     * The reason [ext] does not apply to [scope], for a pair that [extensionsFor] does not hold
     * (`docs/specs/extension-targets.md` §3.5). When two extensions applicable to [scope] share the block name of
     * [ext], it is the error of a written block name that collides (§3.4).
     *
     * TODO: List only the scopes that [ext] applies to. Today the reason lists [ResolvedExtension.targetScopes], which
     * can hold a scope that lacks a trait of the clause. With `extension E for A & B`, `root P with A` and
     * `root Q with B`, a third root reports that `E` "is only applicable to root 'P', 'Q'", and `E` applies to neither.
     * It also lists a named body that lacks a trait of the clause.
     */
    fun applicabilityFailureReason(ext: ResolvedExtension, scope: ExtensibleScope): String {
        findCollidingExtensions(scope, ext.blockName)?.let { return collisionMessage(ext.blockName, it) }
        return "extension '${ext.qname.last}' ${applicabilityFailure(ext, scope)}"
    }

    /**
     * The reason of [applicabilityFailureReason] without the extension as its subject, for a message that names the
     * extension itself. Each arm reads after `extension 'E' ` and after `, which `, as in "preset 'p' activates
     * extension 'E', which cannot be activated on closed root 'T'".
     */
    internal fun applicabilityFailure(ext: ResolvedExtension, scope: ExtensibleScope): String {
        // See `docs/specs/extension-targets.md` §4.3.
        if (scope.closed) {
            return "cannot be activated on closed ${scope.kindLabel} '${scope.qname.last}'"
        }
        val missingTraits = ext.targetTraits - scope.traits
        val scopeMatches = ext.targetScopes.isEmpty() || scope in ext.targetScopes
        val traits = "${if (missingTraits.size == 1) "trait" else "traits"} ${formatNameSet(missingTraits.map { it.qname.last })}"
        return when {
            missingTraits.isNotEmpty() && !scopeMatches ->
                "is only applicable to ${formatTargetScopes(ext)} and requires $traits"
            missingTraits.isNotEmpty() ->
                "requires $traits, but ${scope.kindLabel} '${scope.qname.last}' does not declare ${if (missingTraits.size == 1) "it" else "them"}"
            !scopeMatches ->
                "is only applicable to ${formatTargetScopes(ext)}"
            else ->
                // Apart from these, the build drops an extension from a scope only when another extension applicable to
                // it shares the block name.
                findCollidingExtensions(scope, ext.blockName)
                    ?.let { "is invalid here: ${declarersOf(it)} block name '${ext.blockName}'" }
                    ?: "is not applicable to ${scope.kindLabel} '${scope.qname.last}'"
        }
    }

    /**
     * The target scopes of [ext], in groups by kind, such as `root 'A', 'B' and record 'Library'`. The list is not
     * empty, since its two callers run only when [ext] has target scopes that do not hold the scope.
     */
    private fun formatTargetScopes(ext: ResolvedExtension): String {
        val groups = ArrayList<String>(3)
        fun group(scopes: List<ExtensibleScope>) {
            if (scopes.isNotEmpty()) groups += "${scopes[0].kindLabel} ${formatNameSet(scopes.map { it.qname.last })}"
        }
        group(ext.targetScopes.filterIsInstance<ResolvedRoot>())
        group(ext.targetScopes.filterIsInstance<ResolvedRecord>())
        group(ext.targetScopes.filterIsInstance<ResolvedExtension>())
        return oxfordList(groups)
    }

    private fun formatNameSet(names: Collection<String>): String = names.joinToString(", ") { "'$it'" }
    // endregion

    companion object {
        @StableContract
        fun build(schemas: List<NamedSchema>): RegistryBuildResult =
            RegistryBuilder(schemas = schemas).build()

        /**
         * The registry of the parsed [schemas], equal to the registry that [build] gives for their sources. This build
         * reports no syntax error, since a [ParsedNamedSchema] holds a parse with none.
         */
        @StableContract
        fun buildFromParsed(schemas: List<ParsedNamedSchema>): RegistryBuildResult =
            RegistryBuilder(preParsed = schemas).build()
    }
}
