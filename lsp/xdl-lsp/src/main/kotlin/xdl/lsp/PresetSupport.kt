package xdl.lsp

import org.eclipse.lsp4j.Range
import xdl.data.ast.ConfigFile
import xdl.defaults.PoisonedPreset
import xdl.defaults.PresetEntry
import xdl.defaults.PresetLayer
import xdl.defaults.PresetTable
import xdl.eval.ExtensibleScope
import xdl.eval.SchemaRegistry
import xdl.eval.kindLabel
import xdl.text.SourceMap

/**
 * The presets in navigation (`docs/specs/presets-spec.md` §10): the hover of an invocation head, goto-definition to the
 * key of its map entry, find-references and rename. A configuration names a preset, and no schema declares one (§0),
 * so its only definition site is its map entry, whose range a [PresetLayer] carries. The object reads `SchemaIndex`
 * only for the guard of [liveInvocationEntry], which resolves the schema names first.
 */
internal object PresetSupport {

    /**
     * A cursor on a preset, on the key of its map entry or on an invocation head (`docs/specs/presets-spec.md` §10). A
     * preset has no qname or kind, so it is not a [RefTarget]. The coordinator resolves it with [resolveAt] before it
     * calls [FindReferences] or [Rename]. The node of an invocation also resolves to the declaration of its scope,
     * which would be the wrong target (§6.1).
     */
    data class CursorHit(val range: Range, val name: String)

    /**
     * The preset that [cursor] is on, or null. It reads, in this order:
     *
     * - the key of a map entry, on the AST;
     * - an invocation on the effective tree ([invocationLayer]), from [cachedFound] and [docText];
     * - an invocation on the text ([liveInvocationEntry]).
     *
     * [role] is the plugin-descriptor role of [file], if it has one
     * ([AstWalk.presetEntryKeyAt]).
     */
    fun resolveAt(
        file: ConfigFile,
        role: DescriptorRole?,
        cursor: Int,
        registry: SchemaRegistry,
        index: SchemaIndex,
        sm: SourceMap,
        table: PresetTable,
        docText: String?,
        cachedFound: FoundNode?,
    ): CursorHit? {
        AstWalk.presetEntryKeyAt(file, cursor, registry, role)?.let { entry ->
            return CursorHit(Positions.rangeFor(entry.keyLoc, entry.keyEndLoc, sm), entry.name)
        }
        if (table.isEmpty) return null
        if (cachedFound != null && docText != null) {
            invocationLayer(cachedFound, docText, table)?.let { layer ->
                return CursorHit(Positions.rangeFor(cachedFound.loc, cachedFound.endLoc, sm), layer.name)
            }
        }
        val element = NamedElementFinder.find(file, cursor, sm, RuleSlots.of(file, registry, role)) ?: return null
        val entry = liveInvocationEntry(element, registry, index, table) ?: return null
        return CursorHit(element.range, entry.name)
    }

    // region Hover and goto-definition on an invocation head
    // See `docs/specs/presets-spec.md` §10.

    /**
     * The [PresetLayer] that the written head of [found] invokes. It is null when [found] is not a head or [table] is
     * empty. It is null also when the head spells the resolved scope, which makes it a schema-named head
     * (`docs/specs/presets-spec.md` §6.1).
     * [docText] is the text that the offsets of [found] index, since a node of the tree carries offsets and not the
     * written text.
     */
    fun invocationLayer(found: FoundNode, docText: String, table: PresetTable): PresetLayer? {
        if (table.isEmpty) return null
        val (loc, endLoc, scope) = headOf(found) ?: return null
        if (!inBounds(docText, loc, endLoc) || headSpellsScope(docText, loc, endLoc, scope)) return null
        val entry = table[docText.substring(loc, endLoc)] as? PresetLayer ?: return null
        return entry.takeIf { it.scope === scope }
    }

    /**
     * Whether the head from [loc] to before [endLoc] of [docText] spells the name of [scope]
     * ([PresetItems.targetName]). That name is the block name of a root or an extension, or the simple name of a
     * record. For a qualified head, the range is its last segment, which holds that name. It is false for a preset
     * invocation, whose node has the same scope under the name of the preset, and for a range outside [docText].
     * [invocationLayer] and [ResolvedRefs] both read it. A head is then never both an invocation of a preset and an
     * occurrence that a rename of the declaration rewrites.
     */
    fun headSpellsScope(docText: String, loc: Int, endLoc: Int, scope: ExtensibleScope): Boolean {
        val name = PresetItems.targetName(scope)
        return inBounds(docText, loc, endLoc) && endLoc - loc == name.length &&
            docText.regionMatches(loc, name, 0, name.length)
    }

