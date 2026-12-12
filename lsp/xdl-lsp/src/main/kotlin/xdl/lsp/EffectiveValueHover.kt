package xdl.lsp

import org.eclipse.lsp4j.Hover
import xdl.eval.ActivationPath
import xdl.eval.CleanMapEntry
import xdl.eval.CompositionOp
import xdl.eval.CompositionOrigin
import xdl.eval.CompositionRendering
import xdl.eval.DefaultsEnvironment
import xdl.eval.EffectiveComposedList
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectiveComposition
import xdl.eval.EffectiveContainerContribution
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.EffectivePoison
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveProperty
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveValue
import xdl.eval.ElementProvenance
import xdl.eval.ExtensibleScope
import xdl.eval.MapCompositionEntry
import xdl.eval.PoisonContributor
import xdl.eval.PoisonedMapEntry
import xdl.eval.Provenance
import xdl.eval.ProvenanceSpan
import xdl.eval.ResolvedDefault
import xdl.eval.ResolvedType
import xdl.eval.SchemaRegistry
import xdl.eval.UnionCell
import xdl.eval.children
import xdl.eval.project
import xdl.eval.renderPrimitiveLiteral
import xdl.eval.renderTypeName
import xdl.text.SourceMap

/**
 * The hover of a node of the effective tree ([FoundNode]), in markdown. The types come from the cached tree, and the
 * `///` docs from [SchemaIndex], by the qname of the resolved type. It also holds the renderings of composed values
 * that the hover shares with the inlay hints, the code lens and the effective view. With one rendering, all four count
 * and label alike.
 */
internal object EffectiveValueHover {

    /**
     * The hover of [found], or null where it has nothing to show. [registry] is the registry of the universe of
     * [index]. With it, the resolved `///` doc references of a rendered doc become links
     * (`docs/specs/xdls-doc-references.md` §5), and with null they stay text.
     */
    fun compute(
        found: FoundNode,
        sourceMap: SourceMap,
        index: SchemaIndex,
        defaults: DefaultsEnvironment,
        registry: SchemaRegistry? = null,
    ): Hover? {
        val markdown = when (found) {
            is FoundNode.Property -> {
                val owner = found.owner as? ExtensibleScope
                val header = SchemaDecls.formatPropertyHover(
                    owner,
                    found.property.name,
                    found.property.type,
                    index,
                    renderPropertyValueTail(found.property, owner, found.ownerPosition, defaults),
                    DocLinks.forProperty(found.property.name, owner, registry, index),
                )
                header + renderCompositionBody(found.property.value).orEmpty()
            }
            is FoundNode.RecordName -> renderScope(found.record.type, found.position, index, defaults, registry)
            is FoundNode.RecordOpening -> renderScope(found.record.type, found.position, index, defaults, registry)
            is FoundNode.ExtensionName ->
                renderScope(found.extension.record.type, found.position, index, defaults, registry)
            is FoundNode.ListOpening -> renderList(found)
            is FoundNode.MapOpening -> renderMap(found)
            is FoundNode.PrimitiveBody -> renderPrimitive(found)
            is FoundNode.DefaultsEntryHead -> scopeHoverForEntryHead(found, index, registry)
            is FoundNode.ComposedListOpening -> renderComposedOpening(found.list)
            is FoundNode.ComposedMapOpening -> renderComposedOpening(found.map)
            is FoundNode.CompositionElement -> renderCompositionElement(found)
            is FoundNode.CompositionEntry -> renderCompositionEntry(found)
            is FoundNode.PoisonEntry -> renderPoisonLine(found.entry.contributors, found.entry.detail)
            is FoundNode.PoisonValue -> renderPoisonLine(found.poison.contributors, found.poison.detail)
        }
        return markdownHover(markdown, Positions.rangeFor(found.loc, found.endLoc, sourceMap))
    }

