package xdl.lsp

import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import xdl.data.ast.ConfigFile
import xdl.eval.EffectiveDefinition
import xdl.eval.QName
import xdl.eval.SchemaRegistry
import xdl.text.SourceMap

/**
 * The `textDocument/prepareRename` and `textDocument/rename` of the language server, for a root, a record, a trait, an
 * extension, a type alias and a property. Unlike [FindReferences], a rename rewrites text. A root or an extension has
 * two names that rename apart, its declared name `JavaLibrary` and its block name `javaLib`. A [RenameFacet]
 * beside the [RefTarget] says which name the cursor is on.
 *
 * A preset is not a [RefTarget], and the coordinator resolves it and computes its edits in
 * `Coordinator.computePresetRename` (`docs/specs/presets-spec.md` §10).
 */
internal object Rename {

    /**
     * The identifier class of the schema language, for a block name too. It is narrower than the class of the
     * configuration language, so that a new name is an identifier in both. It admits a reserved word; see the `TODO`
     * of [computeEdits].
     */
    private val ID_REGEX = Regex("^[a-zA-Z_][a-zA-Z0-9_]*$")

    /**
     * The rename that [cursor] in the document [uri] starts, or null where none starts. With [enforceReadOnly], a
     * target declared in a read-only schema gives null, for `prepareRename`. The `rename` request passes false, so
     * that [computeEdits] refuses with an error that says why, where an empty edit would say nothing.
     *
     * [docRefs] resolves the `///` references of the document, so that a rename can start in one. It starts on the
     * segment that spells the name, and not on the display text (`docs/specs/xdls-doc-references.md` §5). [xdlRole] is
     * the plugin-descriptor role of the document, if it has one ([AstWalk.quotedRuleAt]).
     *
     * Deliberate: [docRefs] has no default value, since a caller that left it out would rewrite too few occurrences.
     */
    fun prepareAt(
        uri: String,
        cursor: Int,
        registry: SchemaRegistry,
        index: SchemaIndex,
        schemas: List<ParsedSchema>,
        xdlFile: ConfigFile?,
        xdlSourceMap: SourceMap?,
        xdlRole: DescriptorRole?,
        cachedDef: EffectiveDefinition?,
        enforceReadOnly: Boolean = true,
        docRefs: DocReferenceIndex,
    ): RenameInfo? {
        val hit = when {
            uri.endsWith(".xdls") -> {
                val ps = schemas.firstOrNull { it.uri == uri } ?: return null
                // No rename starts in a read-only schema, whose occurrence under the cursor the client cannot write.
                if (ps.readOnly) return null
                val element = SchemaNamedElementFinder.find(ps.file, cursor, ps.sourceMap, docRefs.of(ps)) ?: return null
                CursorTarget.schemaHit(element, ps.file, index, cursor, ps.sourceMap)
            }
            uri.endsWith(".xdl") -> {
                if (xdlFile == null || xdlSourceMap == null) return null
                // A rule head names a declaration as its slot reads it, which `CursorTarget` does not resolve. A cursor
                // on a head then resolves on the AST first, as in `FindReferences.ruleTargetAt`.
                ruleRenameHitAt(xdlFile, cursor, registry, xdlSourceMap, xdlRole)
                    ?: run {
                        val cacheHit = cachedDef
                            ?.let { EffectiveValueFinder.find(it, cursor) }
                            ?.let { CursorTarget.foundHit(it, xdlSourceMap, includeComposedOpening = false) }
                        cacheHit ?: run {
                            val slots = RuleSlots.of(xdlFile, registry, xdlRole)
                            val element = NamedElementFinder.find(xdlFile, cursor, xdlSourceMap, slots) ?: return null
                            CursorTarget.xdlHit(element, registry, index)
                        }
                    }
            }
            else -> null
        } ?: return null

        // Deliberate: no guard refuses a type reference that names a root or an extension, which a `for` clause does
        // (`docs/specs/extension-targets.md` §6).
        //
        // A target declared in a read-only schema, such as one extracted from a dependency jar, starts no rename.
        // `computeEdits` refuses it too, and also refuses a use of an editable declaration in a read-only schema.
        if (enforceReadOnly && declaredInReadOnlySchema(hit.target, schemas)) return null
        return RenameInfo(hit.range, hit.currentText, hit.target, hit.facet)
    }

    /** Whether a read-only schema declares [target], or the owner of the property [target]. */
    private fun declaredInReadOnlySchema(target: RefTarget, schemas: List<ParsedSchema>): Boolean {
        if (schemas.none { it.readOnly }) return false
        val (qname, kind) = target.declOwner()
        var readOnly = false
        AstWalk.forEachDecl(qname, kind, schemas) { schema, _ -> if (schema.readOnly) readOnly = true }
        return readOnly
    }

