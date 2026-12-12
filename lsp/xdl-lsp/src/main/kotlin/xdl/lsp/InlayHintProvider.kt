package xdl.lsp

import org.eclipse.lsp4j.InlayHint
import org.eclipse.lsp4j.InlayHintKind
import org.eclipse.lsp4j.InlayHintLabelPart
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.MarkupContent
import org.eclipse.lsp4j.MarkupKind
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.jsonrpc.messages.Either
import xdl.eval.CleanMapEntry
import xdl.eval.CompositionOrigin
import xdl.eval.EffectiveComposedList
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectiveComposition
import xdl.eval.EffectiveContainerContribution
import xdl.eval.project
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.EffectiveDefinition
import xdl.eval.EffectiveList
import xdl.eval.EffectiveMap
import xdl.eval.EffectivePoison
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveProperty
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveValue
import xdl.eval.ExtensibleScope
import xdl.eval.PoisonedMapEntry
import xdl.eval.Provenance
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRefinement
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion
import xdl.eval.SchemaRegistry
import xdl.eval.children
import xdl.eval.renderPrimitiveLiteral
import xdl.eval.renderRefinementInlayLabel
import xdl.eval.renderScopeLabel
import xdl.eval.renderTypeName
import xdl.text.SourceMap

/**
 * A resolver of a range of a rule's document to its [Location], which gives null when the range does not resolve. A
 * rule is in another document than the configuration, and the caller, which holds the source map of each document,
 * resolves its range.
 */
internal fun interface DefaultsGoto {
    operator fun invoke(documentName: String, loc: Int, endLoc: Int): Location?
}

/**
 * The inlay hints of a configuration, from its cached [EffectiveDefinition], in five classes ([Class]) that the
 * initialization options turn on. A label is a list of [InlayHintLabelPart]s, so that each part that names a
 * declaration or a rule has its tooltip and navigates there ([linkTo]). A separator, such as `, `, is a plain part.
 */
internal object InlayHintProvider {
    /** A class of hints, whose [key] names it in `initializationOptions.inlayHints`. */
    enum class Class(val key: String) {
        Defaults("defaults"),
        Branches("branches"),
        Refinements("refinements"),
        Extensions("extensions"),
        /**
         * The chips of a composed property written in the configuration, after its name, and after the `remove` of the
         * configuration ([collectComposition]).
         *
         * Deliberate: it is a class of its own, and not part of [Defaults]. [Defaults] marks a property with no value
         * written in the configuration, and this class a property written in it. The two classes answer two
         * questions, which a user turns on apart from each other.
         */
        Composition("composition"),
        ;

        companion object {
            fun fromKey(key: String): Class? = entries.firstOrNull { it.key == key }
        }
    }

    /**
     * The format of the tooltip of a label part, `initializationOptions.inlayHints.tooltipFormat`. A tooltip is
     * markdown. [Markdown] sends it as a `MarkupContent`, which a client renders. [PlainText], the default, sends it as
     * a string, whose markdown a client shows as written. Some clients show a `MarkupContent` tooltip of a label part
     * as empty, as older releases of LSP4IJ did.
     */
    enum class TooltipFormat(val key: String) {
        PlainText("plaintext"),
        Markdown("markdown"),
        ;

        companion object {
            fun fromKey(key: String): TooltipFormat? =
                entries.firstOrNull { it.key.equals(key, ignoreCase = true) }
        }
    }

