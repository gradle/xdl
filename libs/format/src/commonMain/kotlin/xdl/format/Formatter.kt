package xdl.format

import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.data.lexTokens as lexXdl
import xdl.schema.ParseResult as SchemaParseResult
import xdl.schema.Parser as SchemaParser
import xdl.schema.lexTokens as lexXdls
import xdl.text.ParseError
import xdl.text.SourceMap

/**
 * The canonical formatter of both languages, and the public surface of this module. For each document, the printer of
 * its language builds a [Doc] from the AST and the comments of a [CommentTracker], and [Renderer] lays it out.
 * `docs/specs/canonical-format.md` specifies the canonical format.
 */
object Formatter {

    /** The width of the canonical form, in columns (`docs/specs/canonical-format.md` §1.4). */
    const val DEFAULT_WIDTH = 100

    /** The language of a source, [Xdls] for the schema language and [Xdl] for the configuration language. */
    enum class Language { Xdls, Xdl }

    /**
     * The canonical form of [source] in [language], for a width of [width] columns, or [source] unchanged when it does
     * not parse.
     *
     * Deliberate: it returns unchanged a source that does not parse, and does not format it
     * (`docs/specs/canonical-format.md` §1.1).
     */
    fun format(source: String, language: Language, width: Int = DEFAULT_WIDTH): String =
        when (val outcome = formatOrFailure(source, language, width)) {
            is Outcome.Formatted -> outcome.text
            is Outcome.Unparsable -> source
        }

    /**
     * The result of [formatOrFailure]. [Unparsable] holds the line and the column of the start of the parse error, as
     * [SourceMap.resolve] gives them.
     */
    sealed interface Outcome {
        data class Formatted(val text: String) : Outcome

        data class Unparsable(val line: Int, val column: Int, val message: String) : Outcome
    }

    /**
     * The canonical form of [source] in [language], for a width of [width] columns, or the first parse error of
     * [source] when it does not parse (`docs/specs/canonical-format.md` §1.1).
     */
    fun formatOrFailure(source: String, language: Language, width: Int = DEFAULT_WIDTH): Outcome = when (language) {
        Language.Xdls -> formatXdls(source, width)
        Language.Xdl -> formatXdl(source, width)
    }

    private fun formatXdls(source: String, width: Int): Outcome =
        when (val parsed = SchemaParser.parse("format", source)) {
            is SchemaParseResult.Invalid -> unparsable(parsed.errors.first(), parsed.sourceMap)
            is SchemaParseResult.Valid -> {
                val tracker = CommentTracker(source, parsed.sourceMap, lexXdls(source))
                Outcome.Formatted(finalize(render(XdlsPrinter(source, tracker).print(parsed.file), width)))
            }
        }

    private fun formatXdl(source: String, width: Int): Outcome =
        when (val parsed = DataParser.parse("format", source)) {
            is DataParseResult.Invalid -> unparsable(parsed.errors.first(), parsed.sourceMap)
            is DataParseResult.Valid -> {
                val tracker = CommentTracker(source, parsed.sourceMap, lexXdl(source), includeDocComments = false)
                Outcome.Formatted(finalize(render(XdlPrinter(source, tracker).print(parsed.file), width)))
            }
        }

    private fun unparsable(error: ParseError, sourceMap: SourceMap): Outcome.Unparsable {
        val location = sourceMap.resolve(error.loc)
        return Outcome.Unparsable(location.line, location.column, error.message)
    }

    /**
     * [rendered] with one newline at its end, or the empty string when it holds only newlines. [Renderer] has already
     * stripped the trailing whitespace of each line outside a [Doc.Verbatim].
     */
    private fun finalize(rendered: String): String {
        if (rendered.isEmpty()) return ""
        val trimmed = rendered.trimEnd('\n')
        return if (trimmed.isEmpty()) "" else trimmed + "\n"
    }
}
