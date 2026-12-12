package xdl.lsp

import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.InlayHint
import org.eclipse.lsp4j.InlayHintLabelPart
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.jsonrpc.messages.Either
import xdl.eval.CompositionOp
import xdl.eval.CompositionOrigin
import xdl.eval.Provenance
import xdl.eval.ProvenanceSpan
import xdl.eval.WindowClip
import xdl.text.SourceMap

/**
 * The inlay hints of an effective view: a chip at the end of each span of its sidecar (`docs/specs/effective-view.md`
 * §5). A view shows them with no initialization option, since they are what a view is for. They read only the spans,
 * with no tree, unlike the hints of a configuration ([InlayHintProvider]).
 *
 * A chip whose span has one origin with a range navigates to it ([navigableLocation]), through [linkTo], as a hint of
 * a configuration does. Its label then starts with [CHIP_PREFIX]. A composed property and an activated extension have
 * a list of sites, and navigate as [siteLadderHint] says. The `⊖`, `⌊⌉` and `⚠` chips never navigate, and the hover of
 * their span holds their detail.
 *
 * A chip shows the basename of a document, with no layer and no union branch. A client may truncate a long chip, as
 * IntelliJ does. The hover of the span holds the layer and the branch ([EffectiveViewSpans.render]).
 */
internal object EffectiveViewInlays {

    /**
     * The prefix of the label of a chip that navigates.
     *
     * Deliberate: it is `@`, and not a bullseye glyph such as `◎`, which many monospace terminal fonts lack
     * (measurement not recorded). The hovers of a view and of a configuration keep their `— ` wording.
     */
    private const val CHIP_PREFIX = "@ "

    /** The text of a composed property's chip, after [CHIP_PREFIX] when the chip navigates. */
    private const val COMPOSED_LABEL = "composed"

    /** The text of an activated extension's chip that navigates nowhere. */
    private const val ACTIVATED_LABEL = "activated"

    /**
     * The chips of [spans], the spans of the view [viewUri] of the source document [sourceUri]. [resolve] gives the
     * location of a range of a document, and [preserveLocations] sets how a chip navigates ([linkTo]).
     *
     * TODO: Give an element or an entry chip the [CHIP_PREFIX] only when it navigates, as
     * `docs/specs/effective-view.md` §5 requires. Today [labelFor] gives it the prefix whether or not it navigates.
     */
    fun compute(
        spans: List<ProvenanceSpan>,
        sourceMap: SourceMap,
        sourceUri: String,
        viewUri: String,
        preserveLocations: Boolean,
        resolve: DocumentRangeResolver,
    ): List<InlayHint> =
        spans.map { span ->
            when {
                span is ProvenanceSpan.Property && span.provenance == Provenance.Composed ->
                    composedPropertyHint(span, spans, sourceMap, sourceUri, viewUri, preserveLocations, resolve)
                span is ProvenanceSpan.Extension ->
                    extensionActivationHint(span, sourceMap, sourceUri, viewUri, preserveLocations, resolve)
                else -> {
                    val target = navigableLocation(span, sourceUri, resolve)
                    hint(span.end, labelFor(span, navigable = target != null), target, sourceMap, preserveLocations)
                }
            }
        }

    /**
     * The location that the chip of [span] navigates to, or null when its payload has no single origin with a range.
     * [compute] gives a composed property and an extension span a list of sites instead.
     *
     * A user default gives the range of its rule. A preset gives the range of the leaf's assignment in the rule body,
     * and not the key of the preset that `docs/specs/presets-spec.md` §7 names. A `config` chip gives the range
     * written in the configuration ([sourceLocation]), and a schema default its declaration. An element or an entry
     * gives its location ([EffectiveViewSpans.elementOrEntryLocation]). A `removed`, a `window` and a `poison` span
     * give none.
     *
     * Deliberate: it is not [EffectiveViewSpans.originLocation], which serves a definition request and gives null for a
     * property, whose name resolves to its declaration in the schema. The chip of a property navigates to the origin of
     * its value, from another position than its name.
     */
    private fun navigableLocation(
        span: ProvenanceSpan,
        sourceUri: String,
        resolve: DocumentRangeResolver,
    ): Location? = when (span) {
        is ProvenanceSpan.Property -> when (val p = span.provenance) {
            is Provenance.UserDefault -> resolve.resolveIfLocated(p.documentName, p.loc, p.endLoc)
            is Provenance.Preset -> resolve.resolveIfLocated(p.documentName, p.loc, p.endLoc)
            // Deliberate: a `config` property with no range does not navigate to its declaration, as a schema
            // default does (`docs/specs/effective-view.md` §5).
            Provenance.Config -> sourceLocation(span.sourceLoc, span.sourceEndLoc, sourceUri, resolve)
            // A schema default has no contribution, and its declaration is its origin.
            Provenance.SchemaDefault ->
                span.declaration?.let { resolve(it.documentName, it.loc, it.endLoc) }
            // Not reached, since `compute` gives a composed property its list of sites.
            Provenance.Composed -> null
        }
        is ProvenanceSpan.Element -> EffectiveViewSpans.elementOrEntryLocation(span, sourceUri, resolve)
        is ProvenanceSpan.Entry -> EffectiveViewSpans.elementOrEntryLocation(span, sourceUri, resolve)
        is ProvenanceSpan.Removed, is ProvenanceSpan.Window, is ProvenanceSpan.Poison -> null
        // Not reached, since `compute` gives an extension span its list of sites.
        is ProvenanceSpan.Extension -> null
    }

