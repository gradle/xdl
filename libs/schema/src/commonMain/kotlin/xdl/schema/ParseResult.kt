package xdl.schema

import xdl.annotations.StableContract
import xdl.schema.ast.SchemaFile
import xdl.text.ParseError
import xdl.text.SourceMap

/**
 * The result of [Parser.parse]. Both forms carry the [SourceMap] of the source, which turns an offset into a line and
 * a column.
 */
@StableContract
sealed class ParseResult {
    abstract val sourceMap: SourceMap

    @StableContract
    data class Valid(
        val file: SchemaFile,
        override val sourceMap: SourceMap,
    ) : ParseResult()

    @StableContract
    data class Invalid(
        /** One error, the first, because the parser stops at it. */
        val errors: List<ParseError>,
        override val sourceMap: SourceMap,
    ) : ParseResult()
}
