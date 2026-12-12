package xdl.lsp

import org.eclipse.lsp4j.Location
import xdl.data.ast.AnonymousBlock
import xdl.data.ast.Block
import xdl.data.ast.ConfigFile
import xdl.data.ast.IdentifierValue
import xdl.data.ast.ListValue
import xdl.data.ast.MapValue
import xdl.data.ast.NamedBlock
import xdl.data.ast.PropertyAssignment
import xdl.data.ast.QualifiedName as ConfigQualifiedName
import xdl.data.ast.StringValue
import xdl.data.ast.Value
import xdl.defaults.PresetTable
import xdl.eval.EffectiveAssociation
import xdl.eval.EffectiveContainerContribution
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.EffectivePoison
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveSequence
import xdl.eval.EffectiveValue
import xdl.eval.Provenance
import xdl.eval.QName
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedProperty
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRoot
import xdl.eval.ResolvedTrait
import xdl.eval.SchemaRegistry
import xdl.eval.ScopeKey
import xdl.schema.ast.ExtensionDecl
import xdl.schema.ast.Identifier
import xdl.schema.ast.ListType
import xdl.schema.ast.MapType
import xdl.schema.ast.PrimitiveType
import xdl.schema.ast.PropertyDecl
import xdl.schema.ast.QualifiedName
import xdl.schema.ast.RecordDecl
import xdl.schema.ast.SchemaFile
import xdl.schema.ast.RootDecl
import xdl.schema.ast.TopLevelDecl
import xdl.schema.ast.TraitDecl
import xdl.schema.ast.TypeAliasDecl
import xdl.schema.ast.TypeExpr
import xdl.schema.ast.TypeRef
import xdl.schema.ast.UnionType
import xdl.schema.ast.packageParts
import xdl.text.SourceMap
import java.util.IdentityHashMap

/**
 * The walks of the schema and configuration ASTs that the navigation features share. [FindReferences] and [Rename]
 * take their occurrences from these walks, so that the two differ only in their policy. The policy is which
 * occurrences count as references, and which texts a rename rewrites.
 */
internal object AstWalk {

    // region Schema declarations and type references
    inline fun forEachDecl(
        qname: QName,
        kind: DeclKind,
        schemas: List<ParsedSchema>,
        block: (ParsedSchema, TopLevelDecl) -> Unit,
    ) {
        for (schema in schemas) {
            val pkgParts = schema.file.packageParts
            for (decl in schema.file.decls) {
                val declQName = QName(pkgParts + decl.name.name)
                if (declQName == qname && SchemaDecls.kindOf(decl) == kind) {
                    block(schema, decl)
                }
            }
        }
    }

    /** Every type reference of [file], in a property type, a `with` clause, a `for` clause or a type alias. */
    fun typeRefsIn(file: SchemaFile): List<TypeRef> {
        val out = mutableListOf<TypeRef>()
        for (decl in file.decls) collectTypeRefs(decl, out)
        return out
    }

    private fun collectTypeRefs(decl: TopLevelDecl, out: MutableList<TypeRef>) {
        when (decl) {
            is RootDecl -> {
                decl.traits.forEach { out += it }
                decl.root.properties.forEach { collectTypeRefsFromType(it.type, out) }
            }
            is RecordDecl -> {
                decl.traits.forEach { out += it }
                decl.properties.forEach { collectTypeRefsFromType(it.type, out) }
            }
            is TraitDecl -> decl.properties.forEach { collectTypeRefsFromType(it.type, out) }
            is ExtensionDecl -> {
                decl.traits.forEach { out += it }
                decl.targetTraits.forEach { out += it }
                decl.root.properties.forEach { collectTypeRefsFromType(it.type, out) }
            }
            is TypeAliasDecl -> collectTypeRefsFromType(decl.type, out)
        }
    }

    private fun collectTypeRefsFromType(type: TypeExpr, out: MutableList<TypeRef>) {
        when (type) {
            is TypeRef -> out += type
            is ListType -> collectTypeRefsFromType(type.element, out)
            is MapType -> {
                collectTypeRefsFromType(type.key, out)
                collectTypeRefsFromType(type.value, out)
            }
            is UnionType -> type.branches.forEach { collectTypeRefsFromType(it.type, out) }
            is xdl.schema.ast.RefinedType -> collectTypeRefsFromType(type.base, out)
            is PrimitiveType -> {}
        }
    }

