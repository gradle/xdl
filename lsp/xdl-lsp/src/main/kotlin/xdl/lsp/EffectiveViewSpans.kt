package xdl.lsp

import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import xdl.eval.CompositionOrigin
import xdl.eval.CompositionRendering
import xdl.eval.Provenance
import xdl.eval.ProvenanceSpan

/**
 * A resolver of the range [loc] to [endLoc] of the document [documentName] to a [Location], which gives null when the
 * range does not resolve. The [Coordinator] passes its cross-file `LocationResolver`.
 */
internal typealias DocumentRangeResolver = (documentName: String, loc: Int, endLoc: Int) -> Location?

/** Whether [loc] and [endLoc] are both offsets. A range that was not recorded carries `-1`. */
internal fun isLocated(loc: Int, endLoc: Int): Boolean = loc >= 0 && endLoc >= 0

/** The [Location] of the range [loc] to [endLoc] of [documentName], or null when that range is not [isLocated]. */
internal fun DocumentRangeResolver.resolveIfLocated(documentName: String, loc: Int, endLoc: Int): Location? =
    if (isLocated(loc, endLoc)) this(documentName, loc, endLoc) else null

/**
 * The spans of an effective view under a cursor, with their hover, their definition and their reference sites
 * (`docs/specs/effective-view.md` §5). It serves a view as [EffectiveValueFinder] and [EffectiveValueHover] serve a
 * configuration, but from the spans of the sidecar, since the server never evaluates a view. A span carries each fact
 * that a surface shows (§4), and a lookup is a scan of ranges with no tree.
 */
internal object EffectiveViewSpans {

    /** The label of the configuration's activation site among [extensionActivationSites]. */
    internal const val CONFIG_SITE_LABEL = "config"

    /**
     * The spans whose range holds [cursor], an offset into the text of the view, narrowest first. Spans of the same
     * width keep the order of [spans]. The `removed`, `window` and `poison` spans of a composed container share its
     * one-character anchor (`docs/specs/effective-view.md` §3.6 and §4). The span of an element encloses the spans of
     * the names that it renders. Hover shows every span, and the definition takes the first with an origin, the
     * narrowest.
     */
    fun at(spans: List<ProvenanceSpan>, cursor: Int): List<ProvenanceSpan> =
        spans.filter { cursor >= it.start && cursor < it.end }.sortedBy { it.end - it.start }