    private fun inBounds(docText: String, loc: Int, endLoc: Int): Boolean =
        loc >= 0 && endLoc >= loc && endLoc <= docText.length

    private fun headOf(found: FoundNode): Triple<Int, Int, ExtensibleScope>? = when (found) {
        is FoundNode.RecordName -> (found.record.type as? ExtensibleScope)
            ?.let { Triple(found.record.nameLoc, found.record.nameEndLoc, it) }
        is FoundNode.ExtensionName ->
            if (!found.extension.hasWrittenName) null
            else (found.extension.record.type as? ExtensibleScope)
                ?.let { Triple(found.extension.nameLoc, found.extension.nameEndLoc, it) }
        else -> null
    }

    /**
     * The [PresetEntry], live or poisoned, that [element] invokes, read on the text, for a head with no node in the
     * effective tree. A name that is poisoned as a whole projects no node (`docs/specs/presets-spec.md` §5.1 and §8),
     * so only this function reaches its invocation. A hover renders either entry, and goto follows only a
     * [PresetLayer]. Unlike [invocationLayer], it compares no scope of a node, and only checks that the schema names of
     * the position miss, the order of §6.1.
     *
     * A qualified head never reads the table, since a preset name is the key of a map, and always bare. A dotted head
     * names a declaration, or at the top level a root by its qualified block name (`docs/specs/root-block-names.md`
     * §2.1). `:xdl-eval` reads a value position by `NamedBlock.simpleName`, which is null for a dotted head.
     * `PresetComposer` in `:xdl-defaults` refuses a key that is not an identifier.
     *
     * Deliberate: this function tests a qualified head itself, and does not depend on `:xdl-eval` and `:xdl-defaults`.
     * A change to either then does not make it wrong.
     *
     * A head reads by its position, as the build reads it. A top-level body and a value position read by their own
     * guards, the schema first. A rule head ([NamedElement.RuleHeadName]) reads by its slot. An ambient `[default]`
     * head never reads the table, and the head of a named rule reads it only where [missesSchema] (§17.3). A rule head
     * that names a declaration, a shared block name included, then never reads as the shadowed preset of that name. A
     * value position invokes a shadowed preset, as the evaluator does.
     */
    fun liveInvocationEntry(element: NamedElement, registry: SchemaRegistry, index: SchemaIndex, table: PresetTable): PresetEntry? {
        if (table.isEmpty) return null
        return when (element) {
            // A block name that several roots share is a schema name (`docs/specs/root-block-names.md` §6.1). The guard
            // then tests whether any root declares it, and not whether one resolves.
            is NamedElement.BodyName ->
                if (isQualified(element.name) || registry.rootsWithBlockName(element.name).isNotEmpty()) null
                else table[element.name]
            // Past the qualified test, the name is bare, so the lookup by simple name is the lookup by written name.
            is NamedElement.TypedRecordName ->
                if (isQualified(element.name) || index.findRecordBySimpleName(element.name) != null) null
                else table[element.name]
            // An ambient rule folds with no preset resolver, so its head never names a preset.
            is NamedElement.RuleHeadName -> when (element.slot) {
                RuleSlot.Ambient -> null
                RuleSlot.Named ->
                    if (element.compound || isQualified(element.name) || !missesSchema(element.name, registry)) null
                    else table[element.name]?.takeIf { it.shadowedBy == null }
            }
            is NamedElement.AmbiguousActivationOrProperty -> {
                val scope = OwnerResolver.resolveContainingScope(element.parent, registry, index) ?: return null
                if (OwnerResolver.activationIn(scope, element.name, registry) != null) return null
                if (OwnerResolver.resolve(element.name, element.parent, registry, index) != null) return null
                table[element.name]
            }
            else -> null
        }
    }

    private fun isQualified(name: String): Boolean = RuleHeads.absoluteQNameOf(name) != null

    /**
     * Whether the bare head [name] of a named rule misses every schema name, the case where `resolvePresetHead` in
     * `:xdl-defaults` reads the table (`docs/specs/presets-spec.md` §17.3). It matches nothing in the namespace of a
     * rule head, and no trait. A trait's name gets the error of §4 there, also for a quotation-only trait, which is
     * outside that namespace.
     */
    private fun missesSchema(name: String, registry: SchemaRegistry): Boolean =
        RuleHeads.ruleHeadMatchesFor(name, registry).isEmpty() && registry.traitsWithSimpleName(name).isEmpty()

