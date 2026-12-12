package xdl.playground.app

import xdl.lsp.SemanticTokensLegend
import xdl.playground.Diagnostic
import xdl.playground.SEVERITY_ERROR
import xdl.playground.SemanticTokenSpan

// The highlighting of the text of a pane: its semantic tokens, its diagnostics and its mark, as runs of text with CSS
// classes.

/** A run of text with its CSS classes. A run with no class is plain text. */
data class Segment(val text: String, val classes: List<String>)

// The CSS class of each token type of `SemanticTokensLegend`. `class` is a declared name, or a `///` reference to a
// root, a record, a trait, an extension or a record branch. `type` is a primitive type, or another reference to a
// type, a trait, a root or an extension, such as a name at a type position. `variable` is the `it` or the `length` of
// a refinement.
private val SEM_CLASS = mapOf(
    "keyword" to "tok-kw", "type" to "tok-type", "class" to "tok-type", "property" to "tok-prop",
    "namespace" to "tok-key", "enumMember" to "tok-sym", "string" to "tok-str", "number" to "tok-num",
    "comment" to "tok-comment", "operator" to "tok-op", "variable" to "tok-kw",
)

private fun semClass(t: SemanticTokenSpan): String? =
    if (t.type == "comment" && (t.mods and SemanticTokensLegend.MOD_DOCUMENTATION) != 0) "tok-doc" else SEM_CLASS[t.type]

/**
 * A range that a pane marks while its textarea has no focus, such as the text of the row selected in the Visual
 * pane. The mark is a background, since a textarea without the focus shows no caret or selection.
 */
data class TextMark(val start: Int, val end: Int, val kind: Kind) {
    /** What the marked range is, with the CSS class that draws it. */
    enum class Kind(val cssClass: String) {
        /**
         * The text written in the document for the node. The page also marks with it the text that an edit wrote,
         * and the declaration that Go to Declaration found.
         */
        WRITTEN("pg-mark"),

        /** The rule of the same document that the value of the node comes from. */
        SOURCE("pg-mark-source"),
    }
}

/**
 * The runs of [text], cut at each boundary of a token of [tokens], a diagnostic of [diags] and [mark]. A run has the
 * class of at most one token, and of at most one diagnostic, an error before a warning. It has the class of [mark] when
 * it lies in [mark]. [tokens] lie in [text], in its order, and do not overlap. This function clamps a diagnostic and
 * [mark] to the end of [text], and an empty diagnostic covers the character after it.
 *
 * @throws IndexOutOfBoundsException on the JVM, when a token of [tokens] does not lie in [text].
 */
fun highlightSegments(text: String, tokens: List<SemanticTokenSpan>, diags: List<Diagnostic>, mark: TextMark? = null): List<Segment> {
    val m = mark?.let { TextMark(minOf(it.start, text.length), minOf(it.end, text.length), it.kind) }?.takeIf { it.start < it.end }
    data class Squiggle(val s: Int, val e: Int, val error: Boolean)
    val squiggles = diags
        .map {
            Squiggle(
                s = minOf(it.startOffset, text.length),
                e = minOf(maxOf(it.endOffset, it.startOffset + 1), text.length),
                error = it.severity == SEVERITY_ERROR,
            )
        }
        .filter { it.s < it.e }

    val pts = buildList {
        add(0)
        add(text.length)
        for (t in tokens) { add(t.start); add(t.end) }
        for (d in squiggles) { add(d.s); add(d.e) }
        m?.let { add(it.start); add(it.end) }
    }.distinct().sorted()

    val out = mutableListOf<Segment>()
    var ti = 0
    for (i in 0 until pts.size - 1) {
        val a = pts[i]
        val b = pts[i + 1]
        while (ti < tokens.size && tokens[ti].end <= a) ti++
        val classes = mutableListOf<String>()
        if (ti < tokens.size && tokens[ti].start <= a) semClass(tokens[ti])?.let { classes += it }
        var sevError: Boolean? = null
        for (d in squiggles) {
            if (d.s <= a && b <= d.e) sevError = if (d.error) true else (sevError ?: false)
            if (sevError == true) break
        }
        when (sevError) {
            true -> classes += "pg-sq-error"
            false -> classes += "pg-sq-warn"
            null -> {}
        }
        if (m != null && m.start <= a && b <= m.end) classes += m.kind.cssClass
        out += Segment(text.substring(a, b), classes)
    }
    return out
}