    /**
     * The hints of [definition], of the classes [classes]. [evalRegistry] is the registry that [definition] was
     * evaluated against, and [declRegistry] that of the current universe, whose index is [index].
     *
     * Deliberate: it takes two registries, and mixes no reading of one with the other. The walk reads
     * [SchemaRegistry.extensionsFor] by the identity of the scopes of the cached tree, which only [evalRegistry] holds.
     * A tooltip reads a declaration from [index], and its `applies to` line from [declRegistry], so that both come from
     * one universe. A caller that holds one universe passes it twice.
     *
     * TODO: Place a Defaults hint only for an element or an entry written in the configuration, as
     * `docs/specs/effective-view.md` §8.2 requires. Today [recurseIntoValue] walks the elements that a rule
     * contributed too, and places their hints at offsets of the rule's document, clamped into this one.
     *
     * TODO: Give the Extensions hint to a record element of a composed list written in the configuration, on which an
     * extension can be activated. Today [collectExtensions] descends only a property with `Config` provenance, and a
     * written composed property has `Composed`. [recurseExtensions] does not descend a composed container that is
     * nested in a plain one.
     */
    fun compute(
        definition: EffectiveDefinition,
        sourceMap: SourceMap,
        evalRegistry: SchemaRegistry,
        index: SchemaIndex,
        declRegistry: SchemaRegistry,
        classes: Set<Class>,
        preserveLocations: Boolean = false,
        tooltipFormat: TooltipFormat = TooltipFormat.PlainText,
        defaultsGoto: DefaultsGoto? = null,
    ): List<InlayHint> {
        val out = mutableListOf<InlayHint>()
        val ctx = LinkCtx(preserveLocations, tooltipFormat, defaultsGoto, declRegistry)
        if (Class.Defaults in classes) {
            collectDefaults(definition.record, sourceMap, index, ctx, out)
        }
        if (Class.Refinements in classes) {
            collectRefinements(definition.record, sourceMap, index, ctx, out)
        }
        if (Class.Branches in classes) {
            collectBranches(definition.record, sourceMap, index, ctx, out)
        }
        if (Class.Extensions in classes) {
            collectExtensions(definition.record, evalRegistry, sourceMap, index, ctx, out)
        }
        if (Class.Composition in classes) {
            collectComposition(definition.record, sourceMap, ctx, out)
        }
        return out
    }

    /**
     * What the label parts of one request read. [preserveLocations] sets how a part navigates ([linkTo]), and
     * [tooltipFormat] the format of its tooltip. [defaultsGoto] gives the location of a rule. [registry] is the
     * registry of the current universe ([compute]). The `applies to` line of the tooltip of an extension reads it
     * ([SchemaDecls.formatExtensionHover]), and the tooltip is then the hover of the extension in its schema.
     */
    private data class LinkCtx(
        val preserveLocations: Boolean,
        val tooltipFormat: TooltipFormat,
        val defaultsGoto: DefaultsGoto?,
        val registry: SchemaRegistry,
    )

    // region Defaults class
    /**
     * Adds the Defaults hint of [record], a chip at its closing `}`. It lists each property with a default and with no
     * value written in the configuration ([isDefaultedAbsentProperty]). Descends the values of its properties and its
     * active extensions. The Extensions hint has the same anchor, and [compute] adds the Defaults hint first, so that
     * it reads first.
     *
     * [prefix] qualifies the names in the chip of a record that an absent property holds, which defaults or a preset
     * supplied. Such a record has no body in the configuration, and its chip is at the closing `}` of its host
     * ([closingBraceOffset]). There, a bare name would read as a property of the host, and `dependencies.api …` does
     * not. A written property starts the prefix again, since its record has an anchor in the text. An extension keeps
     * the prefix of its host record, since it is not a step of a property path.
     */
    private fun collectDefaults(
        record: EffectiveRecord,
        sm: SourceMap,
        index: SchemaIndex,
        ctx: LinkCtx,
        out: MutableList<InlayHint>,
        prefix: String = "",
    ) {
        // A schema default links to its declaration.
        val defaulted = record.properties.filter(::isDefaultedAbsentProperty)
        if (defaulted.isNotEmpty()) {
            val ownerScope = record.type as? ExtensibleScope
            val ownerIndexed = ownerScope?.let { index.findScope(it) }
            val parts = mutableListOf<InlayHintLabelPart>()
            defaulted.forEachIndexed { i, prop ->
                if (i > 0) parts += InlayHintLabelPart(", ")
                when (val value = prop.value) {
                    is EffectivePrimitive -> {
                        val text = "$prefix${prop.name} ${renderPrimitiveLiteral(value.value)}"
                        val prov = prop.provenance
                        if (prov is Provenance.UserDefault) {
                            parts += InlayHintLabelPart(text).apply {
                                tooltip = tooltip("${prov.layer} default for ${renderScopeLabel(prov.source)}", ctx)
                                ctx.defaultsGoto?.invoke(prov.documentName, prov.loc, prov.endLoc)?.let { linkTo(it, ctx) }
                            }
                        } else {
                            parts += propertyPart(text, ownerScope, ownerIndexed, prop.name, prop.type, index, ctx)
                        }
                    }
                    is EffectiveComposition -> parts += composedDefaultsParts(
                        "$prefix${prop.name}",
                        EffectiveValueHover.distinctOriginCount(value),
                        EffectiveValueHover.countPoisons(value) > 0,
                        EffectiveValueHover.composedTail(value),
                        ctx,
                    )
                    else -> Unit
                }
            }
            out += hint(lspPosition(closingBraceOffset(record), sm), parts, InlayHintKind.Parameter)
        }
        for (prop in record.properties) {
            if (prop.provenance == Provenance.SchemaDefault) continue
            recurseIntoValue(prop.value, sm, index, ctx, out, if (prop.isGhost) "$prefix${prop.name}." else "")
        }
        for (ext in record.activeExtensions) {
            collectDefaults(ext.record, sm, index, ctx, out, prefix)
        }
    }

