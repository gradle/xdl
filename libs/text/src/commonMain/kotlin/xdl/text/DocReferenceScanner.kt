package xdl.text

import xdl.annotations.StableContract

/**
 * One segment of a doc reference's dotted path, with its range in the text of the [DocReferenceSite] holding
 * it. It may name the declaration, a member, a package qualifier or the shape of a nameless branch. Which one it
 * names depends on [index], the segment count and what the reference resolves to
 * (`docs/specs/xdls-doc-references.md` §2).
 */
data class DocSegment(val index: Int, val text: String, val start: Int, val end: Int)

/**
 * The kind prefixes of `docs/specs/xdls-doc-references.md` §2, `root` and `extension`. Any other text before a
 * `:` makes the form prose.
 */
enum class DocKindPrefix(val spelling: String) {
    Root("root"),
    Extension("extension"),
}

/**
 * One reference form that [DocReferenceScanner] finds in a `///` comment's text, `[Name]` or `[display text][Name]`
 * (`docs/specs/xdls-doc-references.md` §2). Every range is half-open and relative to the doc comment's text
 * ([LiteralScanners.scanDocComment]), not to the source document. [DocTextMap] maps one to the source. A site is a
 * form shaped like a reference. It resolves in the layer that builds the registry (§4), with a warning when it
 * resolves to nothing (§3).
 */
data class DocReferenceSite(
    @StableContract
    val start: Int,
    @StableContract
    val end: Int,
    val targetStart: Int,
    val targetEnd: Int,
    /** The start of the label, which in the shortcut form is [targetStart]. */
    val displayStart: Int,
    /** The exclusive end of the label, which in the shortcut form is [targetEnd]. */
    val displayEnd: Int,
    val kindPrefix: DocKindPrefix?,
    /**
     * The segments of the dotted path, never empty, each with its range. A consumer highlighting or renaming
     * one segment takes the range from here.
     */
    @StableContract
    val segments: List<DocSegment>,
) {
    /** Whether this is the two-part form `[display text][Name]` and not the shortcut `[Name]`. */
    val isTwoPart: Boolean get() = displayStart != targetStart

    /** The dotted path as written, without the kind prefix. */
    val path: String get() = segments.joinToString(".") { it.text }

    val name: String get() = if (kindPrefix == null) path else "${kindPrefix.spelling}:$path"

    /**
     * The text this form displays: the author's label of a two-part form, else [path]. A shortcut form's kind
     * prefix is resolution syntax and not prose (`docs/specs/xdls-doc-references.md` §2), so
     * `[extension:hotReload]` displays `hotReload`. [text] is the text of the scan that found the site.
     */
    @StableContract
    fun displayIn(text: String): String =
        if (isTwoPart) text.substring(displayStart, displayEnd) else path
}

/**
 * The scanner of the reference forms of `docs/specs/xdls-doc-references.md` §2 in a `///` comment's text, and
 * the home of that grammar. [scan] reads a whole text, and [matchAt] one position. The identifier class, the kind
 * prefixes and the shape spellings are public, for the readers of a half-typed reference in other modules. Such a
 * reader admits what this scanner admits, one keystroke earlier.
 *
 * It reads prose under [DocMarkdownSpans], so what is opaque there is not a reference here, and an
 * author-escaped `[` opens nothing. A form that fails the grammar is prose, and neither [scan] nor [matchAt]
 * reports it.
 *
 * A `Name` is an optional [DocKindPrefix] and `Segment(.Segment)*` over the schema language's identifier class
 * ([isIdentStart], [isIdentCont]), so a primitive type name is an ordinary segment. The last segment may
 * instead be [LIST_SHAPE] or [MAP_SHAPE], the address of a union's nameless list or map branch (§7.11).
 * Nothing follows a shape, a branch having no members, so `[U.[].x]` is prose.
 */
@StableContract
object DocReferenceScanner {

    /**
     * The shape of a union's list branch, XDL's empty-list literal, as the last segment of a reference to that
     * branch.
     *
     * Deliberate: `UnionBranchLabels.LIST` in `:xdl-conventions` spells the same string. The two stay separate; see
     * `docs/specs/conventions-charter.md` §3.3.
     */
    const val LIST_SHAPE = "[]"

    /** The shape of a union's map branch, XDL's empty-map literal; see [LIST_SHAPE]. */
    const val MAP_SHAPE = "[:]"

    private val SHAPES = listOf(LIST_SHAPE, MAP_SHAPE)

    /**
     * Every prefix of a shape, the shape itself included. A half-typed shape tail is one, `[U.[:` before
     * `[U.[:]`.
     */
    val PARTIAL_SHAPES: List<String> = SHAPES.flatMap { shape -> (1..shape.length).map(shape::take) }.distinct()

    /**
     * What the grammar finds at one prose position: the form opening there, if any, and the number of
     * characters a walk consumes. [consumed] is above 1 for a recognized form. It is also above 1 for an image
     * form, `![alt]` or `![alt][…]`, which is not a reference and which a walk skips to its end. The walk then
     * reads neither of its bracket pairs again as a reference. At any other position [consumed] is 1, so that a
     * walk still reads a form nested in a rejected pair, such as `[Int]` in `[U.[Int]]`.
     */
    @StableContract
    class Match(val site: DocReferenceSite?, val consumed: Int)