    // region Scope and value hovers
    /**
     * The hover of a root, a record or an extension, with a section "Defaults in effect" ([withDefaultsSection]) that
     * names the user defaults that reach its body. [position] is the position of the body on the rule path
     * (`docs/specs/composable-defaults-spec.md` §7.2). Below a root, the defaults that reach a position are not those
     * that a rule headed by [type] wrote. For example, `t { dep { version "1" } }` keys its leaf at `(T, [dep:Dep])`,
     * which a read by the record type `Dep` misses. At a root, the two are the same.
     */
    private fun renderScope(
        type: ResolvedType,
        position: ActivationPath?,
        index: SchemaIndex,
        defaults: DefaultsEnvironment,
        registry: SchemaRegistry?,
    ): String? {
        val scope = type as? ExtensibleScope ?: return null
        val indexed = index.findAnyByQName(scope.qname) ?: return null
        return withDefaultsSection(
            SchemaDecls.formatScopeHover(indexed, registry, DocLinks.of(indexed, registry, index)),
            DefaultsPosition.cellsReaching(defaults, position, scope),
        )
    }

    /**
     * The hover of a component of a rule head: the trait that it names, for a trait-headed rule, or else the scope of
     * the rule ([SchemaIndex.indexedForEntryHead]).
     */
    private fun scopeHoverForEntryHead(
        found: FoundNode.DefaultsEntryHead,
        index: SchemaIndex,
        registry: SchemaRegistry?,
    ): String? =
        index.indexedForEntryHead(found.entry, found.component)
            ?.let { SchemaDecls.formatScopeHover(it, registry, DocLinks.of(it, registry, index)) }

    private fun renderList(found: FoundNode.ListOpening): String {
        val typeStr = renderTypeName(found.list.type)
        val count = found.list.elements.size
        return "`$typeStr` *($count ${if (count == 1) "element" else "elements"})*"
    }

    private fun renderMap(found: FoundNode.MapOpening): String {
        val typeStr = renderTypeName(found.map.type)
        val count = found.map.entries.size
        return "`$typeStr` *($count ${if (count == 1) "entry" else "entries"})*"
    }

    /** The hover of a composed container's opening bracket: its type and [composedTail], then its rows. */
    private fun renderComposedOpening(composition: EffectiveComposition): String =
        "`${renderTypeName(composition.type)}` ${composedTail(composition)}" +
            renderCompositionBody(composition).orEmpty()

    private fun renderPrimitive(found: FoundNode.PrimitiveBody): String {
        val typeStr = renderTypeName(found.primitive.type)
        return "`$typeStr` = ${renderPrimitiveLiteral(found.primitive.value)}"
    }
    // endregion

    // region Property header tails
    /**
     * The tail of the header of a property hover, or null for a record, a plain container or a rule. A scalar takes
     * ` = <value> — <provenance>` with a possible overrides clause ([renderScalarValueTail]). A composed container
     * takes [composedTail], and so does the container property of a rule, through its projection. A poison takes
     * `— ⚠ conflicting defaults`.
     */
    private fun renderPropertyValueTail(
        property: EffectiveProperty,
        owner: ExtensibleScope?,
        ownerPosition: ActivationPath?,
        defaults: DefaultsEnvironment,
    ): String? = when (val value = property.value) {
        is EffectivePrimitive ->
            renderScalarValueTail(value, property.provenance, owner, ownerPosition, property.name, defaults)
        is EffectiveComposition -> composedTail(value)
        is EffectivePoison -> "— ⚠ conflicting defaults"
        // The container property of a rule body is source and not a view (`EffectiveContainerContribution`), so the
        // tail is read from its projection (`docs/specs/composable-defaults-spec.md` §8). The projection marks every
        // element as written in this document, so no filter by origin applies.
        is EffectiveContainerContribution -> (value.project() as? EffectiveComposition)?.let { composedTail(it) }
        else -> null
    }

    /**
     * The line `— composed from N contribution(s)` of [composition], with [distinctOriginCount] as `N`.
     */
    internal fun composedTail(composition: EffectiveComposition): String = composedTail(distinctOriginCount(composition))