    /**
     * Whether the Defaults class shows [prop], a property absent from the configuration: a primitive with a schema or
     * a user default, or a composed container.
     */
    private fun isDefaultedAbsentProperty(prop: EffectiveProperty): Boolean {
        if (!prop.isGhost) return false
        val value = prop.value
        val defaultedPrimitive = value is EffectivePrimitive &&
            (prop.provenance == Provenance.SchemaDefault || prop.provenance is Provenance.UserDefault)
        val composedContainer = (value is EffectiveComposedList || value is EffectiveComposedMap) &&
            prop.provenance == Provenance.Composed
        return defaultedPrimitive || composedContainer
    }

    /**
     * The parts `<name> ⊕N defaults` of a composed property not written in the configuration, with ` ⚠` when a
     * poison is below it. Each part has the tooltip [tooltipText] ([EffectiveValueHover.composedTail]), as the parts of
     * [compositionChip] have. With the `⚠`, a cell that a poison leaves with no origin, which reads `⊕0`, differs from
     * a cell that nothing composes.
     */
    private fun composedDefaultsParts(
        name: String,
        distinctOrigins: Int,
        poisonBelow: Boolean,
        tooltipText: String,
        ctx: LinkCtx,
    ): List<InlayHintLabelPart> {
        val parts = mutableListOf(InlayHintLabelPart("$name ⊕$distinctOrigins defaults").apply { tooltip = tooltip(tooltipText, ctx) })
        if (poisonBelow) {
            parts += InlayHintLabelPart(" ")
            parts += InlayHintLabelPart("⚠").apply { tooltip = tooltip(tooltipText, ctx) }
        }
        return parts
    }

    /**
     * Descends [value] for the Defaults class: a record by [collectDefaults], which reads the property that holds each
     * value, and any other value by [EffectiveValue.children]. A rule's container as written stays a leaf
     * (`projectContainerContribution = false`), as an [EffectiveDefaultsEntry] does. A rule sets only some properties,
     * and a property that it leaves out is not a default of the configuration. It walks the elements that a rule
     * contributed too; see the first TODO of [compute].
     *
     * [prefix] is the qualification of the property that holds [value] ([collectDefaults]). A record in a list or a map
     * under an absent property takes it too.
     */
    private fun recurseIntoValue(
        value: EffectiveValue,
        sm: SourceMap,
        index: SchemaIndex,
        ctx: LinkCtx,
        out: MutableList<InlayHint>,
        prefix: String = "",
    ) {
        if (value is EffectiveRecord) {
            collectDefaults(value, sm, index, ctx, out, prefix)
            return
        }
        value.children(projectContainerContribution = false).forEach { recurseIntoValue(it, sm, index, ctx, out, prefix) }
    }
    // endregion

