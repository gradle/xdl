package xdl.text

import xdl.annotations.StableContract
import kotlin.concurrent.Volatile

/**
 * An offset into a source string, in UTF-16 code units. Every AST node and parse error of both languages
 * carries one. [SourceMap] translates it to a line and column for the formatting of a message or a range.
 *
 * Deliberate: it is one `Int`, not a line and a column, so that a token or a node carries one word of position.
 */
typealias Loc = Int

/**
 * A `(line, column)` pair, both 1-based, over UTF-16 code units, the result of [SourceMap.resolve], which
 * [locationPrefix] and the diagnostic formatters read.
 */
@StableContract
data class SourceLocation(val line: Int, val column: Int)

/**
 * The `documentName:line:column` prefix of a diagnostic, or `documentName:?:?` when [location] is null (no
 * resolvable position). A diagnostic formatter appends `:message` to it, and a message may embed it in a
 * sentence.
 */
@StableContract
fun locationPrefix(documentName: String, location: SourceLocation?): String =
    if (location == null) "$documentName:?:?" else "$documentName:${location.line}:${location.column}"

/**
 * The translation between the offsets of one source string and its `(line, column)` pairs, which the lexers build
 * once per parse. A parse result holds it beside the AST. It is immutable to its readers, and threads share it with
 * no coordination.
 *
 * The line-start table holds the offset of each line's first character, line 1 at index 0. A lookup is a binary
 * search over the table.
 *
 * Deliberate: the map builds the table on the first [resolve] or [offsetOf], not in the constructor. A parse or an
 * evaluation translates no location; only the formatting of a message or a range does.
 */
class SourceMap internal constructor(
    private val source: String,
) {
    val sourceLength: Int = source.length

    /**
     * The source whose offsets this map translates. The map keeps it for the table in any case, so a consumer
     * holding the map carries no copy of it.
     */
    val text: String get() = source

    /**
     * The line-start table, or null before the first lookup.
     *
     * Deliberate: a benign race, not a lock. The table depends on [source] only, so two threads that build it
     * store equal arrays and the last store wins. A reader never reads a changed value.
     *
     * Deliberate: not a `lazy`, which would cost an object per map.
     */
    @Volatile
    private var lineStartsCache: IntArray? = null

    private fun lineStarts(): IntArray {
        lineStartsCache?.let { return it }
        val computed = computeLineStarts(source)
        lineStartsCache = computed
        return computed
    }

    /**
     * The line and column of [loc].
     *
     * @throws IllegalArgumentException when [loc] is outside `0..sourceLength`.
     */
    @StableContract
    fun resolve(loc: Int): SourceLocation {
        require(loc in 0..sourceLength) { "loc $loc out of range [0, $sourceLength]" }
        val starts = lineStarts()
        val idx = lineIndexOf(starts, loc)
        val line = idx + 1
        val column = loc - starts[idx] + 1
        return SourceLocation(line, column)
    }

    /**
     * The offset of the 1-based [line] and [column], the inverse of [resolve], clamped at the edges:
     * - a line past the last clamps to [sourceLength];
     * - a column past the line's end clamps to the next line's start, or to [sourceLength] on the last line;
     * - a line below 1 clamps to 0, and a column below 1 to the start of its line.
     */
    fun offsetOf(line: Int, column: Int): Int {
        if (line < 1) return 0
        val starts = lineStarts()
        if (line > starts.size) return sourceLength
        val lineStart = starts[line - 1]
        val nextLineStart = if (line < starts.size) starts[line] else sourceLength
        return (lineStart + (column - 1).coerceAtLeast(0)).coerceAtMost(nextLineStart)
    }

    companion object {
        fun build(source: String): SourceMap = SourceMap(source)

        private fun computeLineStarts(source: String): IntArray {
            // Deliberate: two passes over the source, a count and a fill, and not an `ArrayList<Int>`. That list
            // would box each line start, and this function would copy it out at the end.
            var lineCount = 1
            for (i in source.indices) {
                if (source[i] == '\n') lineCount++
            }
            // Line 1 starts at 0, the array's initial value.
            val starts = IntArray(lineCount)
            var idx = 1
            for (i in source.indices) {
                if (source[i] == '\n') starts[idx++] = i + 1
            }
            return starts
        }
    }
}

/** The index in [starts] of the line holding [loc]: the last line start at or before it. */
private fun lineIndexOf(starts: IntArray, loc: Int): Int {
    val found = binarySearch(starts, loc)
    if (found >= 0) return found
    val insertionPoint = -(found + 1)
    return insertionPoint - 1
}

/**
 * The index of [key] in the sorted [a], or `-(insertionPoint) - 1` when it is absent, as
 * `java.util.Arrays.binarySearch` returns it.
 *
 * Deliberate: it replaces the standard library's `binarySearch` on a primitive array, since that function is
 * JVM-only and this file is common code.
 */
private fun binarySearch(a: IntArray, key: Int): Int {
    var low = 0
    var high = a.size - 1
    while (low <= high) {
        val mid = (low + high) ushr 1
        val v = a[mid]
        when {
            v < key -> low = mid + 1
            v > key -> high = mid - 1
            else -> return mid
        }
    }
    return -(low + 1)
}