    /**
     * Whether [ref], written in [fromFile], resolves to the declaration of [qname] and [kind], with the fallback by
     * simple name of [SchemaIndex.resolveFromFile].
     */
    fun typeRefResolvesTo(
        ref: TypeRef,
        fromFile: SchemaFile,
        qname: QName,
        kind: DeclKind,
        index: SchemaIndex,
    ): Boolean {
        val resolved = resolveTypeRef(ref, fromFile, index)
        return resolved != null && resolved.qname == qname && SchemaDecls.kindOf(resolved.decl) == kind
    }

    fun resolveTypeRef(
        ref: TypeRef,
        fromFile: SchemaFile,
        index: SchemaIndex,
        useGlobalFallback: Boolean = true,
    ): IndexedDecl<TopLevelDecl>? =
        resolveWrittenName(ref.name, fromFile, index, useGlobalFallback)

    fun resolveWrittenName(
        name: QualifiedName,
        fromFile: SchemaFile,
        index: SchemaIndex,
        useGlobalFallback: Boolean = true,
    ): IndexedDecl<TopLevelDecl>? =
        index.resolveFromFile(name.parts.map { it.name }, fromFile, useGlobalFallback)
    // endregion

    // region Quoted rules
    /**
     * The rules of the `[default]` list that [body] assigns to its root. [SchemaRegistry.defaultRuleProperty] finds
     * the list, as it does for the extraction of `:xdl-defaults`, so a body whose head names no single root gives none.
     * For a plugin descriptor, [role] gives its host ([ReactionBinding.descriptorHost]), and the list is read against
     * that host whatever is written in the head.
     *
     * A `[default]` slot is a direct property of a root (`docs/specs/defaults-as-typed-data.md` §3.3). The walk then
     * reads only the properties of [body], and descends into no record or extension.
     *
     * Deliberate: [role] has no default value, so that no caller leaves it out by mistake. A caller with no role for
     * its document passes null. With a null role, the list of a plugin descriptor is read against its head as written.
     */
    fun ruleListsOf(body: NamedBlock, registry: SchemaRegistry, role: DescriptorRole?): List<NamedBlock> {
        val host = role?.let { ReactionBinding.descriptorHost(it, registry) }
        val list = registry.defaultRuleProperty(body, host)?.value as? ListValue ?: return emptyList()
        return list.elements.filterIsInstance<NamedBlock>()
    }

    fun rulesIn(file: ConfigFile, registry: SchemaRegistry, role: DescriptorRole?): List<NamedBlock> =
        file.bodies.flatMap { ruleListsOf(it, registry, role) }

    fun quotedRulesIn(file: ConfigFile, registry: SchemaRegistry, role: DescriptorRole?): List<QuotedRule> =
        file.bodies.flatMap { body ->
            ruleListsOf(body, registry, role).map { QuotedRule(it, RuleSlot.Ambient) } +
                presetEntriesOf(body, registry, role).map { QuotedRule(it.rule, RuleSlot.Named) }
        }

    fun quotedRuleAt(file: ConfigFile, cursor: Int, registry: SchemaRegistry, role: DescriptorRole?): QuotedRule? =
        quotedRulesIn(file, registry, role).firstOrNull { cursor in it.rule.loc until it.rule.endLoc }

    /**
     * One entry of a map of presets (`docs/specs/presets-spec.md` §4): the text of its key, the range of the key and
     * the rule of its value. The key is the definition site of the preset (§7). Goto returns it, and find-references
     * and rename include it.
     *
     * Deliberate: it has the shape of the public [xdl.defaults.NamedRule], which
     * [xdl.defaults.DefaultsComposer.extractPresets] gives, and does not reuse it. Its reason is not recorded. It has
     * no `doc`, which `NamedRule` has.
     */
    internal data class PresetMapEntryRef(val name: String, val keyLoc: Int, val keyEndLoc: Int, val rule: NamedBlock)

