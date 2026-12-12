package xdl.playground.app

import xdl.eval.CompositionOp
import xdl.eval.CompositionOrigin
import xdl.eval.CompositionRendering
import xdl.eval.DeclarationSite
import xdl.eval.Provenance
import xdl.eval.ProvenanceSpan
import xdl.playground.CONFIG_DOC
import xdl.eval.RenderedEffectiveView
import xdl.playground.SemanticTokenSpan

// The model of the effective-view pane: the rendered `.xdl` in lines, with the provenance chips of its spans
// (`docs/specs/effective-view.md` §4).
//
// Deliberate: the page draws the chips in a column at the right of the text, and not inline, where the language server
// puts its inlay hints. An inlay hint has to sit inside the text, and a page has room beside it. A column keeps every
// chip on one reading axis.

/** Where a chip or a name link navigates to: a range in one of the two source documents. */
data class ChipTarget(val documentName: String, val start: Int, val end: Int)

/**
 * The chip of one provenance span. [title] is its hover sentence without the destination. The DOM layer appends the
 * destination as `→ doc:line:col`, since only the DOM layer holds the texts of the sources.
 */
data class Chip(val label: String, val title: String, val target: ChipTarget?)

/**
 * A run of the rendered text with its highlight classes. The name of a property or of an extension links to its
 * declaration in the schema. Goto on a name does the same in the language server (`docs/specs/effective-view.md` §5).
 */
data class EffSegment(val text: String, val classes: List<String>, val link: ChipTarget?)

/** A line of the effective view, with its highlighted runs and the chips of the spans that start on it. */
data class EffectiveLine(val segments: List<EffSegment>, val chips: List<Chip>)

/**
 * The lines of [view], highlighted with [tokens], the semantic tokens of its text.
 *
 * @throws IndexOutOfBoundsException on the JVM, when a token of [tokens] does not lie in the text of [view].
 */
fun effectiveLines(view: RenderedEffectiveView, tokens: List<SemanticTokenSpan>): List<EffectiveLine> {
    val anchors = view.spans.mapNotNull { span ->
        val site = when (span) {
            is ProvenanceSpan.Property -> span.declaration
            is ProvenanceSpan.Extension -> span.declaration
            else -> null
        } ?: return@mapNotNull null
        Triple(span.start, span.end, site.asTarget())
    }
    val lines = splitLines(linkAnchors(highlightSegments(view.text, tokens, emptyList()), anchors))
    val chips = MutableList(lines.size) { mutableListOf<Chip>() }
    for (span in view.spans.sortedBy { it.start }) {
        val line = lineOf(view.text, span.start)
        if (line in chips.indices) chips[line] += chipFor(span)
    }
    return lines.mapIndexed { i, segs -> EffectiveLine(segs, chips[i]) }
}

/** The target of this declaration site, whose range is a declared name (`docs/specs/effective-view.md` §4). */
private fun DeclarationSite.asTarget() = ChipTarget(documentName, loc, maxOf(endLoc, loc))

private fun lineOf(text: String, offset: Int): Int {
    var line = 0
    var i = 0
    val cap = minOf(offset, text.length)
    while (i < cap) {
        if (text[i] == '\n') line++
        i++
    }
    return line
}

/**
 * [segments] cut again at each boundary of [anchors], each run inside an anchor with the anchor's target as its link.
 * [highlightSegments] cuts at the boundaries of the tokens, and a name is one token. The cut here keeps the links right
 * where the two differ.
 */
private fun linkAnchors(segments: List<Segment>, anchors: List<Triple<Int, Int, ChipTarget>>): List<EffSegment> {
    val out = mutableListOf<EffSegment>()
    var at = 0
    for (seg in segments) {
        val segEnd = at + seg.text.length
        val cuts = mutableListOf(at, segEnd)
        for ((start, end, _) in anchors) {
            if (start in (at + 1) until segEnd) cuts += start
            if (end in (at + 1) until segEnd) cuts += end
        }
        val points = cuts.distinct().sorted()
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            val link = anchors.firstOrNull { it.first <= a && b <= it.second }?.third
            out += EffSegment(seg.text.substring(a - at, b - at), seg.classes, link)
        }
        at = segEnd
    }
    return out
}

private fun splitLines(segments: List<EffSegment>): List<List<EffSegment>> {
    val lines = mutableListOf<MutableList<EffSegment>>(mutableListOf())
    for (seg in segments) {
        val parts = seg.text.split("\n")
        for ((i, part) in parts.withIndex()) {
            if (i > 0) lines += mutableListOf<EffSegment>()
            if (part.isNotEmpty()) lines.last() += EffSegment(part, seg.classes, seg.link)
        }
    }
    // The renderer ends its text with a newline, after which no line starts.
    if (lines.size > 1 && lines.last().isEmpty()) lines.removeAt(lines.size - 1)
    return lines
}

// region Chip vocabulary
// The page sets the labels of the chips. `docs/specs/effective-view.md` §5 sets those of the language server's chips.

