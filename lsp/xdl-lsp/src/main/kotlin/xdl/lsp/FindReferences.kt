package xdl.lsp

import org.eclipse.lsp4j.Location
import xdl.data.ast.ConfigFile
import xdl.data.ast.NamedBlock
import xdl.data.ast.QualifiedName as ConfigQualifiedName
import xdl.eval.EffectiveDefinition
import xdl.eval.ScopeKey
import xdl.eval.SchemaRegistry
import xdl.eval.TraitMembers
import xdl.text.SourceMap

/**
 * The `textDocument/references` of the language server, across files. It resolves the cursor to a [RefTarget]. It then
 * walks every schema and every configuration that its caller passes, open or on disk, for the occurrences of that
 * target.
 *
 * In a configuration, a root, a record and an extension match by the resolved type of a node of the effective tree
 * ([ResolvedRefs]). For example, a property with a primitive value that has the name of an extension is not an
 * activation.
 *
 * A single-part type reference of a schema resolves by [SchemaIndex.resolveFromFile], whose fallback by simple name
 * gives nothing for a simple name that several packages declare. Today the fallback resolves such a name when another
 * kind declares it once (the `TODO` of [SchemaIndex.findAnyBySimpleName]).
 *
 * A preset is not a [RefTarget], and the coordinator resolves it ([PresetSupport.resolveAt]) before it calls this
 * object.
 */
internal object FindReferences {

    /**
     * The target of [cursor] in the document [uri]. [cachedFound] is the result of [EffectiveValueFinder.find] at
     * [cursor], or null with no cached tree. The caller passes it, since it reads the same node for its fan-out.
     * [docRefs] resolves the `///` references of the document, so that a cursor in one gives the target that it names
     * (`docs/specs/xdls-doc-references.md` §5). [xdlRole] is the plugin-descriptor role of the document, if it has one
     * ([AstWalk.ruleListsOf]).
     *
     * Deliberate: [docRefs] has no default value, since a caller that left it out would report too few references.
     */
    fun targetAt(
        uri: String,
        cursor: Int,
        registry: SchemaRegistry,
        index: SchemaIndex,
        schemas: List<ParsedSchema>,
        xdlFile: ConfigFile?,
        xdlSourceMap: SourceMap?,
        xdlRole: DescriptorRole?,
        cachedFound: FoundNode?,
        docRefs: DocReferenceIndex,
    ): RefTarget? {
        if (uri.endsWith(".xdls")) {
            val ps = schemas.firstOrNull { it.uri == uri } ?: return null
            val element = SchemaNamedElementFinder.find(ps.file, cursor, ps.sourceMap, docRefs.of(ps)) ?: return null
            return CursorTarget.schemaHit(element, ps.file, index, cursor, ps.sourceMap)?.target
        }
        if (uri.endsWith(".xdl")) {
            if (xdlFile == null || xdlSourceMap == null) return null
            // A rule head names a declaration as its slot reads it, which `CursorTarget` does not resolve. A cursor in
            // a rule then resolves on the AST first.
            ruleTargetAt(xdlFile, cursor, registry, xdlRole)?.let { return it }
            // The effective tree comes before the text, since its resolved types settle the branch of a union and the
            // extensions that a trait makes applicable. A reading of the text settles neither.
            if (cachedFound != null) {
                CursorTarget.foundHit(cachedFound, xdlSourceMap)?.let { return it.target }
            }
            val slots = RuleSlots.of(xdlFile, registry, xdlRole)
            val element = NamedElementFinder.find(xdlFile, cursor, xdlSourceMap, slots) ?: return null
            return CursorTarget.xdlHit(element, registry, index)?.target
        }
        return null
    }

    /**
     * The target of a cursor in a quoted rule, by its slot. In a `[default]` rule, it is a [RefTarget.DefaultsEntry]
     * ([defaultsTargetAt]). On the head of a preset, it is the [RefTarget.Decl] that the head names, which a rename
     * from there also keys to. A preset places no ghost, which a [RefTarget.DefaultsEntry] would key on. A cursor in
     * the body of a preset gives null, and so does a head that names no declaration, such as another preset
     * (`docs/specs/presets-spec.md` §17.3). [targetAt] then resolves the cursor on the effective tree or on the text.
     */
    private fun ruleTargetAt(
        file: ConfigFile,
        cursor: Int,
        registry: SchemaRegistry,
        role: DescriptorRole?,
    ): RefTarget? {
        val quoted = AstWalk.quotedRuleAt(file, cursor, registry, role) ?: return null
        return when (quoted.slot) {
            RuleSlot.Ambient -> defaultsTargetAt(quoted.rule, cursor, registry)
            RuleSlot.Named -> quoted.headComponentAt(cursor)?.let { quoted.resolve(it, registry) }?.declTarget()
        }
    }