    /**
     * The hover of a preset, the same at an invocation head and at the key of its map entry. Its `///` doc comes first
     * (`docs/specs/presets-spec.md` §13), then its target, its definition site and its defaults
     * ([withDefaultsSection]), as §10 lists them.
     *
     * [PresetLayer.environment] is the fold of the name before any activation. Only a cell that a reference brought in
     * carries a preset name. The section takes the name of [layer] for the other cells; see [withDefaultsSection].
     *
     * Deliberate: it reads [xdl.eval.DefaultsEnvironment.forScope], by type, and not [DefaultsPosition.cellsReaching],
     * by position. The hover is of the preset and not of a position. The head of the layer is the root of its cells
     * (`docs/specs/composable-defaults-spec.md` §7.2), and the read by type is the read at that root. A leaf written
     * deeper in the layer shows at its position.
     *
     * TODO: Sanitize the `///` doc of the preset with [sanitizeDocMarkdown]. Today the hover holds the doc as written,
     * so an image, a `javascript:` link or raw HTML in it reaches the editor.
     */
    fun hoverMarkdown(layer: PresetLayer): String {
        val title = "**Preset '${layer.name}'**"
        val doc = layer.doc?.let { "\n\n$it" } ?: ""
        val header = "$title$doc\n\n" +
            "target: ${layer.scope.kindLabel} `${PresetItems.targetName(layer.scope)}`  \n" +
            "defined: `${docBasename(layer.documentName)}` (${layer.layer})"
        return withDefaultsSection(header, layer.environment.forScope(layer.scope), layer.name)
    }

    /** The hover of a poisoned preset, with the line of every poison hover ([EffectiveValueHover.renderPoisonLine]). */
    fun hoverMarkdown(poisoned: PoisonedPreset): String =
        "**Preset '${poisoned.name}'** — " + EffectiveValueHover.renderPoisonLine(poisoned.contributors, poisoned.detail)

    fun hoverMarkdownFor(entry: PresetEntry): String = when (entry) {
        is PresetLayer -> hoverMarkdown(entry)
        is PoisonedPreset -> hoverMarkdown(entry)
    }
    // endregion

    // region Rename support
    // See `docs/specs/presets-spec.md` §10.

    /**
     * The identifier class of the configuration language, as `PRESET_KEY_PATTERN` of `PresetComposer` in
     * `:xdl-defaults` spells it, where it is private. A renamed preset then has a key that the composition accepts. It
     * admits `true` and `false`; see the `TODO` of [isValidPresetName].
     */
    private val PRESET_NAME_REGEX = Regex("^[a-zA-Z_][a-zA-Z0-9_-]*$")

    /**
     * Whether [name] is in the identifier class of a preset key, which a rename of a preset requires.
     *
     * TODO: Refuse `true` and `false`. Today [PRESET_NAME_REGEX] admits them. A rename to `true` writes the key
     * `true:`, which parses as a `Bool` that extraction drops, and an invocation head `true {}`, which does not parse.
     */
    fun isValidPresetName(name: String): Boolean = PRESET_NAME_REGEX.matches(name)

    /**
     * The label of the root, extension or record that [name] names, or null when it names none. A rename of a preset
     * refuses such a name. A schema name comes first at a head (`docs/specs/presets-spec.md` §6.1), and would shadow
     * the renamed preset. A name that only a trait declares shadows no preset (§5.1), so a trait is left out.
     *
     * It reads the public lookups of [RuleHeads.ruleHeadMatchesFor], as `DefaultsEntryResolver.firstConcreteMatchLabel`
     * in `:xdl-defaults` reads them, where it is internal.
     */
    fun firstConcreteMatchLabel(name: String, registry: SchemaRegistry): String? {
        val match = RuleHeads.ruleHeadMatchesFor(name, registry).firstOrNull { it !is RuleHeads.RuleHeadMatch.Trt } ?: return null
        return when (match) {
            is RuleHeads.RuleHeadMatch.Root -> "root block name '${match.t.blockName}'"
            is RuleHeads.RuleHeadMatch.Ext -> "extension block name '${match.e.blockName}'"
            is RuleHeads.RuleHeadMatch.Rec -> "record '${match.r.qname.last}'"
            is RuleHeads.RuleHeadMatch.Trt -> error("unreachable: filtered above")
        }
    }

    /**
     * Whether [table] has a live entry named [name], neither poisoned nor shadowed. A rename of a preset refuses such a
     * name, which would collide with a preset that works. A poisoned or shadowed entry of that name does not refuse it,
     * since such an entry is not invoked as itself. The renamed points compose with it by the rules of a name
     * (`docs/specs/presets-spec.md` §5.1).
     */
    fun isLiveName(table: PresetTable, name: String): Boolean {
        val entry = table[name] as? PresetLayer ?: return false
        return entry.shadowedBy == null
    }
    // endregion
}
