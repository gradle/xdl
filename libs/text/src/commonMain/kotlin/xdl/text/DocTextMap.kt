package xdl.text

/**
 * The map from an offset in a doc comment's coalesced text back to an offset in its source. The text is not a
 * substring of the source, since [LiteralScanners.scanDocComment] joins what follows each line's `///`. This map
 * walks the same per-line rule backwards, which gives a form in the text its range in the source. Other modules
 * map each [DocReferenceSite] and segment they resolve to the source with it.
 *
 * Deliberate: [of] and [LiteralScanners.scanDocComment] each hold a copy of the per-line rule. A lexer
 * inlines the scanner on its hot path and reads no per-line offset. A per-line hook there would add a parameter
 * to a hot-path function for a consumer off the hot path.
 */
class DocTextMap private constructor(
    /** The source offset of each text line's content start, in line order. */
    private val lineStarts: IntArray,
    /** The content length of each text line, parallel to [lineStarts]. */
    private val lineLengths: IntArray,
    /** The `///` of the run's first line, what [sourceOffset] returns for a run with no line. */
    private val runStart: Int,
) {
    /**
     * The number of `///` lines. It is internal, with [lineStart] and [lineLength], so that a test can compare the
     * per-line rule of [of] with [LiteralScanners.scanDocComment]'s.
     */
    internal val lineCount: Int get() = lineStarts.size

    internal fun lineStart(line: Int): Int = lineStarts[line]

    internal fun lineLength(line: Int): Int = lineLengths[line]

    /**
     * The source offset of [textOffset], an offset into the text. An offset at a line's end maps just past that
     * line's content, so an exclusive end maps to an exclusive end. An offset past the text maps to the end of
     * the last line's content.
     */
    fun sourceOffset(textOffset: Int): Int {
        if (lineStarts.isEmpty()) return runStart
        var pos = 0
        for (line in lineStarts.indices) {
            val length = lineLengths[line]
            if (textOffset <= pos + length) {
                val within = if (textOffset < pos) 0 else textOffset - pos
                return lineStarts[line] + within
            }
            pos += length + 1  // the `\n` that `scanDocComment` joins the lines with
        }
        val last = lineStarts.size - 1
        return lineStarts[last] + lineLengths[last]
    }

    companion object {
        /**
         * The map of the `///` run at [start] in [source], the run [LiteralScanners.scanDocComment] coalesces
         * from there. When [start] opens no `///` line the map is empty and [sourceOffset] returns [start].
         */
        fun of(source: String, start: Int): DocTextMap {
            val n = source.length
            val starts = ArrayList<Int>(4)
            val lengths = ArrayList<Int>(4)
            var i = start
            while (true) {
                if (!(i + 2 < n && source[i] == '/' && source[i + 1] == '/' && source[i + 2] == '/')) break
                i += 3
                if (i < n && source[i] == ' ') i++
                val contentStart = i
                while (i < n && source[i] != '\n') i++
                starts += contentStart
                lengths += i - contentStart
                if (i < n && source[i] == '\n') i++
                var look = i
                while (look < n && (source[look] == ' ' || source[look] == '\t')) look++
                if (look + 2 < n && source[look] == '/' && source[look + 1] == '/' && source[look + 2] == '/') {
                    i = look
                    continue
                }
                break
            }
            return DocTextMap(starts.toIntArray(), lengths.toIntArray(), start)
        }
    }
}