    /**
     * The line of [composedTail] for a count of distinct origins that the caller has computed already. A caller that
     * also shows the count passes it, such as the composed-property chip of [InlayHintProvider].
     */
    internal fun composedTail(distinctOrigins: Int): String =
        "— composed from $distinctOrigins ${CompositionRendering.contributionWord(distinctOrigins)}"

    /**
     * The tail ` = <value> — <provenance>[; overrides ...]` of the header of a scalar property's hover. A value written
     * in the configuration adds the clause of [overridesClause], which names the default that it overrides.
     *
     * [CompositionRendering.provenanceLabel] covers every provenance, a schema default and a user default included,
     * though no cursor reaches a ghost ([isGhost]).
     */
    private fun renderScalarValueTail(
        primitive: EffectivePrimitive,
        provenance: Provenance,
        owner: ExtensibleScope?,
        ownerPosition: ActivationPath?,
        propName: String,
        defaults: DefaultsEnvironment,
    ): String {
        val overrides = (provenance as? Provenance.Config)?.let { overridesClause(owner, ownerPosition, propName, defaults) }
        return buildString {
            append("= ").append(renderPrimitiveLiteral(primitive.value))
            append(" — ").append(CompositionRendering.provenanceLabel(provenance))
            overrides?.let { append("; ").append(it) }
        }
    }

    /**
     * The clause `overrides \`<doc-basename>\` (<layer> default)`, when [defaults] has a [ResolvedDefault] or a
     * [UnionCell] for [propName] that reaches [ownerPosition] (`docs/specs/composable-defaults-spec.md` §7.2), and null
     * otherwise. [owner] serves only when there is no position. A poisoned, composed or presence cell gives no clause.
     */
    private fun overridesClause(
        owner: ExtensibleScope?,
        ownerPosition: ActivationPath?,
        propName: String,
        defaults: DefaultsEnvironment,
    ): String? {
        val cells = DefaultsPosition.cellsReaching(defaults, ownerPosition, owner)
        val (documentName, layer) = when (val cell = cells[propName]) {
            is ResolvedDefault -> cell.documentName to cell.layer
            is UnionCell -> cell.documentName to cell.layer
            else -> return null
        }
        return "overrides `${docBasename(documentName)}` ($layer default)"
    }
    // endregion

    // region Contribution counts
    /**
     * The origins that the live entries of [map] name. A clean entry gives its controlling origin. When its value is a
     * nested composition, the fold of one key, which has no single origin ([CleanMapEntry]), it gives the origins of
     * that fold, recursively. A poisoned entry resolved to no value and gives none, and its `⚠` marker shows it.
     *
     * Deliberate: it recurses into a nested fold, and does not drop it. A map whose every key composes by key would
     * otherwise count 0 contributions.
     *
     * Deliberate: it is `internal`, and not `private`, though only [compositionOrigins] calls it. Its reason is not
     * recorded.
     */
    internal fun mapEntryOrigins(map: EffectiveComposedMap): List<CompositionOrigin> =
        map.entries.flatMap { entry ->
            when (entry) {
                is CleanMapEntry -> when (val value = entry.value) {
                    is EffectiveComposition -> compositionOrigins(value)
                    else -> listOfNotNull(entry.provenance?.origin)
                }
                is PoisonedMapEntry -> emptyList()
            }
        }

    /**
     * The origins that the fold of [composition] names. They are the origin of each live element or entry
     * ([mapEntryOrigins] for a map), and the `addedBy` of each removed element or entry. A value that a `remove` drops
     * is a contribution too. A list has no recursion, since the provenance of an element is not null even when its
     * value is a fold.
     */
    private fun compositionOrigins(composition: EffectiveComposition): List<CompositionOrigin> = when (composition) {
        is EffectiveComposedList -> composition.elements.map { it.provenance.origin } + composition.removed.map { it.addedBy }
        is EffectiveComposedMap -> mapEntryOrigins(composition) + composition.removed.map { it.addedBy }
    }

