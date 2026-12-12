package xdl.eval.internal

import xdl.eval.DiagnosticCodes
import xdl.eval.DiagnosticData
import xdl.eval.DidYouMean
import xdl.eval.EvalError
import xdl.eval.ExtensibleScope
import xdl.eval.NamedSchema
import xdl.eval.ParsedNamedSchema
import xdl.eval.QName
import xdl.eval.RegistryBuildResult
import xdl.eval.RegistryWarning
import xdl.eval.declaredProperties
import xdl.eval.kindLabel
import xdl.eval.ResolvedBoolLiteral
import xdl.eval.ResolvedComparison
import xdl.eval.ResolvedComparisonOp
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedFloatLiteral
import xdl.eval.ResolvedIntLiteral
import xdl.eval.ResolvedList
import xdl.eval.ResolvedLiteral
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedMatches
import xdl.eval.ResolvedPredicate
import xdl.eval.ResolvedPredicateSubject
import xdl.eval.ResolvedPrimitive
import xdl.eval.ResolvedProperty
import xdl.eval.ResolvedRangeMembership
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRefinement
import xdl.eval.ResolvedSetMembership
import xdl.eval.ResolvedStringLiteral
import xdl.eval.ResolvedSymbolLiteral
import xdl.eval.ResolvedRoot
import xdl.eval.DEFAULT_TYPE_NAME
import xdl.eval.ResolvedDefaultRule
import xdl.eval.containsDefaultRule
import xdl.eval.ResolvedTrait
import xdl.eval.PrimitiveKind
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion
import xdl.eval.renderTypeName
import xdl.eval.SchemaRegistry
import xdl.schema.ParseResult
import xdl.schema.Parser
import xdl.text.SourceMap
import xdl.text.locationPrefix
import xdl.schema.ast.ExtensionDecl
import xdl.schema.ast.ListType
import xdl.schema.ast.MapType
import xdl.schema.ast.PrimitiveType
import xdl.schema.ast.PropertyDecl
import xdl.schema.ast.RecordDecl
import xdl.schema.ast.SchemaFile
import xdl.schema.ast.RootDecl
import xdl.schema.ast.packageParts
import xdl.schema.ast.TraitDecl
import xdl.schema.ast.TypeAliasDecl
import xdl.schema.ast.TypeExpr
import xdl.schema.ast.TypeRef
import xdl.schema.ast.UnionBranch
import xdl.schema.ast.UnionType
import xdl.schema.ast.RefinedType
import xdl.schema.ast.Predicate
import xdl.schema.ast.ComparisonPredicate
import xdl.schema.ast.RangeMembershipPredicate
import xdl.schema.ast.SetMembershipPredicate
import xdl.schema.ast.MatchesPredicate
import xdl.schema.ast.PredicateSubject
import xdl.schema.ast.ComparisonOp
import xdl.schema.ast.LiteralValue
import xdl.schema.ast.BoolLiteral
import xdl.schema.ast.IntLiteral
import xdl.schema.ast.FloatLiteral
import xdl.schema.ast.StringLiteral
import xdl.schema.ast.SymbolLiteral

/**
 * The builder of a [SchemaRegistry] from a set of schemas, for [SchemaRegistry.build] and
 * [SchemaRegistry.buildFromParsed]. Each of the two callers passes one of [schemas] and [preParsed].
 *
 * The build resolves every declaration, whether or not a property names it. It checks rules of the schema language
 * that the parse of one schema does not check, such as name resolution. It stops at its first error ([setError]). Its
 * steps, and which error it reports when a set of schemas has several, are `docs/specs/schema-registry.md` §2 and §3.
 */
