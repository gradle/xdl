package xdl.lsp

import xdl.lsp.protocol.*
import xdl.text.Located
import xdl.text.SourceLocation
import xdl.text.SourceMap

/**
 * The translation between the offsets of the parsers ([xdl.text.Loc], [SourceMap]) and LSP positions. A
 * [SourceLocation] is 1-based, and an LSP [Position] 0-based, both in UTF-16 code units.
 */
object Positions {
    fun toLspPosition(loc: SourceLocation): Position =
        Position(loc.line - 1, loc.column - 1)

    /**
     * The LSP range of the offsets [loc] to [endLoc] in the text of [sourceMap], clamped to that text.
     *
     * Deliberate: it clamps an offset outside the text, where [SourceMap.resolve] throws. A caller maps the offsets of
     * a tree evaluated from an older text of the document. Such an offset can lie past the end of the current text.
     *
     * An offset of another document gives a range over unrelated text of [sourceMap], with no failure
     * (`docs/specs/effective-view.md` §8.2).
     */
    fun rangeFor(loc: Int, endLoc: Int, sourceMap: SourceMap): Range {
        val start = loc.coerceIn(0, sourceMap.sourceLength)
        val end = endLoc.coerceIn(start, sourceMap.sourceLength)
        return Range(toLspPosition(sourceMap.resolve(start)), toLspPosition(sourceMap.resolve(end)))
    }
}

fun Located.rangeIn(sm: SourceMap) = Positions.rangeFor(loc, endLoc, sm)

/** The offset of the LSP [position] in the text of this map, clamped as [SourceMap.offsetOf] clamps. */
fun SourceMap.offsetOfLspPosition(position: Position): Int =
    offsetOf(position.line + 1, position.character + 1)