    // region Refinements and Branches classes
    /**
     * Adds the Refinements hint of each value written in the configuration with a refinement type ([refinementLeaf]).
     * A schema default gets none, since the registry checked it at its build. The walk also reads a `[default]` rule
     * body, whose properties have `Config` provenance in the rule's document.
     */
    private fun collectRefinements(
        record: EffectiveRecord,
        sm: SourceMap,
        index: SchemaIndex,
        ctx: LinkCtx,
        out: MutableList<InlayHint>,
    ) = collectTyped(record, sm, index, ctx, out, ::refinementLeaf)

    /** Adds the hint of the predicate after a primitive [value] whose [expectedType] is a refinement. */
    private fun refinementLeaf(
        value: EffectiveValue,
        expectedType: ResolvedType,
        sm: SourceMap,
        index: SchemaIndex,
        ctx: LinkCtx,
        out: MutableList<InlayHint>,
    ) {
        if (expectedType is ResolvedRefinement && value is EffectivePrimitive) {
            val label = renderRefinementInlayLabel(expectedType.predicate)
            val indexed = index.findTypeAlias(expectedType.aliasName)
            val parts = listOf(singleDeclPart(label, indexed, ctx))
            out += hint(lspPosition(value.endLoc, sm), parts, kind = null)
        }
    }

    /**
     * Walks each property of [record] whose value is written in the configuration, and those of its active extensions,
     * with [walkTyped]. A schema default gets no hint, since its value was checked, and its branch chosen, where its
     * schema declares it.
     *
     * A composed property is walked too. A list or a map written in the configuration has `Composed` provenance when
     * another source contributes to it. The elements written in the configuration still take their hints, and
     * [walkTyped] keeps only those elements.
     */
    private fun collectTyped(
        record: EffectiveRecord,
        sm: SourceMap,
        index: SchemaIndex,
        ctx: LinkCtx,
        out: MutableList<InlayHint>,
        emitLeaf: (EffectiveValue, ResolvedType, SourceMap, SchemaIndex, LinkCtx, MutableList<InlayHint>) -> Unit,
    ) {
        for (prop in record.properties) {
            if (prop.provenance != Provenance.Config && prop.provenance != Provenance.Composed) continue
            walkTyped(prop.value, prop.type, sm, index, ctx, out, emitLeaf)
        }
        for (ext in record.activeExtensions) {
            collectTyped(ext.record, sm, index, ctx, out, emitLeaf)
        }
    }

    /**
     * Walks each property of the rule body [entry] that has `Config` provenance, with [walk]. A rule body has no
     * active extension ([collectExtensions]).
     */
    private fun collectInEntry(
        entry: EffectiveDefaultsEntry,
        sm: SourceMap,
        index: SchemaIndex,
        ctx: LinkCtx,
        out: MutableList<InlayHint>,
        walk: (EffectiveValue, ResolvedType, SourceMap, SchemaIndex, LinkCtx, MutableList<InlayHint>) -> Unit,
    ) {
        for (prop in entry.properties) {
            if (prop.provenance != Provenance.Config) continue
            walk(prop.value, prop.type, sm, index, ctx, out)
        }
    }