internal class RegistryBuilder(
    private val schemas: List<NamedSchema> = emptyList(),
    private val preParsed: List<ParsedNamedSchema> = emptyList(),
) {

    private data class ImportInfo(val pkg: List<String>, val loc: Int, val endLoc: Int)

    private data class ParsedSchema(
        val documentName: String,
        val file: SchemaFile,
        val sourceMap: SourceMap,
        val pkg: List<String>,
        val imports: List<ImportInfo>,
    )

    private data class ResolutionContext(
        val documentName: String,
        val pkg: List<String>,
        val imports: List<List<String>>,
    )

    private data class DeclEntry<T>(
        val decl: T,
        val ctx: ResolutionContext,
    )

    private val sourceMaps = LinkedHashMap<String, SourceMap>()
    private var firstError: EvalError? = null

    private val recordStubs = LinkedHashMap<QName, ResolvedRecord>()
    private val traitStubs = LinkedHashMap<QName, ResolvedTrait>()
    // Deliberate: a `LinkedHashMap`, not a `HashMap`. The table becomes `SchemaRegistry.typeAliases`, which then lists
    // the aliases in declaration order, except that it lists an alias before the earlier alias that names it.
    private val resolvedAliases = LinkedHashMap<QName, ResolvedType>()
    private val resolvingAliases = LinkedHashSet<QName>()
    private val aliasDecls = LinkedHashMap<QName, DeclEntry<TypeAliasDecl>>()
    private val rootQNames = LinkedHashSet<QName>()
    // Deliberate: a field, as `aliasDecls` is, and not a local of `build` as the record and trait declarations are.
    // `existsAsAnyKind` reads it (`docs/specs/extension-targets.md` §2.2), and so does a `for` target before the build
    // resolves the extension it names (§3.2).
    private val extensionDecls = LinkedHashMap<QName, DeclEntry<ExtensionDecl>>()

    private val resolvedRoots = LinkedHashMap<QName, ResolvedRoot>()
    // Step 8 of `build` fills it as each extension resolves, in declaration order; see `directTargetsByExtension`.
    private val resolvedExtensions = LinkedHashMap<QName, ResolvedExtension>()

    /**
     * The registry of the schemas, or the first error of the build. The step comments carry the numbers and the names
     * of the steps of `docs/specs/schema-registry.md` §2.
     */
    fun build(): RegistryBuildResult {
        // 1. Parsing
        val parsed = (parseAll() ?: return errorResult()) + adoptParsed(preParsed)

        // 2. Imports
        val warnings = ArrayList<RegistryWarning>()
        collectDuplicateImportWarnings(parsed, warnings)
        if (!validateImports(parsed)) return errorResult()

        // 3. Declarations
        val recordDecls = LinkedHashMap<QName, DeclEntry<RecordDecl>>()
        val traitDecls = LinkedHashMap<QName, DeclEntry<TraitDecl>>()
        val rootDecls = ArrayList<DeclEntry<RootDecl>>()
        if (!collectSymbols(parsed, recordDecls, traitDecls, rootDecls)) {
            return errorResult()
        }

        // 4. Stubs
        // A stub is the resolved record or trait, with no properties until step 6 fills them.
        for ((qname, entry) in recordDecls) {
            recordStubs[qname] = ResolvedRecord(qname, closed = entry.decl.closed)
        }
        for ((qname, entry) in traitDecls) {
            traitStubs[qname] = ResolvedTrait(qname, closed = entry.decl.closed)
        }

        // 5. Type aliases
        if (!resolveAllAliases()) return errorResult()

        // 6. The properties of the traits, then of the records
        // Traits first, since a record merges in the properties of the traits it carries. A property of a trait may
        // have a record type, which is still a stub here. Nothing reads the properties of that stub in this step.
        if (!fillTraitProperties(traitDecls)) return errorResult()
        if (!fillRecordProperties(recordDecls)) return errorResult()

        // 7. Roots
        val roots = ArrayList<ResolvedRoot>(rootDecls.size)
        for (i in rootDecls.indices) {
            val entry = rootDecls[i]
            val root = resolveRoot(entry) ?: return errorResult()
            roots += root
            resolvedRoots[root.qname] = root
        }

        // 8. Extensions
        val extensions = ArrayList<ResolvedExtension>(extensionDecls.size)
        for (entry in extensionDecls.values) {
            val extension = resolveExtension(entry) ?: return errorResult()
            extensions += extension
            resolvedExtensions[extension.qname] = extension
        }

        // 9. Applicability
        // Every root, record and extension body, in registry order: the roots, then the records, then the extensions,
        // each in declaration order. The collision warnings come in this order, and the build reports the first
        // property conflict in it. A closed scope is in the list, since it still carries its traits.
        val allScopes: List<ExtensibleScope> = roots + recordStubs.values + extensions

        // The scopes an extension can apply to, from which the build makes every view of applicability; see
        // `docs/specs/extension-targets.md` §3.3.
        val extensibleScopes: List<ExtensibleScope> = allScopes.filterNot { it.closed }

        // `scopesByTrait` becomes `SchemaRegistry.scopesWithTrait`. `extensibleByTrait` gives the scopes an extension
        // that targets a trait can apply to.
        //
        // Deliberate: two indexes, not one; see `docs/specs/extension-targets.md` §3.3.
        val scopesByTrait = buildTraitToScopes(allScopes)
        val extensibleByTrait = buildTraitToScopes(extensibleScopes)

        populateExtensionTargetScopes(extensibleByTrait, extensions)

        val rawApplicable = precomputeApplicableExtensions(extensibleByTrait, extensions)

        if (!checkExtensionPropertyConflicts(extensibleScopes, rawApplicable)) return errorResult()

        // 10. Collisions of extension block names
        // See `docs/specs/extension-targets.md` §3.4.
        val applicableExtensions = LinkedHashMap<ExtensibleScope, List<ResolvedExtension>>()
        val collidingByScope = LinkedHashMap<ExtensibleScope, Map<String, List<ResolvedExtension>>>()

        // The scopes in registry order, not in the order of the keys of `rawApplicable`, for the order of the warnings.
        for (si in extensibleScopes.indices) {
            val scope = extensibleScopes[si]
            val exts = rawApplicable[scope] ?: continue
            val byRoot = exts.groupBy { it.blockName }
            val colliding = byRoot.filterValues { it.size > 1 }
            for ((blockName, collidingExts) in colliding) {
                warnings += buildCollisionWarning(blockName, collidingExts, scope)
            }
            applicableExtensions[scope] = exts.filter { it.blockName !in colliding }
            if (colliding.isNotEmpty()) {
                collidingByScope[scope] = colliding
            }
        }

        // 11. Extensions by block name
        val extensionsByBlockName = extensions.groupBy { it.blockName }

        // 12. Shared root block names
        // See `docs/specs/root-block-names.md` §2.3 and §4.1.
        val rootsByBlockName = roots.groupBy(ResolvedRoot::blockName)
        for ((blockName, declarers) in rootsByBlockName) {
            if (declarers.size > 1) warnings += BlockNames.sharedBlockNameWarnings(blockName, declarers, sourceMaps)
        }
        return RegistryBuildResult.Built(
            SchemaRegistry(
                rootsByBlockName = rootsByBlockName,
                recordsByQName = recordStubs.toMap(),
                applicableExtensions = applicableExtensions,
                extensionsByBlockName = extensionsByBlockName,
                collidingByScope = collidingByScope,
                warnings = warnings,
                schemaSourceMaps = sourceMaps.toMap(),
                traitsByQName = traitStubs.toMap(),
                scopesByTrait = scopesByTrait,
                typeAliasesByQName = resolvedAliases.toMap(),
            )
        )
    }

    private fun setError(error: EvalError) {
        if (firstError == null) firstError = error
    }

    private fun errorResult(): RegistryBuildResult.Errors =
        RegistryBuildResult.Errors(
            errors = listOf(firstError ?: error("errorResult() with no firstError")),
            schemaSourceMaps = sourceMaps.toMap(),
        )

    // region Parsing, imports and symbol collection
    /** The [ParsedSchema] of each of [schemas], or null after recording the first parse error. */
    private fun parseAll(): List<ParsedSchema>? {
        val out = ArrayList<ParsedSchema>(schemas.size)
        for (i in schemas.indices) {
            val schema = schemas[i]
            val pr = Parser.parse(schema.documentName, schema.source)
            sourceMaps[schema.documentName] = pr.sourceMap
            when (pr) {
                is ParseResult.Valid -> out += buildParsedSchema(schema.documentName, pr.file, pr.sourceMap)
                is ParseResult.Invalid -> {
                    val first = pr.errors.first()
                    setError(EvalError(first.loc, schema.documentName, first.message, first.endLoc))
                    return null
                }
            }
        }
        return out
    }

    /**
     * The [ParsedSchema] of each AST of [input], which holds only valid parses. Each goes through [buildParsedSchema],
     * as a schema that [parseAll] parses does, so that the registry of the ASTs is the registry of their sources.
     */
    private fun adoptParsed(input: List<ParsedNamedSchema>): List<ParsedSchema> =
        input.map { buildParsedSchema(it.documentName, it.file, it.sourceMap) }

    private fun buildParsedSchema(documentName: String, file: SchemaFile, sourceMap: SourceMap): ParsedSchema {
        sourceMaps[documentName] = sourceMap
        val imports = file.imports.map { ImportInfo(it.name.parts.map { p -> p.name }, it.loc, it.endLoc) }
        return ParsedSchema(documentName, file, sourceMap, file.packageParts, imports)
    }

    /**
     * Adds to [warnings] a warning at each import of a package that its file imports already, naming the first import
     * (`docs/specs/schema-registry.md` §4.2).
     *
     * Deliberate: a warning, not an error (§4.2).
     */
    private fun collectDuplicateImportWarnings(parsed: List<ParsedSchema>, warnings: MutableList<RegistryWarning>) {
        for (pi in parsed.indices) {
            val ps = parsed[pi]
            val firstLocByPkg = HashMap<List<String>, Int>()
            for (ii in ps.imports.indices) {
                val imp = ps.imports[ii]
                val firstLoc = firstLocByPkg[imp.pkg]
                if (firstLoc != null) {
                    val firstPos = ps.sourceMap.resolve(firstLoc)
                    warnings += RegistryWarning(
                        loc = imp.loc,
                        endLoc = imp.endLoc,
                        documentName = ps.documentName,
                        message = "duplicate import of package '${imp.pkg.joinToString(".")}'; " +
                            "first imported at ${locationPrefix(ps.documentName, firstPos)}",
                    )
                } else {
                    firstLocByPkg[imp.pkg] = imp.loc
                }
            }
        }
    }

    /**
     * Whether every package a schema of [parsed] imports is the package of a schema of [parsed]. When one is not,
     * records the error at the first such import.
     */
    private fun validateImports(parsed: List<ParsedSchema>): Boolean {
        // A schema in no package adds the empty package, which no import can name.
        val declaredPackages = parsed.mapTo(HashSet()) { it.pkg }
        for (pi in parsed.indices) {
            val ps = parsed[pi]
            for (ii in ps.imports.indices) {
                val imp = ps.imports[ii]
                if (imp.pkg !in declaredPackages) {
                    setError(
                        EvalError(
                            loc = imp.loc,
                            endLoc = imp.endLoc,
                            documentName = ps.documentName,
                            message = "imported package '${imp.pkg.joinToString(".")}' is not defined",
                        )
                    )
                    return false
                }
            }
        }
        return true
    }

    /**
     * Whether no two declarations of [parsed] have one qname, whatever their kinds. Fills [recordDecls], [traitDecls],
     * [rootDecls], [rootQNames], [aliasDecls] and [extensionDecls], and records the error at the second declaration of
     * a qname.
     */
    private fun collectSymbols(
        parsed: List<ParsedSchema>,
        recordDecls: MutableMap<QName, DeclEntry<RecordDecl>>,
        traitDecls: MutableMap<QName, DeclEntry<TraitDecl>>,
        rootDecls: MutableList<DeclEntry<RootDecl>>,
    ): Boolean {
        val seenNames = HashMap<QName, Pair<Int, String>>()  // The offset and the document of each first declaration.

        for (pi in parsed.indices) {
            val ps = parsed[pi]
            // `distinct`, since a duplicate import is only a warning. A package that a file imports twice would make
            // each of its names ambiguous in `lookupQNameWithContext`.
            val ctx = ResolutionContext(ps.documentName, ps.pkg, ps.imports.map { it.pkg }.distinct())
            for (di in ps.file.decls.indices) {
                val decl = ps.file.decls[di]
                val simpleName = decl.name.name
                val qname = QName(ps.pkg + simpleName)

                val previous = seenNames[qname]
                if (previous != null) {
                    val (prevLoc, prevDoc) = previous
                    val prevSm = sourceMaps[prevDoc] ?: error("missing source map for $prevDoc")
                    val prevPos = prevSm.resolve(prevLoc)
                    setError(
                        EvalError(
                            loc = decl.loc,
                            endLoc = decl.endLoc,
                            documentName = ps.documentName,
                            message = "duplicate declaration of '$qname'; first declared at ${locationPrefix(prevDoc, prevPos)}",
                        )
                    )
                    return false
                }
                seenNames[qname] = decl.loc to ps.documentName

                when (decl) {
                    is RootDecl -> {
                        rootDecls += DeclEntry(decl, ctx)
                        rootQNames += qname
                    }
                    is RecordDecl -> recordDecls[qname] = DeclEntry(decl, ctx)
                    is TraitDecl -> traitDecls[qname] = DeclEntry(decl, ctx)
                    is TypeAliasDecl -> aliasDecls[qname] = DeclEntry(decl, ctx)
                    is ExtensionDecl -> extensionDecls[qname] = DeclEntry(decl, ctx)
                }
            }
        }
        return true
    }
    // endregion

    // region Type alias resolution
    private fun resolveAllAliases(): Boolean {
        for ((qname, _) in aliasDecls) {
            if (resolveAliasByQName(qname) == null) return false
        }
        return true
    }

    private fun resolveAliasByQName(qname: QName): ResolvedType? {
        resolvedAliases[qname]?.let { return it }
        if (qname in resolvingAliases) {
            val entry = aliasDecls[qname] ?: error("missing alias decl for $qname")
            val path = (resolvingAliases.toList() + qname).joinToString(" → ") { it.toString() }
            setError(
                EvalError(
                    loc = entry.decl.loc,
                    endLoc = entry.decl.endLoc,
                    documentName = entry.ctx.documentName,
                    message = "type alias '$qname' has a cycle: $path",
                )
            )
            return null
        }
        val entry = aliasDecls[qname] ?: error("resolveAliasByQName called for unknown $qname")
        resolvingAliases += qname
        val resolved: ResolvedType?
        try {
            resolved = resolveType(entry.decl.type, entry.ctx)
        } finally {
            resolvingAliases -= qname
        }
        if (resolved == null) return null
        // A union or a refinement takes the qname of this alias, in place of `ANONYMOUS_ALIAS_NAME` or of an alias it
        // names, for its messages and its rendering. Any other type is the aliased type itself, which keeps no trace of
        // the alias.
        val wrapped: ResolvedType = when {
            entry.decl.type is UnionType || resolved is ResolvedUnion -> {
                val resolvedUnion = resolved as? ResolvedUnion
                val branches = resolvedUnion?.branches ?: listOf(resolved)
                val branchDocs = resolvedUnion?.branchDocs ?: emptyList()
                ResolvedUnion(qname, branches, branchDocs)
            }
            resolved is ResolvedRefinement -> resolved.copy(aliasName = qname)
            else -> resolved
        }
        resolvedAliases[qname] = wrapped
        return wrapped
    }
    // endregion

    // region Record and trait properties
    private fun fillRecordProperties(recordDecls: Map<QName, DeclEntry<RecordDecl>>): Boolean {
        for ((qname, entry) in recordDecls) {
            val stub = recordStubs[qname] ?: error("missing stub for $qname")
            val ownProps = resolvePropertyList(entry.decl.properties, entry.ctx, "record", qname.last)
                ?: return false

            val resolvedTraits = resolveTraitRefs(entry.decl.traits, entry.ctx) ?: return false

            val merged = mergeOwnAndTraitProperties(
                ownProps, resolvedTraits, "record '${qname.last}'", entry.decl.loc, entry.decl.endLoc, entry.ctx,
            ) ?: return false
            if (!checkNoDefaultRuleCarrier(merged, "record", qname.last, entry.decl.loc, entry.decl.endLoc, entry.ctx)) {
                return false
            }

            stub.properties = merged
            stub.traits = resolvedTraits.toSet()
        }
        return true
    }

    /**
     * The properties of a declaration: its own, [ownProps], then those of each trait of [resolvedTraits], in the order
     * of its `with` clause. Null after recording the error when two of them have one name, in the body and a trait or
     * in two traits.
     *
     * The list holds the trait's [ResolvedProperty] instances, not copies, so each carrier of a trait holds the same
     * instance, and a reader can find the trait that supplied a property by identity.
     */
    private fun mergeOwnAndTraitProperties(
        ownProps: List<ResolvedProperty>,
        resolvedTraits: List<ResolvedTrait>,
        ownerSite: String,
        ownerLoc: Int,
        ownerEndLoc: Int,
        ctx: ResolutionContext,
    ): List<ResolvedProperty>? {
        val merged = ArrayList<ResolvedProperty>(ownProps.size)
        val siteByName = HashMap<String, String>()
        for (i in ownProps.indices) {
            val p = ownProps[i]
            merged += p
            siteByName[p.name] = ownerSite
        }
        for (ti in resolvedTraits.indices) {
            val trait = resolvedTraits[ti]
            val traitSite = "trait '${trait.qname.last}'"
            for (pi in trait.properties.indices) {
                val p = trait.properties[pi]
                val existingSite = siteByName[p.name]
                if (existingSite != null) {
                    setError(
                        EvalError(
                            loc = ownerLoc,
                            endLoc = ownerEndLoc,
                            documentName = ctx.documentName,
                            message = "property '${p.name}' declared in both $existingSite and $traitSite",
                        )
                    )
                    return null
                }
                merged += p
                siteByName[p.name] = traitSite
            }
        }
        return merged
    }

    /**
     * Whether no property of [merged], the properties of a record or an extension, is a quotation slot, of type
     * `[default]` or `[String: default]`. Records the error at the owner otherwise. Only a root may declare a slot,
     * directly or through a trait it carries (`README.md`, "The `[default]` Property And Defaults Rules").
     * `docs/specs/presets-spec.md` §2 extends the rule to `[String: default]`. The extraction of rules reads only the
     * declared properties of a root (`docs/specs/defaults-as-typed-data.md` §4.2). It would never read the rules of a
     * slot on a record or an extension.
     *
     * [merged] holds the trait properties too, for a slot that a trait carries as well as one the body declares. It
     * does not check a trait itself, since its slot reaches each declaration that carries the trait. The shape check of
     * [resolvePropertyList] has run on each property, and leaves only slots of the two shapes. The shape gives the noun
     * of the message, "defaults" or "presets".
     */
    private fun checkNoDefaultRuleCarrier(
        merged: List<ResolvedProperty>,
        ownerKind: String,
        ownerName: String,
        ownerLoc: Int,
        ownerEndLoc: Int,
        ctx: ResolutionContext,
    ): Boolean {
        for (p in merged) {
            if (p.type.containsDefaultRule()) {
                val slotNoun = if (p.type is ResolvedList) "defaults" else "presets"
                setError(
                    EvalError(
                        loc = ownerLoc,
                        endLoc = ownerEndLoc,
                        documentName = ctx.documentName,
                        message = "'${renderTypeName(p.type)}'-typed property '${p.name}' is not allowed on $ownerKind '$ownerName'; " +
                            "a $slotNoun slot may only be declared on a root (directly or via a trait it carries)",
                    )
                )
                return false
            }
        }
        return true
    }

    private fun fillTraitProperties(traitDecls: Map<QName, DeclEntry<TraitDecl>>): Boolean {
        for ((qname, entry) in traitDecls) {
            val stub = traitStubs[qname] ?: error("missing stub for $qname")
            val props = resolvePropertyList(entry.decl.properties, entry.ctx, "trait", qname.last)
                ?: return false
            stub.properties = props
        }
        return true
    }
    // endregion

    // region Root resolution
    private fun resolveRoot(entry: DeclEntry<RootDecl>): ResolvedRoot? {
        val decl = entry.decl
        val ctx = entry.ctx
        val ownProps = resolvePropertyList(decl.root.properties, ctx, "root", decl.name.name)
            ?: return null

        val resolvedTraits = resolveTraitRefs(decl.traits, ctx) ?: return null

        val merged = mergeOwnAndTraitProperties(
            ownProps, resolvedTraits, "root '${decl.name.name}'", decl.loc, decl.endLoc, ctx,
        ) ?: return null

        return ResolvedRoot(
            qname = QName(ctx.pkg + decl.name.name),
            blockName = decl.root.blockName.name,
            rootProperties = merged,
            traits = resolvedTraits.toSet(),
            closed = decl.closed,
            declaredIn = ctx.documentName,
            declaredAt = decl.root.blockName.loc,
        )
    }
    // endregion

    // region Extension resolution
    private fun resolveExtension(entry: DeclEntry<ExtensionDecl>): ResolvedExtension? {
        val decl = entry.decl
        val ctx = entry.ctx
        val targetTraits = LinkedHashSet<ResolvedTrait>()
        val directTargets = LinkedHashSet<QName>()
        for (ti in decl.targetTraits.indices) {
            val targetRef = decl.targetTraits[ti]
            val target = resolveExtensionTargetRef(targetRef, ctx) ?: return null
            when (target) {
                is ExtensionTarget.OnTrait -> targetTraits += target.trait
                is ExtensionTarget.OnScope -> directTargets += target.qname
            }
        }

        val resolvedBodyTraits = resolveTraitRefs(decl.traits, ctx) ?: return null

        val ownProps = resolvePropertyList(decl.root.properties, ctx, "extension", decl.name.name)
            ?: return null
        val mergedProps = mergeOwnAndTraitProperties(
            ownProps, resolvedBodyTraits, "extension '${decl.name.name}'", decl.loc, decl.endLoc, ctx,
        ) ?: return null
        if (!checkNoDefaultRuleCarrier(mergedProps, "extension", decl.name.name, decl.loc, decl.endLoc, ctx)) {
            return null
        }

        val ext = ResolvedExtension(
            qname = QName(ctx.pkg + decl.name.name),
            blockName = decl.root.blockName.name,
            rootProperties = mergedProps,
            traits = resolvedBodyTraits.toSet(),
            targetTraits = targetTraits,
            declaredAt = decl.loc,
            declaredIn = ctx.documentName,
            declaredNameAt = decl.name.loc,
            closed = decl.closed,
        )
        directTargetsByExtension[ext] = directTargets
        return ext
    }

    /**
     * The qnames of the bodies that each extension's `for` clause names directly: roots, records and extensions, as
     * opposed to traits. [resolveExtension] fills it. [populateExtensionTargetScopes] binds the qnames to scopes after
     * the last extension resolves (`docs/specs/extension-targets.md` §3.2).
     */
    private val directTargetsByExtension = LinkedHashMap<ResolvedExtension, Set<QName>>()

    /** What a name in a `for` clause targets ([resolveExtensionTargetRef]). */
    private sealed interface ExtensionTarget {
        data class OnTrait(val trait: ResolvedTrait) : ExtensionTarget

        /**
         * A direct target, one named body: a root, a record or an extension. It is a qname and not a scope; see
         * [directTargetsByExtension]. The three kinds bind alike, in [populateExtensionTargetScopes].
         */
        data class OnScope(val qname: QName) : ExtensionTarget
    }

    /**
     * The target that [expr], a name of a `for` clause, gives: a trait, or a root, a record or an extension
     * (`docs/specs/extension-targets.md` §2.1). Null after recording the error when it names a type alias or a closed
     * declaration, or does not resolve to one declaration.
     */
    private fun resolveExtensionTargetRef(expr: TypeRef, ctx: ResolutionContext): ExtensionTarget? {
        val match = lookupQNameWithContext(expr, ctx, EXTENSION_TARGET_REF) ?: return null
        // A closed trait has a message of its own (`docs/specs/extension-targets.md` §4.2).
        traitStubs[match]?.let { trait ->
            if (trait.closed) {
                setError(closedTargetError(expr, ctx, "'${match.last}' is closed and cannot be an extension target"))
                return null
            }
            return ExtensionTarget.OnTrait(trait)
        }
        // This function reads each kind of body from the table that holds it at this step. The roots are resolved, the
        // records are in `recordStubs`, and an extension may not be resolved yet. It reads an extension's `closed` flag
        // from its declaration, to report a `for` clause naming a later closed extension here, at the name too.
        resolvedRoots[match]?.let { return directTarget(expr, ctx, match, it.closed) }
        recordStubs[match]?.let { return directTarget(expr, ctx, match, it.closed) }
        extensionDecls[match]?.let { return directTarget(expr, ctx, match, it.decl.closed) }
        // A type alias names no body (`docs/specs/extension-targets.md` §2.1).
        if (match in aliasDecls) {
            setError(
                EvalError(
                    loc = expr.loc,
                    endLoc = expr.endLoc,
                    documentName = ctx.documentName,
                    message = "'${match.last}' is a type alias and cannot be an extension target",
                )
            )
            return null
        }
        // Not reached, since `lookupQNameWithContext` returns a declared qname, and the code above matches each kind of
        // declaration.
        setError(
            EvalError(
                loc = expr.loc,
                endLoc = expr.endLoc,
                documentName = ctx.documentName,
                message = "unresolved reference '${match.last}'",
                code = DiagnosticCodes.R_UNRESOLVED_REFERENCE,
                data = DiagnosticData.UnresolvedReference(match.last),
            )
        )
        return null
    }

    private fun directTarget(
        expr: TypeRef,
        ctx: ResolutionContext,
        qname: QName,
        closed: Boolean,
    ): ExtensionTarget? {
        if (closed) {
            setError(closedTargetError(expr, ctx, "'${qname.last}' is closed and cannot be extended"))
            return null
        }
        return ExtensionTarget.OnScope(qname)
    }

    private fun closedTargetError(expr: TypeRef, ctx: ResolutionContext, message: String): EvalError =
        EvalError(
            loc = expr.loc,
            endLoc = expr.endLoc,
            documentName = ctx.documentName,
            message = message,
        )
    // endregion

    // region Extension targets and applicability
    /**
     * The extensions that apply to each scope, in declaration order. A scope that none applies to has no entry, which
     * its readers read as an empty list.
     *
     * For each extension, a set of candidate scopes holds every scope the extension applies to, and [isApplicable]
     * tests each candidate. The candidates take the place of a test of every pair of a scope and an extension. For a
     * `for` clause of traits only, an index gives the extensible scopes that carry its rarest target trait as the
     * candidates. Every scope that carries all the target traits carries that one.
     */
    private fun precomputeApplicableExtensions(
        extensibleByTrait: Map<ResolvedTrait, List<ExtensibleScope>>,
        extensions: List<ResolvedExtension>,
    ): Map<ExtensibleScope, List<ResolvedExtension>> {
        val applicableByScope = LinkedHashMap<ExtensibleScope, MutableList<ResolvedExtension>>()
        for (ei in extensions.indices) {
            val ext = extensions[ei]
            val candidates: Collection<ExtensibleScope> = when {
                // The direct targets are the candidates; see `docs/specs/extension-targets.md` §3.1.
                directTargetsByExtension[ext]?.isNotEmpty() == true -> ext.targetScopes
                // A target trait that no extensible scope carries counts as size 0, and gives no candidate.
                ext.targetTraits.isNotEmpty() -> {
                    val rarest = ext.targetTraits.minByOrNull { extensibleByTrait[it]?.size ?: 0 }
                    if (rarest == null) emptyList() else extensibleByTrait[rarest].orEmpty()
                }
                // Not reached, since the parser requires a `for` target.
                //
                // Deliberate: an error, not every scope as a candidate. An extension with no target would have an
                // empty `targetScopes`, through which `isApplicable` admits every scope.
                else -> error("extension '${ext.qname}' has no `for` target")
            }
            for (scope in candidates) {
                if (isApplicable(ext, scope)) {
                    applicableByScope.getOrPut(scope) { ArrayList() }.add(ext)
                }
            }
        }
        return applicableByScope
    }

    /**
     * Whether [ext] applies to [scope], by the rule of `docs/specs/extension-targets.md` §2.3. It does not read
     * [ExtensibleScope.closed], and its callers pass only extensible scopes (§3.3).
     */
    private fun isApplicable(ext: ResolvedExtension, scope: ExtensibleScope): Boolean {
        // Deliberate: a loop over `targetTraitArray`, not over the set `targetTraits`, so that it allocates no
        // iterator. The build runs this test for each candidate pair of an extension and a scope, at most the product
        // of their counts. `in scopeTraits` is a lookup in a set of traits, which compare by identity, and allocates
        // nothing.
        val tt = ext.targetTraitArray
        val scopeTraits = scope.traits
        for (i in tt.indices) {
            if (tt[i] !in scopeTraits) return false
        }
        return ext.targetScopes.isEmpty() || scope in ext.targetScopes
    }

    /**
     * The scopes of [scopes] that carry each trait, in the order of [scopes]. A scope carries each of its traits once,
     * so it is at most once in each list.
     */
    private fun buildTraitToScopes(
        scopes: List<ExtensibleScope>,
    ): Map<ResolvedTrait, List<ExtensibleScope>> {
        val traitToScopes = HashMap<ResolvedTrait, MutableList<ExtensibleScope>>()
        for (si in scopes.indices) {
            val scope = scopes[si]
            for (trait in scope.traits) {
                traitToScopes.getOrPut(trait) { ArrayList() }.add(scope)
            }
        }
        return traitToScopes
    }

    /**
     * Fills [ResolvedExtension.targetScopes] of each of [extensions], binding the qnames of [directTargetsByExtension]
     * to their scopes (`docs/specs/extension-targets.md` §3.2). It does not unite the named bodies and the carriers of
     * the traits (§2.3).
     *
     * The trait-derived scopes come from [extensibleByTrait], so they hold no closed scope (§3.3). They are in the
     * order of the extensible scopes for one target trait, and in groups by trait for several.
     * [SchemaRegistry.applicabilityFailureReason] lists them in this order within each kind of scope.
     */
    private fun populateExtensionTargetScopes(
        extensibleByTrait: Map<ResolvedTrait, List<ExtensibleScope>>,
        extensions: List<ResolvedExtension>,
    ) {
        for (ei in extensions.indices) {
            val ext = extensions[ei]
            val direct = directTargetsByExtension[ext].orEmpty()
            ext.targetScopes = if (direct.isNotEmpty()) {
                val scopes = LinkedHashSet<ExtensibleScope>(direct.size)
                for (qname in direct) scopes += directTargetScope(qname)
                scopes
            } else {
                val scopes = LinkedHashSet<ExtensibleScope>()
                for (trait in ext.targetTraits) {
                    extensibleByTrait[trait]?.let { scopes.addAll(it) }
                }
                scopes
            }
        }
    }

    /**
     * The scope of the direct target [qname]. [resolveExtensionTargetRef] found [qname] among the roots, the records or
     * the extension declarations. Each of them is in one of these three tables by now, so a miss is a bug of the
     * builder.
     */
    private fun directTargetScope(qname: QName): ExtensibleScope =
        resolvedRoots[qname]
            ?: recordStubs[qname]
            ?: resolvedExtensions[qname]
            ?: error("direct extension target '$qname' resolved to no scope")

    /**
     * Whether no extension that applies to a scope has a block name that is a property of the scope
     * (`docs/specs/extension-targets.md` §3.4). Records the error at the first conflict in registry order otherwise.
     * [applicableByScope] holds the extensions before step 10 of [build] removes the colliding ones (§3.4).
     */
    private fun checkExtensionPropertyConflicts(
        extensibleScopes: List<ExtensibleScope>,
        applicableByScope: Map<ExtensibleScope, List<ResolvedExtension>>,
    ): Boolean {
        for (si in extensibleScopes.indices) {
            val scope = extensibleScopes[si]
            val applicable = applicableByScope[scope] ?: continue
            val propertyNames = scope.declaredProperties.mapTo(HashSet()) { it.name }
            for (ei in applicable.indices) {
                val ext = applicable[ei]
                if (ext.blockName in propertyNames) {
                    setError(
                        EvalError(
                            loc = ext.declaredAt,
                            documentName = ext.declaredIn,
                            message = "extension '${ext.qname.last}' blockName '${ext.blockName}' conflicts with property '${ext.blockName}' on ${scope.kindLabel} '${scope.qname.last}'",
                        )
                    )
                    return false
                }
            }
        }
        return true
    }
    // endregion

    // region Trait reference resolution
    private fun resolveTraitRefs(refs: List<TypeRef>, ctx: ResolutionContext): List<ResolvedTrait>? {
        val out = ArrayList<ResolvedTrait>(refs.size)
        for (i in refs.indices) out += resolveTraitRef(refs[i], ctx) ?: return null
        return out
    }

    private fun resolveTraitRef(expr: TypeRef, ctx: ResolutionContext): ResolvedTrait? {
        val match = lookupQNameWithContext(expr, ctx, TRAIT_REF) ?: return null
        traitStubs[match]?.let { return it }
        setError(
            EvalError(
                loc = expr.loc,
                endLoc = expr.endLoc,
                documentName = ctx.documentName,
                message = "'${match.last}' is not a trait",
            )
        )
        return null
    }
    // endregion

    // region Property and type expression resolution
    private fun resolvePropertyList(
        propertyDecls: List<PropertyDecl>,
        ctx: ResolutionContext,
        ownerKind: String,
        ownerName: String,
    ): List<ResolvedProperty>? {
        val seenLocs = HashMap<String, Int>()
        for (i in propertyDecls.indices) {
            val propDecl = propertyDecls[i]
            val name = propDecl.name.name
            val previousLoc = seenLocs[name]
            if (previousLoc != null) {
                val sm = sourceMaps[ctx.documentName] ?: error("missing source map for ${ctx.documentName}")
                val prevPos = sm.resolve(previousLoc)
                setError(
                    EvalError(
                        loc = propDecl.loc,
                        endLoc = propDecl.endLoc,
                        documentName = ctx.documentName,
                        message = "duplicate property '$name' in $ownerKind '$ownerName'; first declared at ${locationPrefix(ctx.documentName, prevPos)}",
                    )
                )
                return null
            }
            seenLocs[name] = propDecl.loc
        }

        val out = ArrayList<ResolvedProperty>(propertyDecls.size)
        for (i in propertyDecls.indices) {
            val propDecl = propertyDecls[i]
            val resolvedType = resolveType(propDecl.type, ctx) ?: return null

            // The two shapes of a quotation slot (`docs/specs/defaults-as-typed-data.md` §3.3,
            // `docs/specs/presets-spec.md` §2). A union branch never reaches this check, since the aliases resolve
            // before any property and `checkNoDefaultRuleBranch` rejects a branch that carries `default`. This check
            // does not reach a transparent alias of another shape that no property uses, which builds.
            // `checkNoDefaultRuleCarrier` checks which declarations hold a slot, after the build merges in the trait
            // properties.
            val isDefaultRuleList = resolvedType is ResolvedList && resolvedType.element === ResolvedDefaultRule
            val isDefaultRuleStringMap = resolvedType is ResolvedMap &&
                resolvedType.value === ResolvedDefaultRule &&
                (resolvedType.key as? ResolvedPrimitive)?.kind == PrimitiveKind.String
            if (resolvedType.containsDefaultRule() && !isDefaultRuleList && !isDefaultRuleStringMap) {
                setError(
                    EvalError(
                        loc = propDecl.type.loc,
                        endLoc = propDecl.type.endLoc,
                        documentName = ctx.documentName,
                        message = "'default' may only be used as the element type of a list ('[default]') or the " +
                            "value type of a String-keyed map ('[String: default]'); found '${renderTypeName(resolvedType)}'",
                    )
                )
                return null
            }

            val default = propDecl.default
            if (default != null && !defaultMatchesType(default, resolvedType)) {
                setError(
                    EvalError(
                        loc = default.loc,
                        endLoc = default.endLoc,
                        documentName = ctx.documentName,
                        message = "default value of type ${default.primitiveKind.name} does not match declared type ${renderTypeName(resolvedType)}",
                    )
                )
                return null
            }
            // A default that violates the predicate of its refinement type is an error of the schema, at the build, and
            // not of each configuration. A refinement that is a union branch counts too. `DefaultLiteral.bind` selects
            // it only when the predicate holds. No other branch accepts a literal of its kind
            // (`docs/specs/union-branches.md` §2.1).
            if (default != null && DefaultLiteral.bind(default, resolvedType) == null) {
                val violated = DefaultLiteral.firstKindCompatibleRefinement(default, resolvedType)
                if (violated != null) {
                    val effective = DefaultLiteral.effective(default)
                    val suggestions = RefinementChecker.suggestionNames(effective, violated.predicate)
                    setError(
                        EvalError(
                            loc = default.loc,
                            endLoc = default.endLoc,
                            documentName = ctx.documentName,
                            message = RefinementChecker.violationMessage(effective, violated, headline = "default value"),
                            code = if (suggestions.isNotEmpty()) DiagnosticCodes.C_DID_YOU_MEAN else null,
                            data = if (suggestions.isNotEmpty()) DiagnosticData.Suggestions(suggestions) else null,
                        )
                    )
                    return null
                }
            }

            out += ResolvedProperty(
                name = propDecl.name.name,
                type = resolvedType,
                optional = propDecl.optional,
                default = propDecl.default,
                declaredAt = propDecl.loc,
                declaredIn = ctx.documentName,
            )
        }
        return out
    }

    private fun defaultMatchesType(literal: LiteralValue, type: ResolvedType): Boolean =
        DefaultLiteral.kindMatches(literal, type)

    private fun resolveType(expr: TypeExpr, ctx: ResolutionContext): ResolvedType? {
        return when (expr) {
            is PrimitiveType -> ResolvedPrimitive(expr.kind.resolved)
            is ListType -> {
                val element = resolveType(expr.element, ctx) ?: return null
                ResolvedList(element)
            }
            is MapType -> {
                // A key written as a name draws its suggestions from the aliases only (see `MAP_KEY_REF`).
                val keyExpr = expr.key
                val key = (
                    if (keyExpr is TypeRef) resolveTypeRef(keyExpr, ctx, MAP_KEY_REF)
                    else resolveType(keyExpr, ctx)
                    ) ?: return null
                if (!checkMapKeyType(key, keyExpr, ctx)) return null
                val value = resolveType(expr.value, ctx) ?: return null
                ResolvedMap(key, value)
            }
            is UnionType -> resolveUnionType(expr, ctx)
            is TypeRef -> resolveTypeRef(expr, ctx)
            is RefinedType -> resolveRefinedType(expr, ctx)
        }
    }

    /**
     * Whether [key], the key type of a map, is a primitive or a refinement of one (`docs/specs/map-key-types.md` §1).
     * Records the error at [keyExpr] otherwise. Only [resolveType] resolves map types, so this check covers a map type
     * at every position. The evaluator does not check the key type again (§2.3).
     *
     * Deliberate: an R-class error, not a key type that builds and fails at an evaluation with a `ClassCastException`
     * and no location (§2.2). The places that read a key as a primitive are in §3.
     *
     * A key of type `default` passes here, for the shape check of [resolvePropertyList] to report (§4).
     *
     * TODO: Support a record, a list and a map as a map key (§6). Today such a key type is an R-class error here.
     */
    private fun checkMapKeyType(key: ResolvedType, keyExpr: TypeExpr, ctx: ResolutionContext): Boolean {
        if (key is ResolvedPrimitive || key is ResolvedRefinement || key === ResolvedDefaultRule) return true
        setError(
            EvalError(
                loc = keyExpr.loc,
                endLoc = keyExpr.endLoc,
                documentName = ctx.documentName,
                message = "map key type '${renderTypeName(key)}' is not supported: a map key must be a " +
                    "primitive type (Bool, Int, Float, String, Symbol) or a refinement of one",
            )
        )
        return false
    }
    // endregion

    // region Refinement types
    /**
     * The refinement [expr], named [ANONYMOUS_ALIAS_NAME]. Null after recording the error when its base does not
     * resolve to a primitive, or when its predicate does not fit the base.
     */
    private fun resolveRefinedType(expr: RefinedType, ctx: ResolutionContext): ResolvedRefinement? {
        // A base written as a name draws its suggestions from the aliases only (see `REFINEMENT_BASE_REF`).
        val baseExpr = expr.base
        val base = (
            if (baseExpr is TypeRef) resolveTypeRef(baseExpr, ctx, REFINEMENT_BASE_REF)
            else resolveType(baseExpr, ctx)
            ) ?: return null
        val basePrimitive = when (base) {
            is ResolvedPrimitive -> base
            is ResolvedRefinement -> {
                setError(EvalError(
                    loc = expr.base.loc, endLoc = expr.base.endLoc,
                    documentName = ctx.documentName,
                    message = "refinement of a refinement type is not supported (base type '${renderTypeName(base)}' is itself a refinement)",
                ))
                return null
            }
            else -> {
                setError(EvalError(
                    loc = expr.base.loc, endLoc = expr.base.endLoc,
                    documentName = ctx.documentName,
                    message = "refinement base must be a primitive type (got '${renderTypeName(base)}')",
                ))
                return null
            }
        }
        val predicate = resolvePredicate(expr.predicate, basePrimitive, ctx) ?: return null
        return ResolvedRefinement(
            aliasName = ANONYMOUS_ALIAS_NAME,
            base = basePrimitive,
            predicate = predicate,
        )
    }

    private fun resolvePredicate(
        ast: Predicate,
        base: ResolvedPrimitive,
        ctx: ResolutionContext,
    ): ResolvedPredicate? = when (ast) {
        is ComparisonPredicate -> resolveComparisonPredicate(ast, base, ctx)
        is RangeMembershipPredicate -> resolveRangeMembershipPredicate(ast, base, ctx)
        is SetMembershipPredicate -> resolveSetMembershipPredicate(ast, base, ctx)
        is MatchesPredicate -> resolveMatchesPredicate(ast, base, ctx)
    }

    private fun resolveComparisonPredicate(
        ast: ComparisonPredicate,
        base: ResolvedPrimitive,
        ctx: ResolutionContext,
    ): ResolvedComparison? {
        val expectedKind = expectedSubjectKind(ast.subject, base, ast.loc, ast.endLoc, ctx) ?: return null
        if (ast.value.primitiveKind != expectedKind) {
            setError(EvalError(
                loc = ast.value.loc, endLoc = ast.value.endLoc,
                documentName = ctx.documentName,
                message = "comparison literal type mismatch: expected ${expectedKind.name}, got ${ast.value.primitiveKind.name}",
            ))
            return null
        }
        return ResolvedComparison(
            subject = ast.subject.toResolved(),
            op = ast.op.toResolved(),
            value = ast.value.toResolved(),
        )
    }

    private fun resolveRangeMembershipPredicate(
        ast: RangeMembershipPredicate,
        base: ResolvedPrimitive,
        ctx: ResolutionContext,
    ): ResolvedRangeMembership? {
        val expectedKind = expectedSubjectKind(ast.subject, base, ast.loc, ast.endLoc, ctx) ?: return null
        if (expectedKind != PrimitiveKind.Int && expectedKind != PrimitiveKind.Float) {
            setError(EvalError(
                loc = ast.loc, endLoc = ast.endLoc,
                documentName = ctx.documentName,
                message = "range membership requires Int or Float subject (got ${expectedKind.name})",
            ))
            return null
        }
        if (ast.lo.primitiveKind != expectedKind || ast.hi.primitiveKind != expectedKind) {
            setError(EvalError(
                loc = ast.loc, endLoc = ast.endLoc,
                documentName = ctx.documentName,
                message = "range bounds must be ${expectedKind.name} literals",
            ))
            return null
        }
        // TODO: Reject an empty `Float` range too. Today this check compares only `IntLiteral` bounds, so
        // `Float where it in 2.0..1.0` builds, while `Int where it in 2..1` is an R-class error.
        val loInt = (ast.lo as? IntLiteral)?.value
        val hiInt = (ast.hi as? IntLiteral)?.value
        if (loInt != null && hiInt != null && loInt > hiInt) {
            setError(EvalError(
                loc = ast.loc, endLoc = ast.endLoc,
                documentName = ctx.documentName,
                message = "range lower bound ($loInt) must not exceed upper bound ($hiInt)",
            ))
            return null
        }
        return ResolvedRangeMembership(
            subject = ast.subject.toResolved(),
            lo = ast.lo.toResolved(),
            hi = ast.hi.toResolved(),
        )
    }

    private fun resolveSetMembershipPredicate(
        ast: SetMembershipPredicate,
        base: ResolvedPrimitive,
        ctx: ResolutionContext,
    ): ResolvedSetMembership? {
        for (i in ast.values.indices) {
            val v = ast.values[i]
            if (v.primitiveKind != base.kind) {
                setError(EvalError(
                    loc = v.loc, endLoc = v.endLoc,
                    documentName = ctx.documentName,
                    message = "set value type mismatch: expected ${base.kind.name}, got ${v.primitiveKind.name}",
                ))
                return null
            }
        }
        return ResolvedSetMembership(values = ast.values.map { it.toResolved() })
    }

    private fun resolveMatchesPredicate(
        ast: MatchesPredicate,
        base: ResolvedPrimitive,
        ctx: ResolutionContext,
    ): ResolvedMatches? {
        if (base.kind != PrimitiveKind.String) {
            setError(EvalError(
                loc = ast.loc, endLoc = ast.endLoc,
                documentName = ctx.documentName,
                message = "'matches' is only valid on String values (base is ${base.kind.name})",
            ))
            return null
        }
        try {
            Regex(ast.pattern.value)
        } catch (e: Throwable) {
            // Deliberate: `Throwable`, not `IllegalArgumentException`. On Kotlin/JS, the constructor of `Regex` lets
            // the `SyntaxError` of the JavaScript `RegExp` through.
            setError(EvalError(
                loc = ast.pattern.loc, endLoc = ast.pattern.endLoc,
                documentName = ctx.documentName,
                message = "invalid regex pattern: ${regexErrorDescription(e)}",
            ))
            return null
        }
        // The lint runs at the build and not during an evaluation (`docs/specs/schema-registry.md` §6.2).
        SafeRegexLint.problem(ast.pattern.value)?.let { reason ->
            setError(EvalError(
                loc = ast.pattern.loc, endLoc = ast.pattern.endLoc,
                documentName = ctx.documentName,
                message = "refinement pattern '${ast.pattern.value}' is rejected as potentially " +
                    "catastrophic-backtracking (ReDoS): $reason",
            ))
            return null
        }
        return ResolvedMatches(pattern = ast.pattern.value)
    }

    private fun expectedSubjectKind(
        subject: PredicateSubject,
        base: ResolvedPrimitive,
        loc: Int,
        endLoc: Int,
        ctx: ResolutionContext,
    ): PrimitiveKind? = when (subject) {
        PredicateSubject.Value -> base.kind
        PredicateSubject.Length -> {
            if (base.kind != PrimitiveKind.String) {
                setError(EvalError(
                    loc = loc, endLoc = endLoc,
                    documentName = ctx.documentName,
                    message = "'length' is only valid on String values (base is ${base.kind.name})",
                ))
                null
            } else PrimitiveKind.Int
        }
    }

    private fun PredicateSubject.toResolved(): ResolvedPredicateSubject = when (this) {
        PredicateSubject.Value -> ResolvedPredicateSubject.Value
        PredicateSubject.Length -> ResolvedPredicateSubject.Length
    }

    private fun ComparisonOp.toResolved(): ResolvedComparisonOp = when (this) {
        ComparisonOp.EQ -> ResolvedComparisonOp.EQ
        ComparisonOp.NEQ -> ResolvedComparisonOp.NEQ
        ComparisonOp.LT -> ResolvedComparisonOp.LT
        ComparisonOp.LE -> ResolvedComparisonOp.LE
        ComparisonOp.GT -> ResolvedComparisonOp.GT
        ComparisonOp.GE -> ResolvedComparisonOp.GE
    }

    private fun LiteralValue.toResolved(): ResolvedLiteral = when (this) {
        is BoolLiteral -> ResolvedBoolLiteral(value)
        is IntLiteral -> ResolvedIntLiteral(value)
        is FloatLiteral -> ResolvedFloatLiteral(value)
        is StringLiteral -> ResolvedStringLiteral(value)
        is SymbolLiteral -> ResolvedSymbolLiteral(value)
    }
    // endregion

    // region Union types
    private fun resolveUnionType(expr: UnionType, ctx: ResolutionContext): ResolvedType? {
        val branches = ArrayList<ResolvedType>()
        val branchDocs = ArrayList<List<xdl.schema.ast.DocComment>>()
        // Parallel to `branches`, for `checkBranchDistinctness`. `branchOrigins` holds the index of the declared branch
        // each branch came from, where `checkBranchDistinctness` reports a collision. `branchVia` holds the alias a
        // branch came through when it renders under another name than its written one. That alias is the union that
        // this function flattened the branch out of, or the transparent alias `viaNameFor` finds. It is null when the
        // branch renders under its written name, or when its written form is not a name.
        val branchOrigins = ArrayList<Int>()
        val branchVia = ArrayList<String?>()
        // Parallel too, whether each branch has had a direct occurrence (see `mergesInto`). It stays null until this
        // function flattens in the first nested union, since a merge requires a flattened occurrence. A union with no
        // nested union then allocates no list for it.
        var directFlags: MutableList<Boolean>? = null
        for (i in expr.branches.indices) {
            val branch = expr.branches[i]
            val resolved = resolveType(branch.type, ctx) ?: return null
            if (!checkNoDefaultRuleBranch(branch, resolved, ctx)) return null
            if (resolved is ResolvedUnion) {
                // This arm drops the docs of this branch (`docs/specs/union-branches.md` §1.3).
                val flags = directFlags ?: MutableList(branches.size) { true }.also { directFlags = it }
                val via = (branch.type as? TypeRef)?.name?.parts?.last()?.name ?: renderTypeName(resolved)
                val innerDocs = resolved.branchDocs
                for (k in resolved.branches.indices) {
                    val inner = resolved.branches[k]
                    if (mergesInto(branches, flags, inner, isDirect = false)) continue
                    branches += inner
                    branchDocs.add(if (innerDocs.isEmpty()) emptyList() else innerDocs[k])
                    branchOrigins.add(i)
                    branchVia.add(via)
                    flags.add(false)
                }
            } else {
                val flags = directFlags
                if (flags != null && mergesInto(branches, flags, resolved, isDirect = true)) continue
                branches += resolved
                branchDocs.add(branch.docs)
                branchOrigins.add(i)
                branchVia.add(viaNameFor(branch.type, resolved))
                flags?.add(true)
            }
        }
        if (!checkBranchDistinctness(expr, ctx, branches, branchOrigins, branchVia)) return null
        // The union keeps the docs only when a branch has a `///` comment. A union with none then holds the default,
        // empty `branchDocs`, and no list of empty lists, and equals a `ResolvedUnion` built with no docs.
        val docs = if (branchDocs.any { it.isNotEmpty() }) branchDocs else emptyList()
        return ResolvedUnion(ANONYMOUS_ALIAS_NAME, branches, docs)
    }

    /**
     * Whether the union branch [branch], which resolves to [resolved], carries no `default`, in any form
     * ([containsDefaultRule]). Records the error at the declared branch otherwise, as [checkBranchDistinctness] records
     * its errors. A flattened branch never carries `default`. The rule, and why it is a check of its own, are
     * `docs/specs/union-branches.md` §3.1.
     */
    private fun checkNoDefaultRuleBranch(
        branch: UnionBranch,
        resolved: ResolvedType,
        ctx: ResolutionContext,
    ): Boolean {
        if (!resolved.containsDefaultRule()) return true
        setError(
            EvalError(
                loc = branch.loc,
                endLoc = branch.endLoc,
                documentName = ctx.documentName,
                message = "union branch '${renderTypeName(resolved)}' is not allowed: " +
                    "'$DEFAULT_TYPE_NAME' is a quotation type with no value for a branch to be selected by; " +
                    "it may only be used as the element type of a list ('[$DEFAULT_TYPE_NAME]') or the value " +
                    "type of a String-keyed map ('[String: $DEFAULT_TYPE_NAME]'), typing a property of a " +
                    "root (directly or via a trait it carries)",
            )
        )
        return false
    }

    /**
     * Whether [type] merges into a branch of [branches], in which case the caller does not append it. Marks that branch
     * in [directFlags] when [type] is a direct occurrence ([isDirect]).
     *
     * `docs/specs/union-branches.md` §1.2 to §1.4 state what merges and what the kept branch keeps. They also state
     * why a type written twice as direct branches of one declaration does not merge. The caller appends such a type,
     * for [checkBranchDistinctness] to report. [directFlags] records, for each kept branch, whether it has had a direct
     * occurrence. A direct occurrence that merges into a flattened one marks the branch, so that the caller appends a
     * second direct occurrence.
     */
    private fun mergesInto(
        branches: List<ResolvedType>,
        directFlags: MutableList<Boolean>,
        type: ResolvedType,
        isDirect: Boolean,
    ): Boolean {
        val at = branches.indexOf(type)
        if (at < 0) return false
        if (isDirect) {
            if (directFlags[at]) return false
            directFlags[at] = true
        }
        return true
    }

    /**
     * Whether every branch of [branches] has a label that no other branch has, by shape and by name
     * (`docs/specs/union-branches.md` §2). Otherwise, records the error at the later declared branch of the first pair
     * that collides (§3). Both rules read the merged branches ([mergesInto]).
     */
    private fun checkBranchDistinctness(
        expr: UnionType,
        ctx: ResolutionContext,
        branches: List<ResolvedType>,
        branchOrigins: List<Int>,
        branchVia: List<String?>,
    ): Boolean {
        fun describe(k: Int, qualified: Boolean): String {
            val name = (if (qualified) branchDeclQName(branches[k])?.toString() else null)
                ?: renderTypeName(branches[k])
            val via = branchVia[k]
            return if (via == null) "'$name'" else "'$name' (via '$via')"
        }
        fun fail(j: Int, first: Int, clause: String, qualified: Boolean): Boolean {
            val offending = expr.branches[branchOrigins[j]]
            setError(
                EvalError(
                    loc = offending.loc,
                    endLoc = offending.endLoc,
                    documentName = ctx.documentName,
                    message = "union branch ${describe(j, qualified)} collides with " +
                        "branch ${describe(first, qualified)}: $clause",
                )
            )
            return false
        }

        val seen = HashMap<Int, Int>()
        for (j in branches.indices) {
            val type = branches[j]
            val shape = branchShapeOf(type)
            if (shape != SHAPE_NONE) {
                val first = seen.put(shape, j)
                if (first != null) return fail(j, first, collisionClause(shape), qualified = false)
            }
            // Deliberate: the label check scans the earlier branches, and builds no map from label to branch. It then
            // allocates nothing when no labels collide. The scan is quadratic in the number of branches of one union,
            // and runs once per union, at the registry build.
            val decl = branchDeclQName(type) ?: continue
            for (i in 0 until j) {
                val other = branchDeclQName(branches[i]) ?: continue
                if (other.last != decl.last) continue
                return if (other == decl) {
                    fail(j, i, "both are $decl; a union may list a type only once", qualified = false)
                } else {
                    fail(
                        j, i,
                        "both are named '${decl.last}'; a union's named branches must have distinct " +
                            "names — a value selects its branch by name",
                        qualified = true,
                    )
                }
            }
        }
        return true
    }

    /**
     * The shape of [type], the key of a shape collision. It is the ordinal of the primitive it grounds to, which is
     * itself or the base of a refinement, or [SHAPE_LIST] or [SHAPE_MAP]. A record has no shape, [SHAPE_NONE], and a
     * reference addresses it by its label ([branchDeclQName]). The three constants are negative, which no ordinal of
     * [PrimitiveKind] is. The `default` type has no shape either, but [checkNoDefaultRuleBranch] rejects such a branch
     * before this runs.
     *
     * Deliberate: an `Int`, not a value class, so that the build allocates no object for each branch of each union.
     * Nothing but a comparison reads the key.
     */
    private fun branchShapeOf(type: ResolvedType): Int = when (type) {
        is ResolvedPrimitive -> type.kind.ordinal
        is ResolvedRefinement -> type.base.kind.ordinal
        is ResolvedList -> SHAPE_LIST
        is ResolvedMap -> SHAPE_MAP
        else -> SHAPE_NONE
    }

    /**
     * The declaration of a named branch, a record or a refinement, or null for any other branch, which a reference
     * addresses by its shape. The last segment of the qname is the label of the branch (`docs/specs/union-branches.md`
     * §2.2). Two declarations with one label have two qnames, and one declaration that a union lists twice has one.
     *
     * A root or an extension is never a branch, since a type reference cannot name one.
     */
    private fun branchDeclQName(type: ResolvedType): QName? = when (type) {
        is ResolvedRecord -> type.qname
        is ResolvedRefinement -> type.aliasName
        else -> null
    }

    /** The last clause of the message of a shape collision, for the key [shape] of [branchShapeOf]. */
    private fun collisionClause(shape: Int): String = when (shape) {
        SHAPE_LIST -> "both are list types; a union may have at most one list branch"
        SHAPE_MAP -> "both are map types; a union may have at most one map branch"
        else -> "both ground to ${PrimitiveKind.entries[shape].name}; " +
            "a union may have at most one branch per primitive type"
    }

    /**
     * The name of [written], the type expression of a branch that [resolveUnionType] does not flatten, for the message
     * of a collision.
     * Null when [written] is not a name, or when the branch renders under that name.
     *
     * It is for a transparent alias. `type A = Int`, `type L = [Int]` and `type AR = R` resolve to the aliased type
     * itself, which keeps no trace of the alias ([resolveAliasByQName] names only a refinement or a union). Without it,
     * the build would report `type A = Int; type B = A; type U = A | B` as `'Int' collides with branch 'Int'`, naming
     * neither alias.
     */
    private fun viaNameFor(written: TypeExpr, resolved: ResolvedType): String? {
        if (written !is TypeRef) return null
        if (resolved !is ResolvedPrimitive && resolved !is ResolvedList &&
            resolved !is ResolvedMap && resolved !is ResolvedRecord
        ) {
            return null
        }
        val name = written.name.parts.last().name
        return if (name == renderTypeName(resolved)) null else name
    }
    // endregion

    // region Type reference resolution
    private fun resolveTypeRef(
        expr: TypeRef,
        ctx: ResolutionContext,
        accepted: RefPosition = TYPE_REF,
    ): ResolvedType? {
        // A qualified `pkg.default` names a declaration of that name.
        if (expr.name.parts.size == 1 && expr.name.parts[0].name == DEFAULT_TYPE_NAME) {
            return ResolvedDefaultRule
        }
        val match = lookupQNameWithContext(expr, ctx, accepted) ?: return null

        recordStubs[match]?.let { return it }
        if (match in aliasDecls) return resolveAliasByQName(match)
        if (match in traitStubs) {
            setError(
                EvalError(
                    loc = expr.loc,
                    endLoc = expr.endLoc,
                    documentName = ctx.documentName,
                    message = "'${match.last}' is a trait and cannot be used as a property type",
                )
            )
            return null
        }
        if (match in rootQNames) {
            setError(
                EvalError(
                    loc = expr.loc,
                    endLoc = expr.endLoc,
                    documentName = ctx.documentName,
                    message = "'${match.last}' is a root and cannot be used as a property type",
                )
            )
            return null
        }
        if (match in extensionDecls) {
            setError(
                EvalError(
                    loc = expr.loc,
                    endLoc = expr.endLoc,
                    documentName = ctx.documentName,
                    message = "'${match.last}' is an extension and cannot be used as a property type",
                )
            )
            return null
        }
        // Not reached, since `lookupQNameWithContext` returns a declared qname, and the code above matches each kind of
        // declaration.
        setError(
            EvalError(
                loc = expr.loc,
                endLoc = expr.endLoc,
                documentName = ctx.documentName,
                message = "unresolved reference '${match.last}'",
                code = DiagnosticCodes.R_UNRESOLVED_REFERENCE,
                data = DiagnosticData.UnresolvedReference(match.last),
            )
        )
        return null
    }
    // endregion

    // region Name resolution
    /**
     * A kind of declaration that a reference position may suggest for an unresolved name. The lookup itself reads every
     * kind ([existsAsAnyKind]). A position only selects the suggestions for an unresolved name
     * (`docs/specs/schema-registry.md` §5.2).
     */
    private enum class RefKind { RECORD, TRAIT, ALIAS, ROOT, EXTENSION }

    /**
     * A reference position: the [kinds] that it draws its suggestions from, and whether a closed declaration is among
     * them.
     * It is a value of its own, so that [suggestionsFor] reads a position from its fields, not from the identity of its
     * kind set.
     *
     * [admitsClosed] is false only at an extension's `for` target (`docs/specs/schema-registry.md` §5.2).
     */
    private class RefPosition(val kinds: Set<RefKind>, val admitsClosed: Boolean = true)

    /** The reference positions [lookupQNameWithContext] serves. */
    private companion object {
        val TRAIT_REF = RefPosition(setOf(RefKind.TRAIT))

        /**
         * An extension's `for` target: every kind but a type alias, which [resolveExtensionTargetRef] rejects with a
         * message of its own, and no closed declaration.
         */
        val EXTENSION_TARGET_REF = RefPosition(
            setOf(RefKind.TRAIT, RefKind.ROOT, RefKind.EXTENSION, RefKind.RECORD),
            admitsClosed = false,
        )

        /**
         * A type at a position other than a refinement base and a map key, such as a property type or a union branch.
         * It is a record or a type alias (`docs/specs/schema-registry.md` §5.2).
         */
        val TYPE_REF = RefPosition(setOf(RefKind.RECORD, RefKind.ALIAS))

        /**
         * A refinement base, in [resolveRefinedType], where the build suggests only a type alias
         * (`docs/specs/schema-registry.md` §5.2).
         */
        val REFINEMENT_BASE_REF = RefPosition(setOf(RefKind.ALIAS))

        /**
         * A map key, which [checkMapKeyType] checks, where the build suggests only a type alias
         * (`docs/specs/schema-registry.md` §5.2).
         *
         * Deliberate: a position of its own, although its kinds are those of [REFINEMENT_BASE_REF] (§5.2).
         */
        val MAP_KEY_REF = RefPosition(setOf(RefKind.ALIAS))
    }

    /**
     * The suggestions for [written], a reference at position [accepted] in the document of [ctx] that does not resolve,
     * by the rules of `docs/specs/schema-registry.md` §5.2. It scans every declaration, and runs only after an error of
     * the build.
     *
     * Deliberate: it scores the simple names, not the qualified names (§5.2).
     *
     * Deliberate: a wrong package gets no suggestion (§5.2).
     *
     * TODO: Leave out a candidate that resolves to another declaration when the author writes it. Today
     * `resolvesUnqualified` tests only that the simple name resolves. For example, the suggestions include a trait
     * `Foo` that hides an imported record `q.Foo` at a property type, where the build refuses it.
     */
    private fun suggestionsFor(
        written: List<String>,
        ctx: ResolutionContext,
        accepted: RefPosition,
    ): List<String> {
        val multiPart = written.size > 1
        val prefix = written.dropLast(1)
        val pool = LinkedHashSet<String>()
        fun offer(qname: QName) {
            val pkg = qname.parts.dropLast(1)
            if (multiPart) {
                if (pkg == prefix) pool += qname.last
            } else {
                if ((pkg == ctx.pkg || pkg in ctx.imports) && resolvesUnqualified(qname.last, ctx)) {
                    pool += qname.last
                }
            }
        }
        if (RefKind.RECORD in accepted.kinds) {
            for ((qname, record) in recordStubs) if (accepted.admitsClosed || !record.closed) offer(qname)
        }
        if (RefKind.TRAIT in accepted.kinds) {
            for ((qname, trait) in traitStubs) if (accepted.admitsClosed || !trait.closed) offer(qname)
        }
        if (RefKind.ALIAS in accepted.kinds) aliasDecls.keys.forEach(::offer)
        if (RefKind.ROOT in accepted.kinds) {
            // The build resolves the roots before the first `for` clause, the only position that suggests roots. This
            // loop would suggest a root with no entry in `resolvedRoots`.
            for (qname in rootQNames) if (accepted.admitsClosed || resolvedRoots[qname]?.closed != true) offer(qname)
        }
        if (RefKind.EXTENSION in accepted.kinds) {
            // This loop reads the `closed` flag from the declaration, not from the resolved extension. The extensions
            // resolve in declaration order, and the later ones are not resolved yet when a `for` clause draws this
            // pool.
            for ((qname, entry) in extensionDecls) if (accepted.admitsClosed || !entry.decl.closed) offer(qname)
        }
        val names = DidYouMean.suggestNames(written.last(), pool)
        return if (multiPart) names.map { (prefix + it).joinToString(".") } else names
    }

    /**
     * Whether [simpleName] resolves from [ctx], by the rule of [lookupQNameWithContext]: in its own package, or else in
     * only one imported package. It reads every kind, as the lookup does, since a declaration of any kind in a
     * second imported package makes the name ambiguous.
     */
    private fun resolvesUnqualified(simpleName: String, ctx: ResolutionContext): Boolean {
        if (existsAsAnyKind(QName(ctx.pkg + simpleName))) return true
        return ctx.imports.count { existsAsAnyKind(QName(it + simpleName)) } == 1
    }

    /**
     * The `unresolved reference` error at [expr], whose [DiagnosticData.UnresolvedReference] carries [suggestions].
     */
    private fun unresolvedReferenceError(
        expr: TypeRef,
        ctx: ResolutionContext,
        written: String,
        suggestions: List<String>,
    ): EvalError = EvalError(
        loc = expr.loc,
        endLoc = expr.endLoc,
        documentName = ctx.documentName,
        message = "unresolved reference '$written'" + (DidYouMean.formatSuffix(suggestions) ?: ""),
        code = DiagnosticCodes.R_UNRESOLVED_REFERENCE,
        data = DiagnosticData.UnresolvedReference(written, suggestions),
    )

    /**
     * The qname of the declaration that [expr] names, or null after recording the error when it names none or is
     * ambiguous. The rule is that of `README.md`, "Packages". [accepted] is the position of the reference
     * ([RefPosition]), which only selects the suggestions for a name that does not resolve.
     */
    private fun lookupQNameWithContext(
        expr: TypeRef,
        ctx: ResolutionContext,
        accepted: RefPosition,
    ): QName? {
        val parts = expr.name.parts.map { it.name }
        if (parts.size > 1) {
            val absolute = QName(parts)
            if (existsAsAnyKind(absolute)) return absolute
            val dotted = parts.joinToString(".")
            setError(unresolvedReferenceError(expr, ctx, dotted, suggestionsFor(parts, ctx, accepted)))
            return null
        }

        val simpleName = parts[0]

        val currentQName = QName(ctx.pkg + simpleName)
        if (existsAsAnyKind(currentQName)) return currentQName

        val importMatches = ctx.imports.mapNotNull { importPkg ->
            QName(importPkg + simpleName).takeIf { existsAsAnyKind(it) }
        }
        return when (importMatches.size) {
            1 -> importMatches[0]
            0 -> {
                setError(unresolvedReferenceError(expr, ctx, simpleName, suggestionsFor(parts, ctx, accepted)))
                null
            }
            else -> {
                val packages = importMatches.joinToString(", ") {
                    "'${it.parts.dropLast(1).joinToString(".")}'"
                }
                setError(
                    EvalError(
                        loc = expr.loc,
                        endLoc = expr.endLoc,
                        documentName = ctx.documentName,
                        message = "ambiguous reference '$simpleName'; defined in $packages",
                    )
                )
                null
            }
        }
    }

    /**
     * Whether a declaration of any kind has the qname [qname]. The kinds share one namespace in a package, as
     * [collectSymbols] requires (`docs/specs/schema-registry.md` §4.1, and `docs/specs/extension-targets.md` §2.2 for
     * the declared name of an extension).
     */
    private fun existsAsAnyKind(qname: QName): Boolean =
        qname in recordStubs ||
            qname in traitStubs ||
            qname in aliasDecls ||
            qname in rootQNames ||
            qname in extensionDecls
    // endregion

    // region Collision warnings
    /**
     * The warning that [exts], which apply to [scope], all declare [blockName], at the first of them in the order of
     * [sortedByDeclarationSite].
     */
    private fun buildCollisionWarning(
        blockName: String,
        exts: List<ResolvedExtension>,
        scope: ExtensibleScope,
    ): RegistryWarning {
        val sorted = exts.sortedByDeclarationSite()
        val first = sorted.first()
        val quantifier = if (sorted.size == 2) "both" else "all"
        val nameList = oxfordList(sorted.map { "'${it.qname.last}'" })
        val locList = sorted.drop(1).joinToString(", ") { it.formatLocation(sourceMaps) }
        val scopeLabel = "${scope.kindLabel} '${scope.qname.last}'"
        return RegistryWarning(
            loc = first.declaredAt,
            documentName = first.declaredIn,
            message = "in $scopeLabel: extensions $nameList (declared at $locList) $quantifier declare block name '$blockName'; $quantifier will be unusable in this scope until renamed",
        )
    }
    // endregion

}

private const val SHAPE_NONE = -1
private const val SHAPE_LIST = -2
private const val SHAPE_MAP = -3

/** The name of a refinement or a union until [RegistryBuilder.resolveAliasByQName] gives it the qname of its alias. */
private val ANONYMOUS_ALIAS_NAME = QName(listOf("<anonymous>"))

/**
 * The description of the regex compile failure [e], on one line. On the JVM, [Regex] throws a `PatternSyntaxException`,
 * whose message is the description, then ` near index N` when it has an index, and the pattern on more lines.
 */
private fun regexErrorDescription(e: Throwable): String =
    (e.message?.lineSequence()?.firstOrNull() ?: "unknown error").substringBefore(" near index")
