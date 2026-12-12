package xdl.lsp

import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import xdl.eval.DiagnosticCodes
import xdl.eval.ProvenanceSpan
import xdl.text.skipStringLiteral

/**
 * The poison spans of an effective view for the poisons whose property the tree leaves out, which the render cannot
 * span (`docs/specs/effective-view.md` §3.6). The `C-DEFAULT-CONFLICT` error of such a poison in the source document
 * holds the path of the property, its contributors, its detail and its escapes
 * ([xdl.eval.DiagnosticData.ConflictingDefaults]). [synthesize] builds a [ProvenanceSpan.Poison] from it. The span is
 * at the opening `{` of the record that the path names, as a poison span of the render is. [EffectiveViewInlays] and
 * [EffectiveViewSpans] then show it as they show a poison span of the sidecar.
 *
 * A path that does not resolve in the view gives no span, rather than a span at a wrong place. The caller overlays the
 * spans only while the view renders the current tree of its source (`Coordinator.effectiveViewSurfaceSpans`).
 */
internal object EffectiveViewPoisonOverlay {

    /** The size of the shortest path that names a property: the root's segment, then the property's. */
    private const val SHORTEST_PROPERTY_PATH = 2

    /**
     * The poison spans of the view [renderedText], one for each `C-DEFAULT-CONFLICT` error of [diagnostics] whose path
     * resolves in the view ([resolveParentBrace]). [spans] are the spans of the sidecar, whose property and extension
     * spans name the segments of a path. An error repeated for one record and one property gives one span.
     */
    fun synthesize(
        renderedText: String,
        spans: List<ProvenanceSpan>,
        diagnostics: List<Diagnostic>,
    ): List<ProvenanceSpan.Poison> {
        val conflicts = diagnostics
            .filter { Diagnostics.isEvalDiagnostic(it, DiagnosticSeverity.Error, DiagnosticCodes.C_DEFAULT_CONFLICT) }
            .mapNotNull { Diagnostics.readConflictDiagnosticData(it.data) }
            .filter { it.path.size >= SHORTEST_PROPERTY_PATH }
        if (conflicts.isEmpty()) return emptyList()

        val anchors = spans.filter { it is ProvenanceSpan.Property || it is ProvenanceSpan.Extension }.sortedBy { it.start }
        val enclosing = enclosingBraces(renderedText, anchors)

        val out = LinkedHashSet<ProvenanceSpan.Poison>()
        for (conflict in conflicts) {
            val anchor = resolveParentBrace(renderedText, anchors, enclosing, conflict.path) ?: continue
            val omitted = conflict.path.last()
            // A property of that name in the record means that the view does not render the tree of these
            // diagnostics. The marker would then name a property that the view shows. Only a property span can name
            // the property, since a path names an extension only as an enclosing step.
            val present = anchors.indices.any { i ->
                enclosing[i] == anchor && anchors[i] is ProvenanceSpan.Property &&
                    nameOf(anchors[i], renderedText) == omitted
            }
            if (present) continue
            out += ProvenanceSpan.Poison(anchor, anchor + 1, omitted, conflict.contributors, conflict.detail, conflict.escapes)
        }
        return out.toList()
    }

    /**
     * The offset of the opening `{` of the record that holds the last segment of [path], or null when the path does
     * not resolve. The first segment is the bare block name of the root, compared with the last segment of the head of
     * the view (`docs/specs/effective-view.md` §3.6). Each later parent segment is the name of a property or of an
     * activated extension ([xdl.eval.DiagnosticData.ConflictingDefaults.path]). It names a span of [anchors] directly
     * in the current record, whose value opens a record body ([recordOpenAfter]). Any other value, such as a list,
     * fails the walk.
     */
    private fun resolveParentBrace(
        text: String,
        anchors: List<ProvenanceSpan>,
        enclosing: IntArray,
        path: List<String>,
    ): Int? {
        val parents = path.dropLast(1)
        val rootOpen = text.indexOf('{')
        if (rootOpen < 0 || text.substring(0, rootOpen).trim().substringAfterLast('.') != parents.first()) return null
        var brace = rootOpen
        for (segment in parents.drop(1)) {
            val idx = anchors.indices.firstOrNull { i ->
                enclosing[i] == brace && nameOf(anchors[i], text) == segment
            } ?: return null
            brace = recordOpenAfter(text, anchors[idx].end) ?: return null
        }
        return brace
    }

    private fun nameOf(anchor: ProvenanceSpan, text: String): String = text.substring(anchor.start, anchor.end)

    /**
     * The offset of the `{` of the record body after the name that ends at [from], or null for another value. A body
     * opens as `name {`, or as `name Branch {` with a typed head (`docs/specs/effective-view.md` §3.2), since the view
     * is in the canonical format (§3.7).
     */
    private fun recordOpenAfter(text: String, from: Int): Int? {
        var i = from
        if (i < text.length && text[i] == ' ') i++
        if (i < text.length && (text[i].isLetter() || text[i] == '_')) {
            while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_')) i++
            if (i < text.length && text[i] == ' ') i++ else return null
        }
        return if (i < text.length && text[i] == '{') i else null
    }

    /**
     * The offset of the innermost `{` that encloses each of [anchors], sorted by start, or `-1` for an anchor outside
     * every brace. It skips a string literal, a raw one included ([skipStringLiteral]), since a brace in a string
     * opens no record.
     */
    private fun enclosingBraces(text: String, anchors: List<ProvenanceSpan>): IntArray {
        val result = IntArray(anchors.size) { -1 }
        val stack = ArrayDeque<Int>()
        var pi = 0
        var i = 0
        while (i < text.length) {
            while (pi < anchors.size && anchors[pi].start <= i) {
                if (anchors[pi].start == i) result[pi] = stack.lastOrNull() ?: -1
                pi++
            }
            when (text[i]) {
                '{' -> {
                    stack.addLast(i)
                    i++
                }
                '}' -> {
                    stack.removeLastOrNull()
                    i++
                }
                '"' -> i = skipStringLiteral(text, i)
                else -> i++
            }
        }
        return result
    }
}