    private val NO_MATCH = Match(null, 1)

    /**
     * The [Match] at [at], within the prose region `[…, end)`, given the count of contiguous backslashes before
     * it. It is the per-position half of [scan], for a consumer already walking the text under
     * [DocMarkdownSpans]. An example is a consumer that escapes each `[` of prose except a `[` that opens a
     * reference (`docs/specs/xdls-doc-references.md` §4).
     */
    fun matchAt(text: String, at: Int, end: Int, precedingBackslashes: Int): Match {
        if (text[at] != '[' || DocMarkdownSpans.isEscaped(precedingBackslashes)) return NO_MATCH
        val form = formAt(text, at, end) ?: return NO_MATCH
        // TODO: Read an image marker only from an unescaped `!` (CommonMark 0.31.2 §2.4). Today `\![Foo]` is an
        // image here, and no reference.
        if (at > 0 && text[at - 1] == '!') return Match(null, form.end - at)
        val name = parseName(text, form.targetStart, form.targetEnd) ?: return NO_MATCH
        val site = DocReferenceSite(
            start = at,
            end = form.end,
            targetStart = form.targetStart,
            targetEnd = form.targetEnd,
            displayStart = form.displayStart,
            displayEnd = form.displayEnd,
            kindPrefix = name.kindPrefix,
            segments = name.segments,
        )
        return Match(site, form.end - at)
    }

    /** Every reference form in [text], in order and non-overlapping. */
    fun scan(text: String): List<DocReferenceSite> {
        // Deliberate: a text with no `[` holds no form and skips the walk, which costs a call per prose character.
        if (text.indexOf('[') < 0) return emptyList()
        val out = ArrayList<DocReferenceSite>()
        DocMarkdownSpans.walk(
            text,
            onOpaque = { _, _ -> },
            onProse = { i, end, _, precedingBackslashes ->
                val match = matchAt(text, i, end, precedingBackslashes)
                match.site?.let { out += it }
                match.consumed
            },
        )
        return out
    }

    /** The bracket geometry of a form before [parseName] reads its `Name`; see [DocReferenceSite] for the ranges. */
    private class Form(
        val end: Int,
        val targetStart: Int,
        val targetEnd: Int,
        val displayStart: Int,
        val displayEnd: Int,
    )

    private fun formAt(text: String, open: Int, end: Int): Form? {
        val labelEnd = DocMarkdownSpans.labelClose(text, open, end)
        if (labelEnd < 0) return null

        // Deliberate: when the second pair is not a legal Name, the form is prose. This function does not read the
        // first pair again as a shortcut reference. The pair is one form, as CommonMark reads `[a][b]` as one link.
        if (labelEnd + 1 < end && text[labelEnd + 1] == '[') {
            // The target's brackets nest too, for a shape tail such as `[the list][U.[]]`.
            val close = DocMarkdownSpans.labelClose(text, labelEnd + 1, end)
            if (close < 0) return null
            return Form(close + 1, labelEnd + 2, close, open + 1, labelEnd)
        }
        return Form(labelEnd + 1, open + 1, labelEnd, open + 1, labelEnd)
    }

    private class ParsedName(val kindPrefix: DocKindPrefix?, val segments: List<DocSegment>)

    private fun parseName(text: String, from: Int, to: Int): ParsedName? {
        if (from >= to) return null
        var i = from
        var kindPrefix: DocKindPrefix? = null
        for (candidate in DocKindPrefix.entries) {
            val after = i + candidate.spelling.length
            if (after < to && text[after] == ':' &&
                text.regionMatches(i, candidate.spelling, 0, candidate.spelling.length)
            ) {
                kindPrefix = candidate
                i = after + 1
                break
            }
        }
        val segments = ArrayList<DocSegment>(2)
        while (true) {
            shapeAt(text, i, to)?.let { shape ->
                segments += DocSegment(segments.size, shape, i, i + shape.length)
                return if (i + shape.length == to) ParsedName(kindPrefix, segments) else null
            }
            val segStart = i
            if (i >= to || !isIdentStart(text[i])) return null
            i++
            while (i < to && isIdentCont(text[i])) i++
            segments += DocSegment(segments.size, text.substring(segStart, i), segStart, i)
            if (i >= to) return ParsedName(kindPrefix, segments)
            if (text[i] != '.') return null
            i++
        }
    }

    private fun shapeAt(text: String, i: Int, to: Int): String? {
        for (shape in SHAPES) {
            if (to - i >= shape.length && text.regionMatches(i, shape, 0, shape.length)) return shape
        }
        return null
    }

    /** Whether [c] starts an identifier of the schema language's class (`README.md`, "Names And Keywords"). */
    fun isIdentStart(c: Char): Boolean = (c in 'a'..'z') || (c in 'A'..'Z') || c == '_'

    fun isIdentCont(c: Char): Boolean = isIdentStart(c) || (c in '0'..'9')

    /**
     * Whether [s] is a segment or the start of one, the empty string included, since a reference begins when the
     * author types its `[`.
     */
    fun isPartialSegment(s: String): Boolean = s.isEmpty() || (isIdentStart(s[0]) && s.all(::isIdentCont))
}