    /**
     * The edits that rename the target of [info] to [newName], or no edit when [newName] is not an identifier
     * ([ID_REGEX]) or is the current name.
     *
     * TODO: Refuse a reserved word as [newName]. Today [ID_REGEX] admits `true`, `false` and a type name such as
     * `Int`. Renaming the root block name `t` to `true` then writes `true { … }`, and renaming `record Dep` to `Int`
     * writes `record Int {`, which the parsers reject.
     *
     * @throws ResponseErrorException when it refuses the rename:
     * - an occurrence is in a read-only schema;
     * - a type reference of a schema has the name of the target and does not resolve.
     * @throws IllegalArgumentException when [info] has no target, as for a preset.
     */
    fun computeEdits(
        info: RenameInfo,
        newName: String,
        schemas: List<ParsedSchema>,
        openXdlDocs: List<ParsedXdl>,
        effectiveDefinitions: Map<String, EffectiveDefinition>,
        registryFor: (ParsedXdl) -> SchemaRegistry,
        docRefs: DocReferenceIndex,
        indexFor: (ParsedSchema) -> SchemaIndex,
    ): WorkspaceEdit {
        if (!ID_REGEX.matches(newName) || newName == info.currentName) {
            return WorkspaceEdit(emptyMap())
        }
        // `Coordinator.computeRename` sends a preset, whose target is null, to `computePresetRename`.
        val target = requireNotNull(info.target) { "computeEdits requires a resolved (non-preset) rename target" }
        val locations =
            locationsFor(target, info.facet, schemas, openXdlDocs, effectiveDefinitions, registryFor, docRefs, indexFor)
        // Deliberate: an occurrence in a read-only schema refuses the whole rename, and not only its edit. A partial
        // edit would leave the editable files out of step with the unchanged declaration. The refusal is an error of
        // the request, and not an empty edit, so that the user sees why.
        val readOnlyUris = schemas.asSequence().filter { it.readOnly }.map { it.uri }.toSet()
        val readOnlyHit = locations.firstOrNull { it.uri in readOnlyUris }
        if (readOnlyHit != null) {
            throw ResponseErrorException(
                ResponseError(
                    ResponseErrorCode.RequestFailed,
                    "cannot rename '${info.currentName}': it is declared or referenced in the " +
                        "read-only schema ${readOnlyHit.uri} (renaming would desync files this " +
                        "editor cannot write)",
                    null,
                )
            )
        }
        val byUri = locations.groupBy { it.uri }
            .mapValues { (_, locs) -> locs.map { TextEdit(it.range, newName) }.toMutableList() }
        return WorkspaceEdit(byUri)
    }

    // region Locations to edit
    private fun locationsFor(
        target: RefTarget,
        facet: RenameFacet,
        schemas: List<ParsedSchema>,
        xdls: List<ParsedXdl>,
        effectiveDefinitions: Map<String, EffectiveDefinition>,
        registryFor: (ParsedXdl) -> SchemaRegistry,
        docRefs: DocReferenceIndex,
        indexFor: (ParsedSchema) -> SchemaIndex,
    ): List<Location> {
        // The doc references to the target, for the name that `facet` renames (`DocReferenceRefs.locations`).
        val docLocs = DocReferenceRefs.locations(target, facet, schemas, docRefs)
        val schemaLocs = docLocs + when (target) {
            is RefTarget.Decl -> declSchemaLocations(target, facet, schemas, indexFor)
            is RefTarget.Property -> AstWalk.propertyDeclLocations(target.ownerQName, target.ownerKind, target.name, schemas)
            // No rename resolves to this target, since `ruleRenameHitAt` gives a rule head a `RefTarget.Decl`.
            is RefTarget.DefaultsEntry -> emptyList()
        }
        // In a configuration, the occurrences come from the effective tree (`ResolvedRefs`), and a document with no
        // tree gives none, and no partial edit. The rule heads come from the AST of the same documents, and only
        // those that spell the name that `facet` renames.
        val query = configQueryFor(target) ?: return schemaLocs
        val walkable = xdls.filter { it.uri in effectiveDefinitions }
        // A body or an activation of a root or an extension is written in a configuration by its block name. The walk
        // of the tree gives only the heads that spell it. A rename of the declared name then rewrites only the rule
        // heads that spell the declared name.
        val typeNameOnly = facet == RenameFacet.DeclName && target is RefTarget.Decl &&
            (target.kind == DeclKind.Root || target.kind == DeclKind.Extension)
        val resolved = if (typeNameOnly) emptyList() else ResolvedRefs.collect(query, xdls, effectiveDefinitions)
        return schemaLocs + resolved + AstWalk.collectRuleHeadLocations(query, walkable, facet, registryFor)
    }

    private fun configQueryFor(target: RefTarget): ConfigRefQuery? = when (target) {
        is RefTarget.Decl -> ConfigRefQuery.Decl(target.qname, target.kind)
        is RefTarget.Property -> ConfigRefQuery.Property(target.ownerQName, target.name)
        is RefTarget.DefaultsEntry -> null
    }