    /**
     * Calls [emitLeaf] on [value], whose declared type is [expectedType], then descends it with the declared type of
     * each child. It descends a record ([collectTyped]), a `[default]` rule body ([collectInEntry]), the elements of a
     * list and the keys and values of a map. Of a composed list or map, it descends only what is written in the
     * configuration. A match of [emitLeaf] does not stop the descent, since a record whose branch it names can hold
     * another one.
     *
     * A rule's container as written is projected ([EffectiveContainerContribution.project]) and walked with the same
     * declared type. For an op record the projection gives a composed value, whose elements have
     * [CompositionOrigin.Config]. The walk reaches a rule body only in the document that holds it.
     */
    private fun walkTyped(
        value: EffectiveValue,
        expectedType: ResolvedType,
        sm: SourceMap,
        index: SchemaIndex,
        ctx: LinkCtx,
        out: MutableList<InlayHint>,
        emitLeaf: (EffectiveValue, ResolvedType, SourceMap, SchemaIndex, LinkCtx, MutableList<InlayHint>) -> Unit,
    ) {
        emitLeaf(value, expectedType, sm, index, ctx, out)
        when (value) {
            is EffectiveRecord -> collectTyped(value, sm, index, ctx, out, emitLeaf)
            is EffectiveDefaultsEntry -> collectInEntry(value, sm, index, ctx, out) { v, t, s, i, c, o -> walkTyped(v, t, s, i, c, o, emitLeaf) }
            is EffectiveContainerContribution -> walkTyped(value.project(), expectedType, sm, index, ctx, out, emitLeaf)
            is EffectiveList -> {
                val elementType = (expectedType as? ResolvedList)?.element ?: return
                value.elements.forEach { walkTyped(it, elementType, sm, index, ctx, out, emitLeaf) }
            }
            is EffectiveMap -> {
                val mapType = expectedType as? ResolvedMap ?: return
                value.entries.forEach { entry ->
                    walkTyped(entry.key, mapType.key, sm, index, ctx, out, emitLeaf)
                    walkTyped(entry.value, mapType.value, sm, index, ctx, out, emitLeaf)
                }
            }
            // A composed list or map holds the elements of every contribution. The walk keeps only the elements
            // written in the configuration, since the element of a rule keeps the offsets of the rule's document
            // (`docs/specs/effective-view.md` §8.2). Nothing below an element of a rule filters again, since the values
            // of a rule body have `Config` provenance.
            is EffectiveComposedList -> {
                val elementType = (expectedType as? ResolvedList)?.element ?: return
                value.elements.forEach { element ->
                    if (element.provenance.origin != CompositionOrigin.Config) return@forEach
                    walkTyped(element.value, elementType, sm, index, ctx, out, emitLeaf)
                }
            }
            // Deliberate: it walks no key, unlike the arm of a plain map. The key of an entry is that of its first
            // mention (`docs/specs/effective-view.md` §8.1), which can be a rule's. A `CleanMapEntry` records no origin
            // of its key, and a `PoisonedMapEntry` has no value.
            is EffectiveComposedMap -> {
                val mapType = expectedType as? ResolvedMap ?: return
                value.entries.forEach { entry ->
                    if (entry !is CleanMapEntry) return@forEach
                    walkComposedEntryValue(entry, mapType.value, sm, index, ctx, out, emitLeaf)
                }
            }
            else -> Unit
        }
    }

    /**
     * Walks the value of [entry] by its shape:
     *
     * - a nested composed value, whatever the origin of the entry, since the walk of its elements filters them. It has
     *   no single origin ([CleanMapEntry.provenance] is null, `docs/specs/composable-defaults-spec.md` §6.5);
     * - a merged record, when the configuration gave the entry its origin, through its properties ([collectTyped]). Its
     *   scalar leaves written in the configuration have their ranges (`docs/specs/effective-view.md` §8.1);
     * - any other value, when the configuration gave the entry its origin. A scalar is the value of the mention that
     *   won, with its range.
     *
     * Deliberate: a merged record is not a value of [emitLeaf]. The fold builds its name and its range, and no `{` of
     * the text holds a branch chip.
     */
    private fun walkComposedEntryValue(
        entry: CleanMapEntry,
        valueType: ResolvedType,
        sm: SourceMap,
        index: SchemaIndex,
        ctx: LinkCtx,
        out: MutableList<InlayHint>,
        emitLeaf: (EffectiveValue, ResolvedType, SourceMap, SchemaIndex, LinkCtx, MutableList<InlayHint>) -> Unit,
    ) {
        val value = entry.value
        if (value is EffectiveComposition) {
            walkTyped(value, valueType, sm, index, ctx, out, emitLeaf)
            return
        }
        if (entry.provenance?.origin != CompositionOrigin.Config) return
        if (value is EffectiveRecord) collectTyped(value, sm, index, ctx, out, emitLeaf)
        else walkTyped(value, valueType, sm, index, ctx, out, emitLeaf)
    }