/** The chip [label], which starts with `@ ` when it has a [target] (`docs/specs/effective-view.md` §5). */
private fun chip(label: String, title: String, target: ChipTarget?): Chip =
    Chip(if (target != null) "@ $label" else label, title, target)

private fun site(documentName: String, start: Int, end: Int): ChipTarget? =
    if (start >= 0 && end > start) ChipTarget(documentName, start, end) else null

private fun chipFor(span: ProvenanceSpan): Chip = when (span) {
    is ProvenanceSpan.Property -> propertyChip(span)
    is ProvenanceSpan.Extension -> extensionChip(span)
    is ProvenanceSpan.Element -> chip(
        "${opWord(span.op)} ${originWord(span.origin)}",
        "${opWord(span.op)} from ${CompositionRendering.originSuffix(span.origin)}",
        containerTarget(span.origin, span.sourceLoc, span.sourceEndLoc),
    )
    is ProvenanceSpan.Entry -> chip(
        "${opWord(span.op)} ${originWord(span.origin)}",
        buildString {
            append(opWord(span.op)).append(" from ").append(CompositionRendering.originSuffix(span.origin))
            if (span.overrides.isNotEmpty()) {
                append("; overrides ").append(span.overrides.joinToString(", ") { CompositionRendering.originSuffix(it) })
            }
            if (span.agrees.isNotEmpty()) {
                append("; also ").append(span.agrees.joinToString(", ") { CompositionRendering.originSuffix(it) })
            }
        },
        containerTarget(span.origin, span.sourceLoc, span.sourceEndLoc),
    )
    is ProvenanceSpan.Removed -> Chip(
        "⊖${span.items.size}",
        span.items.joinToString("; ") {
            "${it.display} removed by ${CompositionRendering.originSuffix(it.removedBy)}"
        },
        null,
    )
    is ProvenanceSpan.Window -> Chip("⌊⌉", CompositionRendering.windowClipLines(span.clip).joinToString(" · "), null)
    is ProvenanceSpan.Poison -> Chip("⚠ ${span.omitted}", span.detail, null)
}

private fun propertyChip(span: ProvenanceSpan.Property): Chip {
    val sentence = CompositionRendering.provenanceLabel(span.provenance) +
        (span.branch?.let { " ($it)" } ?: "")
    return when (val p = span.provenance) {
        Provenance.Config -> chip("config", sentence, site(CONFIG_DOC, span.sourceLoc, span.sourceEndLoc))
        // The declaration is the only origin of a schema default (`docs/specs/effective-view.md` §5).
        Provenance.SchemaDefault -> chip("schema default", sentence, span.declaration?.asTarget())
        // Deliberate: unlike the chip of `docs/specs/effective-view.md` §5, a composed chip navigates nowhere. Its
        // reason is not recorded.
        Provenance.Composed -> chip("composed", sentence, null)
        is Provenance.UserDefault -> chip("${p.layer} default", sentence, site(p.documentName, p.loc, p.endLoc))
        is Provenance.Preset -> chip("preset '${p.name}'", sentence, site(p.documentName, p.loc, p.endLoc))
    }
}

/**
 * The chip of an activated extension.
 *
 * Deliberate: the chip differs in three ways from the chip of `docs/specs/effective-view.md` §5:
 *
 * - the activation by the configuration takes precedence over the activations by rules, and its label is
 *   `@ activated`;
 * - with no activation site, the chip navigates to the declaration of the extension;
 * - with several sites, the chip navigates nowhere, since a page has no `editor.action.showReferences`. The hover lists
 *   every site.
 *
 * The reasons for the first two are not recorded.
 */
private fun extensionChip(span: ProvenanceSpan.Extension): Chip {
    val activators = span.activators
    val sentence = buildString {
        append("activated")
        if (span.configLoc >= 0) append(" in the configuration")
        for (a in activators) append("; activated by ${a.documentName} (${a.layer})")
    }
    return when {
        span.configLoc >= 0 -> chip("activated", sentence, site(CONFIG_DOC, span.configLoc, span.configEndLoc))
        activators.size == 1 ->
            chip(activators[0].documentName, sentence, site(activators[0].documentName, activators[0].loc, activators[0].endLoc))
        activators.size > 1 -> Chip("${activators.size} activation sites", sentence, null)
        else -> chip("activated", sentence, span.declaration?.asTarget())
    }
}

private fun containerTarget(origin: CompositionOrigin, sourceLoc: Int, sourceEndLoc: Int): ChipTarget? = when (origin) {
    CompositionOrigin.Config -> site(CONFIG_DOC, sourceLoc, sourceEndLoc)
    is CompositionOrigin.Contribution -> site(origin.documentName, origin.loc, origin.endLoc)
}

private fun originWord(origin: CompositionOrigin): String = when (origin) {
    CompositionOrigin.Config -> "config"
    is CompositionOrigin.Contribution -> origin.preset?.let { "preset '$it'" } ?: origin.documentName
}

private fun opWord(op: CompositionOp): String = when (op) {
    CompositionOp.SEED -> "seed"
    CompositionOp.PREPEND -> "prepend"
    CompositionOp.APPEND -> "append"
    CompositionOp.PUT -> "put"
}

// endregion