    /**
     * The occurrences in schemas of the name of [target] that [facet] selects. For [RenameFacet.BlockName], it is the
     * block name of a root or an extension, whose uses in configurations [locationsFor] adds. For
     * [RenameFacet.DeclName], it is the declared name and every type reference that spells it, for every kind, a `for`
     * clause included (`docs/specs/extension-targets.md` §6).
     */
    private fun declSchemaLocations(
        target: RefTarget.Decl,
        facet: RenameFacet,
        schemas: List<ParsedSchema>,
        indexFor: (ParsedSchema) -> SchemaIndex,
    ): List<Location> = when (facet) {
        RenameFacet.BlockName -> AstWalk.declLocations(target.qname, target.kind, facet, schemas)
        RenameFacet.DeclName -> declNameSchemaLocations(target, schemas, indexFor)
    }

    /** The occurrences in schemas of the declared name of [target]: its declaration and each type reference to it. */
    private fun declNameSchemaLocations(
        target: RefTarget.Decl,
        schemas: List<ParsedSchema>,
        indexFor: (ParsedSchema) -> SchemaIndex,
    ): List<Location> {
        val out = mutableListOf<Location>()
        out += AstWalk.declLocations(target.qname, target.kind, RenameFacet.DeclName, schemas)
        // The last segment of a type reference, so that a qualified name keeps its package. Each schema resolves
        // against the index of its home universe (`indexFor`); see `capturedHomeUniverses` in `Coordinator`.
        //
        // Deliberate: the resolution has no fallback by simple name, since an edit must not rest on a resolution that
        // the registry rejects (`docs/specs/schema-registry.md` §4.1). The test below refuses the rename instead.
        for (schema in schemas) {
            val index = indexFor(schema)
            for (typeRef in AstWalk.typeRefsIn(schema.file)) {
                val resolved = AstWalk.resolveTypeRef(typeRef, schema.file, index, useGlobalFallback = false)
                if (resolved != null && resolved.qname == target.qname && SchemaDecls.kindOf(resolved.decl) == target.kind) {
                    val seg = typeRef.name.parts.last()
                    out += Location(schema.uri, seg.rangeIn(schema.sourceMap))
                } else if (resolved == null && typeRef.name.parts.last().name == target.qname.last) {
                    // A type reference that does not resolve and has the name of the target may mean the target. The
                    // rename refuses, and does not risk a partial edit that breaks the schema.
                    throw ResponseErrorException(
                        ResponseError(
                            ResponseErrorCode.RequestFailed,
                            "cannot rename '${target.qname.last}': the reference in ${schema.uri} " +
                                "does not resolve (ambiguous or missing import) — fix the " +
                                "reference first so the rename can prove what it means",
                            null,
                        )
                    )
                }
            }
        }
        return out
    }
    // endregion

    // region Rule heads
    /**
     * The hit of a cursor on a component of the head of a quoted rule. Its range is the last segment, which spells the
     * declaration and which a rename rewrites, as for a qualified `for` target ([CursorTarget.schemaHit]). The
     * component reads as its slot reads it ([RuleSlot.resolve]), as in [AstWalk.collectRuleHeadLocations]. A head that
     * a rename starts from is then a head that it rewrites. The facet is the name that the component spells
     * ([AstWalk.ruleHeadFacet]). A cursor in the body of the rule gives null. So does a head that names no single
     * declaration, such as a preset head that names another preset (`docs/specs/presets-spec.md` §17.3).
     *
     * A rename from a head gives the edits of a rename from the schema. A rename from one component of a compound head
     * rewrites only that component, since it renames a trait and not the intersection.
     *
     * Deliberate: at a `[default]` head, it gives the [RefTarget.Decl] of the scope, and not the
     * [RefTarget.DefaultsEntry] that find-references gives. A rename renames the scope everywhere, while
     * find-references looks for each site that received a default from the rule. A preset head places no ghost, so the
     * two agree there.
     */
    private fun ruleRenameHitAt(
        file: ConfigFile,
        cursor: Int,
        registry: SchemaRegistry,
        sm: SourceMap,
        role: DescriptorRole?,
    ): CursorTarget.Hit? {
        val quoted = AstWalk.quotedRuleAt(file, cursor, registry, role) ?: return null
        val component = quoted.headComponentAt(cursor) ?: return null
        val match = quoted.resolve(component, registry) ?: return null
        val segment = component.last
        val facet = AstWalk.ruleHeadFacet(match, component.text)
        return CursorTarget.Hit(match.declTarget(), segment.rangeIn(sm), segment.name, facet)
    }
    // endregion
}

/**
 * A rename that [Rename.prepareAt] resolved. `prepareRename` reports [cursorRange] to the client, and
 * [Rename.computeEdits] keys its walk to [target] and [facet]. The coordinator also builds one for a preset
 * (`docs/specs/presets-spec.md` §10), with the name of the preset as [currentName]. Its [target] is null, since a
 * preset has no declared qname. `Coordinator.computeRename` sends such a rename to `computePresetRename`.
 */
internal data class RenameInfo(
    val cursorRange: Range,
    val currentName: String,
    val target: RefTarget?,
    val facet: RenameFacet = RenameFacet.DeclName,
)