    /**
     * The chip of a composed property, over the contribution sites of its value
     * ([EffectiveViewSpans.contributionSites]), which find-references on the property gives too. It is `@ composed`,
     * or `composed` with no site, and navigates as [siteLadderHint] says. Its fallback location is the seed of the
     * fold ([composedSeedLocation]), else the first site.
     */
    private fun composedPropertyHint(
        property: ProvenanceSpan.Property,
        spans: List<ProvenanceSpan>,
        sourceMap: SourceMap,
        sourceUri: String,
        viewUri: String,
        preserveLocations: Boolean,
        resolve: DocumentRangeResolver,
    ): InlayHint {
        val sites = EffectiveViewSpans.contributionSites(spans, property, sourceUri, resolve)
        return siteLadderHint(
            end = property.end,
            sites = sites,
            toLocation = { it },
            zeroLabel = COMPOSED_LABEL,
            singleLabel = { CHIP_PREFIX + COMPOSED_LABEL },
            multiLabel = { CHIP_PREFIX + COMPOSED_LABEL },
            fallbackLocation = { composedSeedLocation(spans, property, sourceUri, resolve) ?: sites.first() },
            sourceMap = sourceMap,
            viewUri = viewUri,
            preserveLocations = preserveLocations,
        )
    }

    /**
     * The location of the seed of the composed value of [property], or null when the fold has none. The seed is the
     * contribution that the value starts from, while a `prepend` or an `append` explains one element. The first element
     * of the seed stands for it, since the elements of one seed share its origin. It is one of the sites of
     * [composedPropertyHint], since both read [EffectiveViewSpans.directChildrenOf].
     */
    private fun composedSeedLocation(
        spans: List<ProvenanceSpan>,
        property: ProvenanceSpan.Property,
        sourceUri: String,
        resolve: DocumentRangeResolver,
    ): Location? {
        val seed = EffectiveViewSpans.directChildrenOf(spans, property).firstOrNull { child ->
            val op = when (child) {
                is ProvenanceSpan.Element -> child.op
                is ProvenanceSpan.Entry -> child.op
                else -> null
            }
            op == CompositionOp.SEED
        } ?: return null
        return EffectiveViewSpans.elementOrEntryLocation(seed, sourceUri, resolve)
    }

    /**
     * The chip of an activated extension, over its activation sites ([EffectiveViewSpans.extensionActivationSites]),
     * which find-references on its block name gives too. It navigates as [siteLadderHint] says. With no site it is
     * `activated`. With one it is `@ config` for the activation by the configuration, or `@ <document basename>` for
     * a rule's. With more it is `@ N activation sites`. Its fallback location is the activation by the configuration,
     * else the first site.
     */
    private fun extensionActivationHint(
        span: ProvenanceSpan.Extension,
        sourceMap: SourceMap,
        sourceUri: String,
        viewUri: String,
        preserveLocations: Boolean,
        resolve: DocumentRangeResolver,
    ): InlayHint {
        val sites = EffectiveViewSpans.extensionActivationSites(span, sourceUri, resolve)
        return siteLadderHint(
            end = span.end,
            sites = sites,
            toLocation = { it.location },
            zeroLabel = ACTIVATED_LABEL,
            singleLabel = { "$CHIP_PREFIX${it.label}" },
            multiLabel = { n -> "$CHIP_PREFIX$n activation sites" },
            fallbackLocation = {
                sites.firstOrNull { it.label == EffectiveViewSpans.CONFIG_SITE_LABEL }?.location ?: sites.first().location
            },
            sourceMap = sourceMap,
            viewUri = viewUri,
            preserveLocations = preserveLocations,
        )
    }