    /**
     * The entries of the map of presets that [body] assigns to its root ([SchemaRegistry.presetRuleProperty]), with
     * [role] as in [ruleListsOf]. It skips each entry that [xdl.defaults.DefaultsComposer.extractPresets] skips, and
     * the evaluation of the document reports its error.
     */
    fun presetEntriesOf(body: NamedBlock, registry: SchemaRegistry, role: DescriptorRole?): List<PresetMapEntryRef> {
        val host = role?.let { ReactionBinding.descriptorHost(it, registry) }
        val prop = registry.presetRuleProperty(body, host) ?: return emptyList()
        val map = prop.value as? MapValue ?: return emptyList()
        return map.entries.mapNotNull { entry ->
            val rule = entry.value as? NamedBlock ?: return@mapNotNull null
            when (val key = entry.key) {
                is IdentifierValue -> PresetMapEntryRef(key.name, key.loc, key.endLoc, rule)
                is StringValue -> PresetMapEntryRef(key.value, key.loc, key.endLoc, rule)
                else -> null
            }
        }
    }

    /**
     * The entry of a map of presets of [file] whose key holds [cursor], with [role] as in [ruleListsOf]. A cursor in
     * the rule of the entry gives null, since the key and not the rule is the definition site
     * (`docs/specs/presets-spec.md` §7).
     */
    fun presetEntryKeyAt(file: ConfigFile, cursor: Int, registry: SchemaRegistry, role: DescriptorRole?): PresetMapEntryRef? {
        for (body in file.bodies) {
            for (entry in presetEntriesOf(body, registry, role)) {
                if (cursor in entry.keyLoc until entry.keyEndLoc) return entry
            }
        }
        return null
    }
    // endregion

    // region Generic config-AST descent
    // Each walk takes its test as a parameter. A lookup by an exact range (`RecordPropertyInsertion`) and a lookup by a
    // cursor (`ComposeAsRefactor`) then share one descent.

    /**
     * The first block of [bodies] that [matches], a top-level body or a block nested in a value. The walk tests a
     * block before its properties, so a block that matches is found before the blocks inside it.
     */
    fun findBlock(bodies: List<NamedBlock>, matches: (Block) -> Boolean): Block? =
        bodies.firstNotNullOfOrNull { findBlockIn(it, matches) }

    private fun findBlockIn(block: Block, matches: (Block) -> Boolean): Block? {
        if (matches(block)) return block
        return block.properties.firstNotNullOfOrNull { findBlockInValue(it.value, matches) }
    }

    private fun findBlockInValue(value: Value, matches: (Block) -> Boolean): Block? = when (value) {
        is NamedBlock -> findBlockIn(value, matches)
        is AnonymousBlock -> findBlockIn(value, matches)
        is ListValue -> value.elements.firstNotNullOfOrNull { findBlockInValue(it, matches) }
        is MapValue -> value.entries.firstNotNullOfOrNull {
            findBlockInValue(it.key, matches) ?: findBlockInValue(it.value, matches)
        }
        else -> null
    }

    /**
     * The innermost property assignment of [bodies] that [matches]. The walk descends into the value of a property
     * that matches, and gives that property when nothing inside it matches. It does not descend into a property that
     * does not match, and walks the values as [findBlock] does.
     */
    fun findProperty(bodies: List<NamedBlock>, matches: (PropertyAssignment) -> Boolean): PropertyAssignment? =
        bodies.firstNotNullOfOrNull { findPropertyIn(it, matches) }

    private fun findPropertyIn(block: Block, matches: (PropertyAssignment) -> Boolean): PropertyAssignment? =
        block.properties.firstNotNullOfOrNull { prop ->
            if (!matches(prop)) null else findPropertyInValue(prop.value, matches) ?: prop
        }

    private fun findPropertyInValue(value: Value, matches: (PropertyAssignment) -> Boolean): PropertyAssignment? = when (value) {
        is NamedBlock -> findPropertyIn(value, matches)
        is AnonymousBlock -> findPropertyIn(value, matches)
        is ListValue -> value.elements.firstNotNullOfOrNull { findPropertyInValue(it, matches) }
        is MapValue -> value.entries.firstNotNullOfOrNull {
            findPropertyInValue(it.key, matches) ?: findPropertyInValue(it.value, matches)
        }
        else -> null
    }
    // endregion