    /**
     * Adds the Branches hint of each anonymous record written in the configuration at a union type. The hint is the
     * name of the branch that structural inference chose, after its `{` ([branchLeaf]). A record written with its typed
     * head, `Name { … }`, gets none, since its head names the branch. The walk also reads a `[default]` rule body,
     * which the evaluator evaluates against its target scope, structural inference included
     * (`docs/specs/defaults-as-typed-data.md` §0).
     */
    private fun collectBranches(
        record: EffectiveRecord,
        sm: SourceMap,
        index: SchemaIndex,
        ctx: LinkCtx,
        out: MutableList<InlayHint>,
    ) = collectTyped(record, sm, index, ctx, out, ::branchLeaf)

    /** Adds the hint of the branch of [value], a record with no written name at the union type [expectedType]. */
    private fun branchLeaf(
        value: EffectiveValue,
        expectedType: ResolvedType,
        sm: SourceMap,
        index: SchemaIndex,
        ctx: LinkCtx,
        out: MutableList<InlayHint>,
    ) {
        if (value is EffectiveRecord && expectedType is ResolvedUnion && !value.hasWrittenName) {
            val recordType = value.type as? ResolvedRecord
            if (recordType != null) {
                val indexed = index.findRecord(recordType.qname)
                val part = singleDeclPart(renderTypeName(recordType), indexed, ctx)
                out += hint(lspPosition(value.loc + 1, sm), listOf(part), InlayHintKind.Type)
            }
        }
    }
    // endregion

    // region Extensions class
    /**
     * Adds the Extensions hint of [record] when its type is an extensible scope. The hint, `+ext1 +ext2 …` at its
     * closing `}`, lists the extensions that apply to it and are not active. Descends the properties with `Config`
     * provenance and the active extensions, whose bodies can be extensible too. It misses some written records; see the
     * second TODO of [compute].
     *
     * Deliberate: it does not descend a `[default]` rule body, unlike the Branches and Refinements classes. An
     * activation in a rule body leaves no node in the tree (`DefaultsEntryResolver.activateExtensionInRule` in
     * `:xdl-defaults`). In the tree, an extension that a rule activated is then the same as one that it did not. The
     * hint would list an extension that the rule activated.
     */
    private fun collectExtensions(
        record: EffectiveRecord,
        registry: SchemaRegistry,
        sm: SourceMap,
        index: SchemaIndex,
        ctx: LinkCtx,
        out: MutableList<InlayHint>,
    ) {
        val scope = record.type as? ExtensibleScope
        if (scope != null) {
            val applicable = registry.extensionsFor(scope)
            if (applicable.isNotEmpty()) {
                val active = record.activeExtensions.mapTo(HashSet()) { it.blockName }
                val available = applicable.filterNot { it.blockName in active }.sortedBy { it.blockName }
                if (available.isNotEmpty()) {
                    val parts = mutableListOf<InlayHintLabelPart>()
                    available.forEachIndexed { i, ext ->
                        if (i > 0) parts += InlayHintLabelPart(" ")
                        parts += singleDeclPart("+${ext.blockName}", index.findExtension(ext.qname), ctx)
                    }
                    out += hint(lspPosition(closingBraceOffset(record), sm), parts, kind = null)
                }
            }
        }
        for (prop in record.properties) {
            if (prop.provenance != Provenance.Config) continue
            recurseExtensions(prop.value, registry, sm, index, ctx, out)
        }
        for (ext in record.activeExtensions) {
            collectExtensions(ext.record, registry, sm, index, ctx, out)
        }
    }