    /**
     * The target of a cursor in the `[default]` [rule]. On any component of its head, it is the [ScopeKey] of the rule
     * with no property. On the name of a property of its body, it is the key with that name. It is null elsewhere in
     * the rule, and for a head that names no single scope.
     */
    private fun defaultsTargetAt(rule: NamedBlock, cursor: Int, registry: SchemaRegistry): RefTarget.DefaultsEntry? {
        val source = scopeKeyForRule(rule.head, registry) ?: return null
        if (rule.head.any { cursor in it.loc until it.endLoc }) return RefTarget.DefaultsEntry(source, null)
        val prop = rule.properties.firstOrNull { cursor in it.name.loc until it.name.endLoc }
        return prop?.let { RefTarget.DefaultsEntry(source, it.name.name) }
    }

    /**
     * The [ScopeKey] of the rule [head], resolved through [RuleHeads] as `DefaultsEntryResolver` in `:xdl-defaults`
     * resolves a head that it accepts. The key then equals the `Provenance.UserDefault.source` of the ghosts of the
     * rule.
     * It is null for an unknown or ambiguous head, a record in an intersection, or a repeated member.
     *
     * Today the key of a root is its block name. The keys of two roots that share a block name are then equal, and the
     * references of one include the other's (the `TODO` of [ScopeKey]).
     */
    private fun scopeKeyForRule(head: List<ConfigQualifiedName>, registry: SchemaRegistry): ScopeKey? =
        if (head.size == 1) {
            RuleHeads.resolveRuleHeadIdent(head[0].text, compound = false, registry)?.let(::scopeKeyOf)
        } else {
            RuleHeads.ruleHeadCompoundTraits(head.map { it.text }, registry)
                ?.let { traits -> ScopeKey.Trait(TraitMembers.of(traits.map { it.qname })) }
        }

    private fun scopeKeyOf(match: RuleHeads.RuleHeadMatch): ScopeKey = when (match) {
        is RuleHeads.RuleHeadMatch.Root -> ScopeKey.Root(match.t.blockName)
        is RuleHeads.RuleHeadMatch.Ext -> ScopeKey.Extension(match.e.blockName)
        is RuleHeads.RuleHeadMatch.Trt -> ScopeKey.Trait(TraitMembers.of(match.t.qname))
        is RuleHeads.RuleHeadMatch.Rec -> ScopeKey.Record(match.r.qname)
    }

    fun referencesTo(
        target: RefTarget,
        schemas: List<ParsedSchema>,
        openXdlDocs: List<ParsedXdl>,
        effectiveDefinitions: Map<String, EffectiveDefinition>,
        includeDeclaration: Boolean,
        registry: SchemaRegistry,
        registryFor: (ParsedXdl) -> SchemaRegistry,
        docRefs: DocReferenceIndex,
        indexFor: (ParsedSchema) -> SchemaIndex,
    ): List<Location> {
        val result = mutableListOf<Location>()
        // A resolved doc reference is a reference to its target (`docs/specs/xdls-doc-references.md` §5), by either
        // name of a declaration. The facet is then null, as in the calls of `AstWalk.declLocations` below. A doc
        // reference names declarations and properties alike.
        result += DocReferenceRefs.locations(target, facet = null, schemas = schemas, docRefs = docRefs)
        when (target) {
            is RefTarget.Decl -> {
                // Both names of the declaration, whichever the cursor is on.
                if (includeDeclaration) result += AstWalk.declLocations(target.qname, target.kind, null, schemas)
                collectSchemaTypeRefs(target, schemas, indexFor, result)
                // In a configuration, the occurrences come from the effective tree, as for `Rename`, and the rule heads
                // from the AST of the documents that have a tree.
                val query = ConfigRefQuery.Decl(target.qname, target.kind)
                val walkable = openXdlDocs.filter { it.uri in effectiveDefinitions }
                result += ResolvedRefs.collect(query, openXdlDocs, effectiveDefinitions)
                result += AstWalk.collectRuleHeadLocations(query, walkable, registryFor = registryFor)
            }
            is RefTarget.Property -> {
                if (includeDeclaration) {
                    result += AstWalk.propertyDeclLocations(target.ownerQName, target.ownerKind, target.name, schemas)
                }
                result += ResolvedRefs.collect(
                    ConfigRefQuery.Property(target.ownerQName, target.name), openXdlDocs, effectiveDefinitions,
                )
            }
            is RefTarget.DefaultsEntry -> {
                if (includeDeclaration) collectDefaultsEntryDeclLocations(target, openXdlDocs, registry, result)
                collectUserDefaultUsesInXdl(target, openXdlDocs, effectiveDefinitions, result)
            }
        }
        return result
    }