    // region Rule heads
    /**
     * The location of each component of a quoted rule head of [configs] that names the declaration of [query], as the
     * range of its last segment. Each component reads as the slot of its rule reads it ([RuleSlot.resolve]).
     *
     * With [facet], it keeps only the components that spell that name of the declaration ([ruleHeadFacet]). A rename
     * then rewrites only the name it renames, so that the head of a root or an extension still resolves after it.
     * Find-references passes null, which keeps both names.
     */
    fun collectRuleHeadLocations(
        query: ConfigRefQuery,
        configs: List<ParsedXdl>,
        facet: RenameFacet? = null,
        registryFor: (ParsedXdl) -> SchemaRegistry,
    ): List<Location> {
        if (query !is ConfigRefQuery.Decl) return emptyList()
        val out = mutableListOf<Location>()
        for (doc in configs) {
            val registry = registryFor(doc)
            for (quoted in quotedRulesIn(doc.file, registry, doc.descriptorRole)) {
                for (component in quoted.rule.head) {
                    val match = quoted.resolve(component, registry)
                    if (match != null && ruleHeadMatchIs(match, query) &&
                        (facet == null || ruleHeadFacet(match, component.text) == facet)
                    ) {
                        out += Location(doc.uri, component.last.rangeIn(doc.sourceMap))
                    }
                }
            }
        }
        return out
    }

    /**
     * The name of its declaration that a rule head component spells. The head of a root or an extension spells its
     * block name when [spelling] is that block name, and its declared name otherwise. A qualified head spells the
     * declared name, since a qualified rule head names a declared qname (`docs/specs/root-block-names.md` §6.1). Every
     * other kind has only one name.
     */
    fun ruleHeadFacet(match: RuleHeads.RuleHeadMatch, spelling: String): RenameFacet = when (match) {
        is RuleHeads.RuleHeadMatch.Root -> if (spelling == match.t.blockName) RenameFacet.BlockName else RenameFacet.DeclName
        is RuleHeads.RuleHeadMatch.Ext -> if (spelling == match.e.blockName) RenameFacet.BlockName else RenameFacet.DeclName
        is RuleHeads.RuleHeadMatch.Trt, is RuleHeads.RuleHeadMatch.Rec -> RenameFacet.DeclName
    }

    private fun ruleHeadMatchIs(match: RuleHeads.RuleHeadMatch, query: ConfigRefQuery.Decl): Boolean = when (match) {
        is RuleHeads.RuleHeadMatch.Root -> query.kind == DeclKind.Root && match.t.qname == query.qname
        is RuleHeads.RuleHeadMatch.Ext -> query.kind == DeclKind.Extension && match.e.qname == query.qname
        is RuleHeads.RuleHeadMatch.Trt -> query.kind == DeclKind.Trait && match.t.qname == query.qname
        is RuleHeads.RuleHeadMatch.Rec -> query.kind == DeclKind.Record && match.r.qname == query.qname
    }
    // endregion

    // region Schema occurrences
    fun locationOf(schema: ParsedSchema, ident: Identifier): Location =
        Location(schema.uri, ident.rangeIn(schema.sourceMap))

    /**
     * The locations of the names of the declaration of [qname] and [kind] that [facet] selects.
     * [RenameFacet.DeclName] selects its declared name, and [RenameFacet.BlockName] its block name, which only a root
     * and an extension have. Null selects both, for find-references, where the cursor may be on either name.
     */
    fun declLocations(
        qname: QName,
        kind: DeclKind,
        facet: RenameFacet?,
        schemas: List<ParsedSchema>,
    ): List<Location> {
        val out = mutableListOf<Location>()
        forEachDecl(qname, kind, schemas) { schema, decl ->
            if (facet == null || facet == RenameFacet.DeclName) out += locationOf(schema, decl.name)
            if (facet == null || facet == RenameFacet.BlockName) {
                val root = when (decl) {
                    is RootDecl -> decl.root.blockName
                    is ExtensionDecl -> decl.root.blockName
                    else -> null
                }
                root?.let { out += locationOf(schema, it) }
            }
        }
        return out
    }

    /** The declaration of the property [name] in the body of [decl], and not one that a trait of [decl] supplies. */
    fun ownPropertyDecl(decl: TopLevelDecl, name: String): PropertyDecl? =
        SchemaDecls.propertiesOf(decl).firstOrNull { it.name.name == name }