    /**
     * Descends [value] for the Extensions class, as [recurseIntoValue] does, but not into a composed list or map
     * (`descendComposedContainers = false`); see the second TODO of [compute].
     */
    private fun recurseExtensions(
        value: EffectiveValue,
        registry: SchemaRegistry,
        sm: SourceMap,
        index: SchemaIndex,
        ctx: LinkCtx,
        out: MutableList<InlayHint>,
    ) {
        if (value is EffectiveRecord) {
            collectExtensions(value, registry, sm, index, ctx, out)
            return
        }
        value.children(descendComposedContainers = false, projectContainerContribution = false).forEach {
            recurseExtensions(it, registry, sm, index, ctx, out)
        }
    }
    // endregion

    // region Composition class
    /**
     * Adds the composition chips of each composed property written in the configuration ([CompositionWalk]). The chip
     * after the name of the property shows `⊕N` for N distinct origins ([EffectiveValueHover.distinctOriginCount]). It
     * adds ` ⊖M` for M elements or entries that the fold removed, and ` ⚠` when a poison is below the property. A
     * second chip after the `remove` of the configuration tells what that `remove` did ([removeOpChip]).
     *
     * Deliberate: the outcome of the `remove` is a chip at the op, and not a part of the chip at the name. The chip at
     * the name tells what the property composed with, and the chip at the op what the op did.
     */
    private fun collectComposition(
        record: EffectiveRecord,
        sm: SourceMap,
        ctx: LinkCtx,
        out: MutableList<InlayHint>,
    ) {
        CompositionWalk.forEachWrittenComposedProperty(
            record,
            onComposedList = { prop, value -> emitCompositionChips(prop.nameEndLoc, value, value.removed.size, sm, ctx, out) },
            onComposedMap = { prop, value -> emitCompositionChips(prop.nameEndLoc, value, value.removed.size, sm, ctx, out) },
        )
    }

    private fun emitCompositionChips(
        nameEndLoc: Int,
        value: EffectiveComposition,
        removedTotal: Int,
        sm: SourceMap,
        ctx: LinkCtx,
        out: MutableList<InlayHint>,
    ) {
        val distinctOrigins = EffectiveValueHover.distinctOriginCount(value)
        val tooltipText = EffectiveValueHover.composedTail(distinctOrigins)
        out += compositionChip(nameEndLoc, distinctOrigins, removedTotal, containsPoison(value), tooltipText, sm, ctx)
        val removedByConfig = when (value) {
            is EffectiveComposedList -> value.removed.count { it.removedBy == CompositionOrigin.Config }
            is EffectiveComposedMap -> value.removed.count { it.removedBy == CompositionOrigin.Config }
        }
        removeOpChip(value.configWroteRemove, value.configRemoveEndLoc, removedByConfig, tooltipText, sm, ctx)?.let { out += it }
    }

    /**
     * The chip at [anchor], after the name of a composed property, with its parts `⊕N`, ` ⊖M` and ` ⚠`
     * ([collectComposition]). Each part has the tooltip [tooltipText].
     */
    private fun compositionChip(
        anchor: Int,
        distinctOrigins: Int,
        removedTotal: Int,
        poisonBelow: Boolean,
        tooltipText: String,
        sm: SourceMap,
        ctx: LinkCtx,
    ): InlayHint {
        val parts = mutableListOf<InlayHintLabelPart>()
        fun addPart(text: String) {
            if (parts.isNotEmpty()) parts += InlayHintLabelPart(" ")
            parts += InlayHintLabelPart(text).apply { tooltip = tooltip(tooltipText, ctx) }
        }
        addPart("⊕$distinctOrigins")
        if (removedTotal > 0) addPart("⊖$removedTotal")
        if (poisonBelow) addPart("⚠")
        return hint(lspPosition(anchor, sm), parts, kind = null)
    }