    /**
     * The `N` of `— composed from N contribution(s)`: the count of the distinct origins of [composition]
     * ([compositionOrigins]), compared by their labels ([CompositionRendering.originSuffix]).
     */
    internal fun distinctOriginCount(composition: EffectiveComposition): Int =
        compositionOrigins(composition).map { CompositionRendering.originSuffix(it) }.distinct().size

    /**
     * The count of poisons, an [EffectivePoison] or a [PoisonedMapEntry], under [value]. The walk reads the live
     * elements and entries only, since a `remove` drops a poison from the projection.
     *
     * A record reads its properties and activations, and a poisoned entry of a composed map counts as one. Every other
     * value descends by [EffectiveValue.children], with no projection of the container property of a rule, and
     * [EffectiveValue.children] does not expand an [EffectiveDefaultsEntry].
     */
    internal fun countPoisons(value: EffectiveValue): Int = when (value) {
        is EffectivePoison -> 1
        is EffectiveRecord -> value.properties.sumOf { countPoisons(it.value) } +
            value.activeExtensions.sumOf { countPoisons(it.record) }
        is EffectiveComposedMap -> value.entries.sumOf { entry ->
            when (entry) {
                is PoisonedMapEntry -> 1
                is CleanMapEntry -> countPoisons(entry.value)
            }
        }
        else -> value.children(projectContainerContribution = false).sumOf { countPoisons(it) }
    }
    // endregion

    // region Composition tables
    /**
     * The number of element or entry rows that a table shows before its `… N more contribution(s)` row. The `removed:`
     * rows and that row do not count.
     */
    private const val MAX_COMPOSITION_ROWS = 8

    /**
     * The fenced block after the header of a composed or poisoned property's hover, or null for every other value. Its
     * rows take the words of the dump (`docs/specs/composable-defaults-spec.md` §8) from [CompositionRendering], as
     * [xdl.eval.EffectiveDefinitionDumper] does. They add the suffix ` — <op>` ([opSuffixFor]), which the dump does not
     * show.
     */
    private fun renderCompositionBody(value: EffectiveValue): String? = when (value) {
        is EffectiveComposedList -> fencedBlock(composedListRows(value))
        is EffectiveComposedMap -> fencedBlock(composedMapRows(value))
        // A poison that is the value of the property. A cursor on a nested poison gives a `FoundNode.PoisonValue` or a
        // `FoundNode.PoisonEntry` instead, which `renderPoisonLine` renders.
        is EffectivePoison -> fencedBlock(listOf(CompositionRendering.inlinePoison(value.contributors) + " " + value.detail))
        // The container property of a rule renders its projection, as in `renderPropertyValueTail`.
        is EffectiveContainerContribution -> renderCompositionBody(value.project())
        else -> null
    }

    private fun fencedBlock(lines: List<String>): String = "\n\n```\n" + lines.joinToString("\n") + "\n```"

    /**
     * The rows of [list]: at most [MAX_COMPOSITION_ROWS] element rows, a `… N more` row, then every `removed:` row and
     * the rows of the window clip. The suffixes are those of `appendComposedListChildren` in
     * [xdl.eval.EffectiveDefinitionDumper], with [docBasename] in place of the document name.
     */
    private fun composedListRows(list: EffectiveComposedList): List<String> {
        if (list.elements.isEmpty() && list.removed.isEmpty()) return listOf("(empty)")
        val showType = CompositionRendering.showsBranchForChildren(list.type)
        val rows = mutableListOf<String>()
        list.elements.take(MAX_COMPOSITION_ROWS).forEachIndexed { index, element ->
            rows += "[$index]: " + composedElementLine(element.value, element.provenance, showType)
        }
        moreRow(list.elements.size)?.let { rows += it }
        list.removed.forEach { removed ->
            rows += removedRow(CompositionRendering.compactValue(removed.value), removed.removedBy, removed.addedBy)
        }
        list.windowClip?.let { rows += CompositionRendering.windowClipLines(it, ::docBasename) }
        return rows
    }