    /**
     * The hover markdown of [spans], a result of [at], with one section for each span, or null when no span has one.
     * It uses the words of the hover of a configuration ([EffectiveValueHover.provenanceTail],
     * [EffectiveValueHover.renderPoisonLine]) and of [CompositionRendering].
     */
    fun render(spans: List<ProvenanceSpan>): String? =
        spans.map(::renderOne).filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }?.joinToString("\n\n")

    private fun renderOne(span: ProvenanceSpan): String = when (span) {
        is ProvenanceSpan.Property ->
            // The hover names the declaring document, which the terse chip of `EffectiveViewInlays` leaves out.
            "— " + CompositionRendering.provenanceLabel(span.provenance) + (span.branch?.let { " ($it)" } ?: "") +
                (span.declaration?.let { "\ndeclared in " + docBasename(it.documentName) } ?: "")
        is ProvenanceSpan.Element -> "— " + EffectiveValueHover.provenanceTail(span.op, span.origin)
        is ProvenanceSpan.Entry -> "— " + EffectiveValueHover.provenanceTail(span.op, span.origin, span.overrides, span.agrees)
        is ProvenanceSpan.Removed -> span.items.joinToString("\n") { item ->
            "removed: ${item.display} (removed by ${CompositionRendering.originSuffix(item.removedBy, ::docBasename)}" +
                "; added by ${CompositionRendering.originSuffix(item.addedBy, ::docBasename)})"
        }
        is ProvenanceSpan.Window -> CompositionRendering.windowClipLines(span.clip, ::docBasename).joinToString("\n")
        is ProvenanceSpan.Poison -> EffectiveValueHover.renderPoisonLine(span.contributors, span.detail, span.escapes)
        is ProvenanceSpan.Extension -> renderExtensionActivation(span)
    }

    /**
     * The hover lines of an extension span: `activated by config` when the activation by the configuration has a
     * range, then one `activated by <origin>` line for each rule ([xdl.eval.ActivationOrigin]). It writes each origin
     * by [CompositionRendering.originSuffix], through a [CompositionOrigin] built from the fields of the activation,
     * as the lines of a `removed` span do.
     */
    private fun renderExtensionActivation(span: ProvenanceSpan.Extension): String {
        val lines = mutableListOf<String>()
        if (isLocated(span.configLoc, span.configEndLoc)) {
            lines += "activated by " + CompositionRendering.originSuffix(CompositionOrigin.Config)
        }
        for (a in span.activators) {
            val origin = CompositionOrigin.Contribution(a.documentName, a.layer, rank = 0, scope = null, loc = a.loc, endLoc = a.endLoc)
            lines += "activated by " + CompositionRendering.originSuffix(origin, ::docBasename)
        }
        return lines.joinToString("\n")
    }

    /**
     * The location of the origin of [span], for a definition request on a value of the view, or null when [span] has
     * none (`docs/specs/effective-view.md` §5). An element or an entry gives the rule that contributed it
     * ([contributionLocation]), and none when it is written in the configuration. A poison gives its first contributor
     * that names a document. A `removed` or a `window` span names no single origin.
     *
     * A property or an extension span gives null, since a definition request on a name resolves to its declaration in
     * the schema. The caller resolves that declaration. The activation sites of an extension are a list, which
     * [extensionActivationSites] gives to references.
     */
    fun originLocation(span: ProvenanceSpan, resolve: DocumentRangeResolver): Location? = when (span) {
        is ProvenanceSpan.Element -> contributionLocation(span.origin, resolve)
        is ProvenanceSpan.Entry -> contributionLocation(span.origin, resolve)
        is ProvenanceSpan.Poison -> span.contributors.firstNotNullOfOrNull { c ->
            c.documentName?.let { resolve.resolveIfLocated(it, c.loc, c.endLoc) }
        }
        is ProvenanceSpan.Property, is ProvenanceSpan.Removed, is ProvenanceSpan.Window, is ProvenanceSpan.Extension -> null
    }

    /**
     * The location of [origin] when it is a contribution with a range, or null for the configuration and for an
     * origin with no range. The origin of an element or an entry of a rule has the range of the contributing
     * assignment. The resolver of [Coordinator] clamps an offset ([Positions.rangeFor]), so a range of `-1` would give
     * the start of the document.
     */
    internal fun contributionLocation(origin: CompositionOrigin, resolve: DocumentRangeResolver): Location? =
        (origin as? CompositionOrigin.Contribution)?.let { resolve.resolveIfLocated(it.documentName, it.loc, it.endLoc) }

    // region Contribution sites of a composed property
    // Find-references on a composed property gives these sites (`Coordinator.computeEffectiveViewReferences`), and its
    // chip offers them (`EffectiveViewInlays`), so that the two give the same sites.

    /**
     * The spans directly in the composed value of [property]: its elements and entries, and its `removed`, `window`
     * and `poison` spans.
     *
     * Deliberate: it reads the ranges of [spans], and not their order. The renderer appends a property span before its
     * value, and an element or entry span after its subtree. The spans of a nested property then come between
     * [property] and its elements in that order.
     *
     * It sorts the spans by start, an order in which a span comes before every span that it encloses, then:
     *
     * 1. A stack of open elements and entries gives each span its innermost enclosing element or entry, or none at the
     *    root level. Only an element or an entry encloses a span, since a property span covers only its name. The
     *    elements of a nested composed property then have the enclosing element of that property, and not the
     *    property.
     * 2. The children of [property] are the spans after it, other than property spans, with the same enclosing
     *    element as [property]. They stop at the next property span with that enclosing element, so that a composed
     *    sibling keeps its own elements.
     */
    internal fun directChildrenOf(spans: List<ProvenanceSpan>, property: ProvenanceSpan.Property): List<ProvenanceSpan> {
        val sorted = spans.sortedBy { it.start }
        val propertyIndex = sorted.indexOfFirst { it === property }
        if (propertyIndex < 0) return emptyList()

        // The index in `sorted` of the innermost element or entry that encloses each span, or -1 at the root level.
        val parentIndex = IntArray(sorted.size)
        val openContainers = ArrayDeque<Int>()
        for (i in sorted.indices) {
            val span = sorted[i]
            while (openContainers.isNotEmpty() && sorted[openContainers.last()].end <= span.start) openContainers.removeLast()
            parentIndex[i] = openContainers.lastOrNull() ?: -1
            if (span is ProvenanceSpan.Element || span is ProvenanceSpan.Entry) openContainers.addLast(i)
        }

        val parent = parentIndex[propertyIndex]
        var boundary = Int.MAX_VALUE
        for (i in propertyIndex + 1 until sorted.size) {
            val span = sorted[i]
            if (span is ProvenanceSpan.Property && parentIndex[i] == parent) {
                boundary = span.start
                break
            }
        }
        val children = mutableListOf<ProvenanceSpan>()
        for (i in propertyIndex + 1 until sorted.size) {
            val span = sorted[i]
            if (span.start >= boundary) break
            if (span !is ProvenanceSpan.Property && parentIndex[i] == parent) children += span
        }
        return children
    }

    /**
     * The composed property whose [directChildrenOf] holds the element or entry [target], or null when none does. It
     * compares the spans by identity, which keeps apart two spans with equal fields.
     */
    internal fun ownerOf(spans: List<ProvenanceSpan>, target: ProvenanceSpan): ProvenanceSpan.Property? =
        spans.asSequence()
            .filterIsInstance<ProvenanceSpan.Property>()
            .filter { it.provenance == Provenance.Composed }
            .firstOrNull { candidate -> directChildrenOf(spans, candidate).any { it === target } }

    /**
     * The composed property that a references request at [cursor] reads, only from the narrowest span at [cursor]. A
     * property span gives itself when it is composed, and null otherwise. A cursor on the name of a plain property
     * then never reads the composed property that encloses it. An element or an entry gives its owner ([ownerOf]),
     * the nearest composed property, since [at] gives the narrowest span first. Any other span gives null.
     */
    internal fun composedPropertyAt(spans: List<ProvenanceSpan>, cursor: Int): ProvenanceSpan.Property? =
        when (val hit = at(spans, cursor).firstOrNull()) {
            is ProvenanceSpan.Property -> hit.takeIf { it.provenance == Provenance.Composed }
            is ProvenanceSpan.Element -> ownerOf(spans, hit)
            is ProvenanceSpan.Entry -> ownerOf(spans, hit)
            else -> null
        }

    /**
     * The contribution sites of the composed value of [property], in fold order, with the first site at each start in
     * a document. Each span directly in the value ([directChildrenOf]) gives:
     *
     * - an element or an entry, its location ([elementOrEntryLocation]);
     * - a `removed` span, the origins that removed and added each item, for a rule ([contributionLocation]);
     * - a `window` or a `poison` span, none, since it marks no place that set the value.
     */
    internal fun contributionSites(
        spans: List<ProvenanceSpan>,
        property: ProvenanceSpan.Property,
        sourceUri: String,
        resolve: DocumentRangeResolver,
    ): List<Location> {
        val seen = HashSet<Pair<String, Position>>()
        val out = mutableListOf<Location>()
        fun offer(location: Location?) {
            if (location != null && seen.add(location.uri to location.range.start)) out += location
        }
        for (child in directChildrenOf(spans, property)) {
            when (child) {
                is ProvenanceSpan.Element -> offer(elementOrEntryLocation(child, sourceUri, resolve))
                is ProvenanceSpan.Entry -> offer(elementOrEntryLocation(child, sourceUri, resolve))
                is ProvenanceSpan.Removed -> child.items.forEach {
                    offer(contributionLocation(it.removedBy, resolve))
                    offer(contributionLocation(it.addedBy, resolve))
                }
                else -> {}
            }
        }
        return out
    }

    /**
     * The location of the element or the entry [span]: the contribution of its rule ([contributionLocation]).
     * Otherwise it is its range in the source document [sourceUri] when it is written in the configuration
     * ([configSourceLocation]). It is null for any other span.
     */
    internal fun elementOrEntryLocation(span: ProvenanceSpan, sourceUri: String, resolve: DocumentRangeResolver): Location? = when (span) {
        is ProvenanceSpan.Element -> contributionLocation(span.origin, resolve)
            ?: configSourceLocation(span.origin, span.sourceLoc, span.sourceEndLoc, sourceUri, resolve)
        is ProvenanceSpan.Entry -> contributionLocation(span.origin, resolve)
            ?: configSourceLocation(span.origin, span.sourceLoc, span.sourceEndLoc, sourceUri, resolve)
        else -> null
    }

    /**
     * The range [sourceLoc] to [sourceEndLoc] of [sourceUri], when [origin] is the configuration and the range
     * [isLocated]. The span of an element or an entry of a rule has no such range (`docs/specs/effective-view.md`
     * §3.5), and the test of [origin] states that rule here.
     */
    internal fun configSourceLocation(
        origin: CompositionOrigin,
        sourceLoc: Int,
        sourceEndLoc: Int,
        sourceUri: String,
        resolve: DocumentRangeResolver,
    ): Location? = if (origin == CompositionOrigin.Config) resolve.resolveIfLocated(sourceUri, sourceLoc, sourceEndLoc) else null
    // endregion

    // region Extension activation (0/1/N ladder)
    // The activation sites of an extension span. Find-references on its block name gives them, and its chip offers
    // them, so that the two give the same sites.

    /** One activation site, whose [label] is [CONFIG_SITE_LABEL] or the basename of the document of the rule. */
    internal data class ExtensionActivationSite(val label: String, val location: Location)

    /**
     * The activation sites of the extension [span]: the activation by the configuration, when it has a range, then the
     * activation by each rule ([xdl.eval.ActivationOrigin]). It keeps the first site at each start in a document. It
     * is empty when no site resolves, and the chip of the extension then navigates nowhere.
     */
    internal fun extensionActivationSites(
        span: ProvenanceSpan.Extension,
        sourceUri: String,
        resolve: DocumentRangeResolver,
    ): List<ExtensionActivationSite> {
        val seen = HashSet<Pair<String, Position>>()
        val out = mutableListOf<ExtensionActivationSite>()
        fun offer(label: String, location: Location?) {
            if (location != null && seen.add(location.uri to location.range.start)) out += ExtensionActivationSite(label, location)
        }
        offer(CONFIG_SITE_LABEL, resolve.resolveIfLocated(sourceUri, span.configLoc, span.configEndLoc))
        for (activator in span.activators) offer(docBasename(activator.documentName), resolve(activator.documentName, activator.loc, activator.endLoc))
        return out
    }
    // endregion
}