    /**
     * The location of the name of the property [name] in each declaration of [ownerQName] and [ownerKind] that
     * declares it in its own body ([ownPropertyDecl]).
     */
    fun propertyDeclLocations(
        ownerQName: QName,
        ownerKind: DeclKind,
        name: String,
        schemas: List<ParsedSchema>,
    ): List<Location> {
        val out = mutableListOf<Location>()
        forEachDecl(ownerQName, ownerKind, schemas) { schema, decl ->
            val propDecl = ownPropertyDecl(decl, name) ?: return@forEachDecl
            out += locationOf(schema, propDecl.name)
        }
        return out
    }
    // endregion

    // region Uses of a user default
    /**
     * Adds to [out] one location for each property of [record] and of the records inside it whose provenance is the
     * user default of [source]. When [property] is given, only a property of that name counts. Such a property is a
     * ghost ([isGhost]), whose value range indexes the document of the default. The location is then the name of the
     * record that receives the property, or the opening `{` of an anonymous block. [preferredAnchor] replaces it with
     * the activation name, for the anonymous body of an extension activation.
     *
     * Deliberate: each record is its own anchor, and not its nearest named ancestor. Two defaulted records under one
     * ancestor, such as two `Library` values of one catalog, then stay two references, which `.distinct()` would
     * otherwise merge.
     */
    fun collectUserDefaultUses(
        record: EffectiveRecord,
        source: ScopeKey,
        property: String?,
        uri: String,
        sm: SourceMap,
        out: MutableList<Location>,
        preferredAnchor: Pair<Int, Int>? = null,
    ) {
        val here = preferredAnchor
            ?: if (record.hasWrittenName) record.nameLoc to record.nameEndLoc else record.loc to record.loc + 1
        for (prop in record.properties) {
            val prov = prop.provenance
            if (prov is Provenance.UserDefault && prov.source == source && (property == null || prop.name == property)) {
                out += Location(uri, Positions.rangeFor(here.first, here.second, sm))
            }
            walkValueForUserDefault(prop.value, source, property, uri, sm, out)
        }
        for (ext in record.activeExtensions) {
            val extAnchor = if (ext.hasWrittenName) ext.nameLoc to ext.nameEndLoc else null
            collectUserDefaultUses(ext.record, source, property, uri, sm, out, extAnchor)
        }
    }

    private fun walkValueForUserDefault(
        value: EffectiveValue,
        source: ScopeKey,
        property: String?,
        uri: String,
        sm: SourceMap,
        out: MutableList<Location>,
    ) {
        when (value) {
            is EffectiveRecord -> collectUserDefaultUses(value, source, property, uri, sm, out)
            // An element or an entry of a composed container has no user-default provenance. A record among them can
            // still hold a property that has one (`docs/specs/composable-defaults-spec.md` §8). A poisoned entry reads
            // as null, with nothing to descend into.
            is EffectiveSequence -> value.values.forEach { walkValueForUserDefault(it, source, property, uri, sm, out) }
            is EffectiveAssociation -> value.values.forEach {
                if (it != null) walkValueForUserDefault(it, source, property, uri, sm, out)
            }
            // A primitive and a poison hold no property.
            is EffectivePrimitive -> {}
            is EffectivePoison -> {}
            // The written body of a rule is not a use of a user default.
            is EffectiveDefaultsEntry -> {}
            is EffectiveContainerContribution -> {}
        }
    }
    // endregion

    // region Preset invocations
    /**
     * Adds to [out] the location of each invocation head of the preset [name] in [file]
     * (`docs/specs/presets-spec.md` §10). Find-references and rename of a preset both take their sites from it. It
     * resolves each written head as a cursor resolves one, by [NamedElementFinder.findAll] and
     * [PresetSupport.liveInvocationEntry], the schema first and then the table of presets (§6.1).
     *
     * It reads a rule head by its slot, as a cursor does ([NamedElement.RuleHeadName]). An ambient `[default]` head is
     * never an invocation. A rule spelled as a shadowed preset is then not a reference of that preset, and a rename of
     * the preset does not rewrite it. [role] is as in [ruleListsOf].
     *
     * Today an invocation nested in the body of another preset's invocation is not found at an
     * [NamedElement.AmbiguousActivationOrProperty] position (the `TODO` at [OwnerResolver.resolveContainingScope]). A
     * [NamedElement.TypedRecordName] nested the same way is found, since its lookup does not read the owner.
     *
     * Deliberate: it reads the written heads, and not the [xdl.eval.Provenance.Preset] of the effective tree. It then
     * also finds an invocation that leaves no such provenance:
     *
     * - one whose configuration overrides every property that the preset sets;
     * - one with only container ops written in its preset, which mark each composed element and no property;
     * - a poisoned one, which projects no node (§5.1 and §8).
     */
    fun collectPresetInvocationSites(
        file: ConfigFile,
        role: DescriptorRole?,
        name: String,
        uri: String,
        sm: SourceMap,
        registry: SchemaRegistry,
        index: SchemaIndex,
        table: PresetTable,
        out: MutableList<Location>,
    ) {
        if (table.isEmpty) return
        for (element in NamedElementFinder.findAll(file, sm, RuleSlots.of(file, registry, role))) {
            val entry = PresetSupport.liveInvocationEntry(element, registry, index, table) ?: continue
            if (entry.name == name) out += Location(uri, element.range)
        }
    }
    // endregion
}