    /**
     * The rows of [map], laid out as in [composedListRows] with a key on each row (`appendComposedMapChildren` in
     * [xdl.eval.EffectiveDefinitionDumper]).
     */
    private fun composedMapRows(map: EffectiveComposedMap): List<String> {
        if (map.entries.isEmpty() && map.removed.isEmpty()) return listOf("(empty)")
        val showType = CompositionRendering.showsBranchForChildren(map.type)
        val rows = mutableListOf<String>()
        map.entries.take(MAX_COMPOSITION_ROWS).forEach { entry ->
            rows += "${CompositionRendering.mapKeyLiteral(entry.key)}: " + composedEntryLine(entry, showType)
        }
        moreRow(map.entries.size)?.let { rows += it }
        map.removed.forEach { removed ->
            rows += removedRow(CompositionRendering.mapKeyLiteral(removed.key), removed.removedBy, removed.addedBy)
        }
        map.windowClip?.let { rows += CompositionRendering.windowClipLines(it, ::docBasename) }
        return rows
    }

    /**
     * The `… N more contribution(s)` row of a table of [liveRows] rows, or null when [MAX_COMPOSITION_ROWS] shows them
     * all.
     */
    private fun moreRow(liveRows: Int): String? {
        if (liveRows <= MAX_COMPOSITION_ROWS) return null
        val remaining = liveRows - MAX_COMPOSITION_ROWS
        return "… $remaining more ${CompositionRendering.contributionWord(remaining)}"
    }

    /** The `removed:` row of the element or key [removed], which [removedBy] removed after [addedBy] added it. */
    private fun removedRow(removed: String, removedBy: CompositionOrigin, addedBy: CompositionOrigin): String =
        "removed: " + removed +
            " (removed by " + CompositionRendering.originSuffix(removedBy, ::docBasename) +
            "; added by " + CompositionRendering.originSuffix(addedBy, ::docBasename) + ")"

    private fun composedElementLine(value: EffectiveValue, provenance: ElementProvenance, showType: Boolean): String =
        CompositionRendering.composedValueTail(value, CompositionRendering.originSuffix(provenance.origin, ::docBasename), showType) +
            opSuffixFor(value, provenance)

    private fun composedEntryLine(entry: MapCompositionEntry, showType: Boolean): String = when (entry) {
        is CleanMapEntry ->
            CompositionRendering.composedValueTail(entry.value, CompositionRendering.entrySuffix(entry, ::docBasename), showType) +
                opSuffixFor(entry.value, entry.provenance)
        is PoisonedMapEntry -> CompositionRendering.inlinePoison(entry.contributors)
    }

    /**
     * The suffix ` — <op>` of a row, which only the hover shows. It is empty with no [provenance], and for a nested
     * composition, whose tail `<Type> (composed)` stands in for an op. It is empty for a poison too, which takes the
     * inline form of a poison.
     */
    private fun opSuffixFor(value: EffectiveValue, provenance: ElementProvenance?): String =
        if (provenance != null && value !is EffectiveComposition && value !is EffectivePoison) {
            " — ${provenance.op.name.lowercase()}"
        } else {
            ""
        }
    // endregion

    // region Element, entry and poison one-liners
    /**
     * The past-tense verb of [op] in the one-liner of an element or an entry, such as `appended` in
     * `[1]: "-Xmx4g" — appended by ...`. It is `internal` so that the chips of the effective view
     * ([EffectiveViewInlays]) use the same verbs.
     */
    internal fun opVerb(op: CompositionOp): String = when (op) {
        CompositionOp.SEED -> "seeded"
        CompositionOp.PREPEND -> "prepended"
        CompositionOp.APPEND -> "appended"
        CompositionOp.PUT -> "put"
    }

    /**
     * The plain-text label of [origin], `config` or the base name of the document of a rule, with no layer. The chips
     * of [EffectiveViewInlays] show it, since an inlay label renders no markdown. [originLabel] is the markdown form,
     * with the layer, for a hover.
     */
    internal fun originPlain(origin: CompositionOrigin): String = when (origin) {
        CompositionOrigin.Config -> "config"
        is CompositionOrigin.Contribution -> docBasename(origin.documentName)
    }