    /**
     * The chip after the last `remove` of the configuration, at [configRemoveEndLoc]
     * ([EffectiveComposition.configRemoveEndLoc]), or null when [configWroteRemove] is false. It reads `→ removed N`
     * for the N elements or entries that the configuration removed ([removedByConfig]), or `→ no-op` when it removed
     * none.
     */
    private fun removeOpChip(
        configWroteRemove: Boolean,
        configRemoveEndLoc: Int,
        removedByConfig: Int,
        tooltipText: String,
        sm: SourceMap,
        ctx: LinkCtx,
    ): InlayHint? {
        if (!configWroteRemove) return null
        val text = if (removedByConfig > 0) "→ removed $removedByConfig" else "→ no-op"
        val part = InlayHintLabelPart(text).apply { tooltip = tooltip(tooltipText, ctx) }
        return hint(lspPosition(configRemoveEndLoc, sm), listOf(part), kind = null)
    }

    private fun containsPoison(value: EffectiveValue): Boolean = EffectiveValueHover.countPoisons(value) > 0
    // endregion

    // region Anchors
    /** The offset of the closing `}` of [record], one before its end, which is exclusive. */
    private fun closingBraceOffset(record: EffectiveRecord): Int = record.endLoc - 1

    /**
     * The position of [loc], clamped into the text of [sm]. The tree is current at the version of the document, but
     * an offset of another document can lie past the end of this one ([Positions.rangeFor]). The end of a record that a
     * rule contributed is one (the first TODO of [compute]). Without the clamp, `SourceMap.resolve` throws on the
     * request thread.
     */
    private fun lspPosition(loc: Int, sm: SourceMap): Position =
        Positions.toLspPosition(sm.resolve(loc.coerceIn(0, sm.sourceLength)))
    // endregion

    // region Label parts
    /**
     * The part [text], which navigates to the declaration of the property [propName] of [ownerScope], with the hover of
     * the property as its tooltip. It is a plain part when [ownerIndexed] is null, such as for an anonymous record.
     */
    private fun propertyPart(
        text: String,
        ownerScope: ExtensibleScope?,
        ownerIndexed: IndexedDecl<*>?,
        propName: String,
        propType: ResolvedType,
        index: SchemaIndex,
        ctx: LinkCtx,
    ): InlayHintLabelPart {
        val part = InlayHintLabelPart(text)
        if (ownerScope == null || ownerIndexed == null) return part
        val target = SchemaDecls.locationOfProperty(ownerScope, propName, index) ?: return part
        part.linkTo(target, ctx)
        part.tooltip = tooltip(SchemaDecls.formatPropertyHover(ownerScope, propName, propType, index), ctx)
        return part
    }

    /**
     * The part [text], which navigates to the declaration [indexed], with its hover as tooltip
     * ([SchemaDecls.formatScopeHover]). It is a plain part when [indexed] is null.
     */
    private fun singleDeclPart(text: String, indexed: IndexedDecl<*>?, ctx: LinkCtx): InlayHintLabelPart {
        val part = InlayHintLabelPart(text)
        if (indexed == null) return part
        part.linkTo(SchemaDecls.locationOfDecl(indexed), ctx)
        part.tooltip = tooltip(SchemaDecls.formatScopeHover(indexed, ctx.registry), ctx)
        return part
    }

    private fun InlayHintLabelPart.linkTo(target: Location, ctx: LinkCtx) {
        linkTo(target, ctx.preserveLocations)
    }

    private fun tooltip(content: String, ctx: LinkCtx): Either<String, MarkupContent> =
        when (ctx.tooltipFormat) {
            TooltipFormat.PlainText -> Either.forLeft(content)
            TooltipFormat.Markdown -> Either.forRight(MarkupContent(MarkupKind.MARKDOWN, content))
        }

    private fun hint(position: Position, parts: List<InlayHintLabelPart>, kind: InlayHintKind?): InlayHint =
        InlayHint(position, Either.forRight(parts)).apply {
            kind?.let { this.kind = it }
            this.paddingLeft = true
        }
    // endregion
}