// region Rule slots
/**
 * The quotation slot of a rule, which sets how its head reads. The slot is a fact of the type of the host's property,
 * `[default]` or `[String: default]`, and the AST does not show which blocks are rules. [AstWalk.quotedRulesIn] finds
 * the rules of both slots.
 */
internal enum class RuleSlot {
    /**
     * A `[default]` rule (`docs/specs/defaults-as-typed-data.md` §3.1). Its head reads in the widened namespace,
     * traits included, and a compound head reads as a trait intersection. It never reads the table of presets, since
     * an ambient rule folds with no preset resolver (`docs/specs/presets-spec.md` §17.3).
     */
    Ambient {
        override fun resolve(name: String, compound: Boolean, registry: SchemaRegistry): RuleHeads.RuleHeadMatch? =
            RuleHeads.resolveRuleHeadIdent(name, compound, registry)
    },

    /**
     * A `[String: default]` rule, a preset (`docs/specs/presets-spec.md` §4). Its head names one concrete
     * declaration, a root, an extension or a record, as `resolvePresetHead` in `:xdl-defaults` reads it. A trait or a
     * compound head then names none. A head that no schema name matches may name another preset (§17.3), which
     * [PresetSupport.liveInvocationEntry] resolves against the table, and not this slot.
     */
    Named {
        override fun resolve(name: String, compound: Boolean, registry: SchemaRegistry): RuleHeads.RuleHeadMatch? =
            if (compound) null
            else RuleHeads.ruleHeadMatchesFor(name, registry).singleOrNull()?.takeUnless { it is RuleHeads.RuleHeadMatch.Trt }
    };

    /**
     * The declaration that the head component [name] names in this slot, or null when it names none, several, or a
     * kind that this slot refuses. [compound] is whether the head has more than one component.
     */
    abstract fun resolve(name: String, compound: Boolean, registry: SchemaRegistry): RuleHeads.RuleHeadMatch?
}

/** A quoted rule of a document, with its slot. For a preset, [rule] is the value of its map entry. */
internal data class QuotedRule(val rule: NamedBlock, val slot: RuleSlot) {

    fun headComponentAt(cursor: Int): ConfigQualifiedName? = rule.head.firstOrNull { cursor in it.loc until it.endLoc }

    fun resolve(component: ConfigQualifiedName, registry: SchemaRegistry): RuleHeads.RuleHeadMatch? =
        slot.resolve(component.text, compound = rule.head.size > 1, registry)
}

/**
 * The quoted rules of one document, by identity, with their slots. [NamedElementFinder] reads them to give a rule head
 * its slot, where the AST shows a typed record. They come from [AstWalk.quotedRulesIn], so that the finder and
 * the reads of a rule in [AstWalk] agree on which blocks are rules.
 */
internal class RuleSlots private constructor(private val slotByRule: Map<NamedBlock, RuleSlot>) {

    /** The slot of [block], or null when [block] is not a rule, such as a typed record or a top-level body. */
    fun slotOf(block: NamedBlock): RuleSlot? = slotByRule[block]

    companion object {
        /** The rules of [file], with [role] as in [AstWalk.ruleListsOf]. */
        fun of(file: ConfigFile, registry: SchemaRegistry, role: DescriptorRole?): RuleSlots =
            RuleSlots(AstWalk.quotedRulesIn(file, registry, role).associateTo(IdentityHashMap()) { it.rule to it.slot })
    }
}
// endregion