    /**
     * The label of [origin] in the one-liner of an element or an entry, `config` or `` `<doc-basename>` (<layer>) ``.
     * It differs from the label of the tables, [CompositionRendering.originSuffix], which keeps the words of the dump
     * (`docs/specs/composable-defaults-spec.md` §8).
     */
    private fun originLabel(origin: CompositionOrigin): String = when (origin) {
        CompositionOrigin.Config -> "config"
        is CompositionOrigin.Contribution -> "`${docBasename(origin.documentName)}` (${origin.layer})"
    }

    /**
     * The tail `<verb> by <origin>[; overrides ...][; also ...]` of the one-liner of an element or an entry. The hover
     * of the effective view reads it too, from a [ProvenanceSpan.Element] or a [ProvenanceSpan.Entry] of the sidecar.
     * That hover writes no value before it, since the text of the view shows the value at that span.
     */
    internal fun provenanceTail(
        op: CompositionOp,
        origin: CompositionOrigin,
        overrides: List<CompositionOrigin> = emptyList(),
        agrees: List<CompositionOrigin> = emptyList(),
    ): String {
        val overridesClause = if (overrides.isEmpty()) "" else "; overrides " + overrides.joinToString(", ") { originLabel(it) }
        val agreesClause = agrees.joinToString("") { "; also " + originLabel(it) }
        return "${opVerb(op)} by ${originLabel(origin)}$overridesClause$agreesClause"
    }

    /**
     * The literal of the value of a composed element or entry. The value is a primitive, except for a
     * [FoundNode.CompositionEntry] found on its key, which [CompositionRendering.compactValue] renders.
     */
    private fun elementValueLiteral(value: EffectiveValue): String = when (value) {
        is EffectivePrimitive -> renderPrimitiveLiteral(value.value)
        else -> CompositionRendering.compactValue(value)
    }

    /** The one-liner of an element, such as `[1]: "-Xmx4g" — appended by \`settings.gradle.xdl\` (settings)`. */
    private fun renderCompositionElement(found: FoundNode.CompositionElement): String {
        val element = found.list.elements[found.index]
        return "[${found.index}]: ${elementValueLiteral(element.value)} — " + provenanceTail(element.provenance.op, element.provenance.origin)
    }

    /**
     * The one-liner of a map entry, `` `<key>`: <value> — put by `<doc>` (<layer>)[; overrides ...][; also ...] ``,
     * with the `overrides` and `agrees` of the entry.
     */
    private fun renderCompositionEntry(found: FoundNode.CompositionEntry): String {
        val entry = found.entry
        // `findInCleanMapEntry` builds this node only for an entry whose provenance is not null.
        val provenance = entry.provenance ?: error("a CompositionEntry FoundNode always wraps a resolved entry")
        return "`${CompositionRendering.mapKeyLiteral(entry.key)}`: ${elementValueLiteral(entry.value)} — " +
            provenanceTail(provenance.op, provenance.origin, entry.overrides, entry.agrees)
    }

    /**
     * The line `⚠ conflicting defaults: <a> vs <b> (<detail>)[; escapes: ...]` of a poison, with the contributors
     * joined as [CompositionRendering.inlinePoison] joins them. The form of the dump, `(poisoned: a vs b)`, leaves out
     * [detail], which the hover has room for. A [ProvenanceSpan.Poison] of the effective view carries [escapes] too
     * (`docs/specs/effective-view.md` §4), and [EffectiveViewSpans] renders it with this function.
     */
    internal fun renderPoisonLine(contributors: List<PoisonContributor>, detail: String, escapes: List<String> = emptyList()): String {
        val escapesClause = if (escapes.isEmpty()) "" else "; escapes: " + escapes.joinToString(", ")
        return "⚠ conflicting defaults: " + contributors.joinToString(" vs ") { it.label } + " ($detail)$escapesClause"
    }
    // endregion
}