    /**
     * The chip at [end] over [sites], for a composed property and an activated extension
     * (`docs/specs/effective-view.md` §5):
     *
     * - with no site, [zeroLabel], which navigates nowhere;
     * - with one site, [singleLabel] of it, which navigates to it;
     * - with more, [multiLabel] of their count, whose `location` is [fallbackLocation]. Without [preserveLocations],
     *   its command is [InlayHintCommands.SHOW_REFERENCES] over every site, which a client shows as a list.
     */
    private fun <T> siteLadderHint(
        end: Int,
        sites: List<T>,
        toLocation: (T) -> Location,
        zeroLabel: String,
        singleLabel: (T) -> String,
        multiLabel: (Int) -> String,
        fallbackLocation: () -> Location,
        sourceMap: SourceMap,
        viewUri: String,
        preserveLocations: Boolean,
    ): InlayHint {
        val single = sites.singleOrNull()
        if (single != null) return hint(end, singleLabel(single), toLocation(single), sourceMap, preserveLocations)
        if (sites.isEmpty()) return hint(end, zeroLabel, null, sourceMap, preserveLocations)
        val position = positionAt(end, sourceMap)
        val part = InlayHintLabelPart(multiLabel(sites.size)).apply {
            location = fallbackLocation()
            if (!preserveLocations) {
                command = Command("${sites.size} references", InlayHintCommands.SHOW_REFERENCES, listOf(viewUri, position, sites.map(toLocation)))
            }
        }
        return InlayHint(position, Either.forRight<String, List<InlayHintLabelPart>>(listOf(part))).apply { paddingLeft = true }
    }

    /**
     * The range [sourceLoc] to [sourceEndLoc] of [sourceUri], or null when the span has no such range
     * (`docs/specs/effective-view.md` §3.5).
     */
    private fun sourceLocation(sourceLoc: Int, sourceEndLoc: Int, sourceUri: String, resolve: DocumentRangeResolver): Location? =
        resolve.resolveIfLocated(sourceUri, sourceLoc, sourceEndLoc)

    /** The label of the chip of [span], where [navigable] gives the prefix of a property chip ([compute]'s TODO). */
    private fun labelFor(span: ProvenanceSpan, navigable: Boolean): String = when (span) {
        is ProvenanceSpan.Property -> propertyLabel(span, navigable)
        is ProvenanceSpan.Element -> CHIP_PREFIX + opLabel(span.op, span.origin)
        is ProvenanceSpan.Entry -> CHIP_PREFIX + opLabel(span.op, span.origin)
        is ProvenanceSpan.Removed -> "⊖${span.items.size}"
        is ProvenanceSpan.Window -> windowChip(span.clip)
        is ProvenanceSpan.Poison -> "⚠"
        // Not reached, since `compute` gives an extension span its list of sites.
        is ProvenanceSpan.Extension -> ACTIVATED_LABEL
    }

    /**
     * The label of a property chip, after [CHIP_PREFIX] when [navigable]: `config`, `schema default`, or the basename
     * of the document of a user default or a preset. The name of the preset and the layer are in the hover.
     *
     * Deliberate: the chip has words of its own, and not those of the dump
     * ([xdl.eval.CompositionRendering.provenanceLabel]) or of the hover ([renderOrigin]), since a chip is terse.
     */
    private fun propertyLabel(span: ProvenanceSpan.Property, navigable: Boolean): String {
        val prefix = if (navigable) CHIP_PREFIX else ""
        return when (val provenance = span.provenance) {
            Provenance.Config -> prefix + "config"
            Provenance.SchemaDefault -> prefix + "schema default"
            is Provenance.UserDefault -> prefix + docBasename(provenance.documentName)
            is Provenance.Preset -> prefix + docBasename(provenance.documentName)
            // Not reached, since `compute` gives a composed property its list of sites.
            Provenance.Composed -> COMPOSED_LABEL
        }
    }

    /**
     * The label of an element or an entry chip, `<verb> by <origin>`, with the verb of [EffectiveValueHover.opVerb].
     * The origin is plain text ([EffectiveValueHover.originPlain]), since a client renders no markdown in a label. The
     * hover holds what the origin overrides and agrees with ([EffectiveValueHover.provenanceTail]).
     */
    private fun opLabel(op: CompositionOp, origin: CompositionOrigin): String =
        "${EffectiveValueHover.opVerb(op)} by ${EffectiveValueHover.originPlain(origin)}"

    /**
     * The label of a `window` chip: `⌊` for a floor that a `reset` sets, `⌉` for a lock that a `restrict` sets, or
     * both. A [WindowClip] clips at least one side.
     */
    private fun windowChip(clip: WindowClip): String = buildString {
        if (clip.floorOrigin != null) append("⌊")
        if (clip.lockOrigin != null) append("⌉")
    }

    private fun positionAt(loc: Int, sm: SourceMap): Position = Positions.toLspPosition(sm.resolve(loc.coerceAtLeast(0)))

    /**
     * The chip [text] at [loc]. With a [target], its label is a part that navigates there ([linkTo]), and with none, a
     * plain string.
     */
    private fun hint(loc: Int, text: String, target: Location?, sm: SourceMap, preserveLocations: Boolean): InlayHint {
        val position = positionAt(loc, sm)
        val label = if (target != null) {
            Either.forRight<String, List<InlayHintLabelPart>>(listOf(InlayHintLabelPart(text).apply { linkTo(target, preserveLocations) }))
        } else {
            Either.forLeft<String, List<InlayHintLabelPart>>(text)
        }
        return InlayHint(position, label).apply { paddingLeft = true }
    }
}