    // region Reference collection
    private fun collectSchemaTypeRefs(
        target: RefTarget.Decl,
        schemas: List<ParsedSchema>,
        indexFor: (ParsedSchema) -> SchemaIndex,
        out: MutableList<Location>,
    ) {
        // Every kind takes the walk, since a `for` clause is a reference to the declaration it names
        // (`docs/specs/extension-targets.md` §6).
        //
        // Each schema resolves against the index of its home universe; see `capturedHomeUniverses` in
        // `Coordinator`.
        for (schema in schemas) {
            val index = indexFor(schema)
            for (typeRef in AstWalk.typeRefsIn(schema.file)) {
                if (AstWalk.typeRefResolvesTo(typeRef, schema.file, target.qname, target.kind, index)) {
                    // The last segment, which a rename edits and `CursorTarget.schemaHit` prepares.
                    out += Location(schema.uri, typeRef.name.parts.last().rangeIn(schema.sourceMap))
                }
            }
        }
    }

    /**
     * Adds to [out] the sites of the `[default]` rules whose [ScopeKey] is the target's. The sites are the last segment
     * of each component of the head. When the target names a property, the site is its name in the body of the rule
     * instead.
     */
    private fun collectDefaultsEntryDeclLocations(
        target: RefTarget.DefaultsEntry,
        openXdlDocs: List<ParsedXdl>,
        registry: SchemaRegistry,
        out: MutableList<Location>,
    ) {
        for (doc in openXdlDocs) {
            for (rule in AstWalk.rulesIn(doc.file, registry, doc.descriptorRole)) {
                if (scopeKeyForRule(rule.head, registry) != target.source) continue
                if (target.property == null) {
                    rule.head.forEach { out += Location(doc.uri, it.last.rangeIn(doc.sourceMap)) }
                } else {
                    rule.properties.firstOrNull { it.name.name == target.property }
                        ?.let { out += Location(doc.uri, it.name.rangeIn(doc.sourceMap)) }
                }
            }
        }
    }

    /**
     * Adds to [out] the uses of the target's rules, each property whose provenance is the user default of the target
     * ([AstWalk.collectUserDefaultUses]). A use is at the name of the property's record, since the property is a
     * ghost.
     */
    private fun collectUserDefaultUsesInXdl(
        target: RefTarget.DefaultsEntry,
        openXdlDocs: List<ParsedXdl>,
        effectiveDefinitions: Map<String, EffectiveDefinition>,
        out: MutableList<Location>,
    ) {
        for (doc in openXdlDocs) {
            val def = effectiveDefinitions[doc.uri] ?: continue
            AstWalk.collectUserDefaultUses(def.record, target.source, target.property, doc.uri, doc.sourceMap, out)
        }
    }
    // endregion
}

/**
 * One parsed configuration that a walk across files visits. [descriptorRole] is the plugin-descriptor role of the
 * document, or null for any other document. With it, the rule reads of [AstWalk] find the rules of a descriptor under
 * a shared `plugin` block name.
 *
 * Deliberate: [descriptorRole] has no default value, so that each builder passes it.
 */
internal data class ParsedXdl(
    val uri: String,
    val file: ConfigFile,
    val sourceMap: SourceMap,
    val descriptorRole: DescriptorRole?,
)
