package xdl.data

import xdl.annotations.StableContract
import xdl.text.ParseError
import xdl.text.ParseException

/**
 * The parser of the configuration language, an entry point of this module, as [lexTokens] is. A module that reads a
 * configuration parses it here.
 */
@StableContract
object Parser {
    /**
     * The parse of [source]: its AST, or its first syntax error, with the [xdl.text.SourceMap] of [source] in both
     * cases. It does not read [documentName].
     */
    fun parse(documentName: String, source: String): ParseResult {
        val lexed = Lexer.lex(source)
        return try {
            val parser = ParserImpl(source, lexed.tokens)
            ParseResult.Valid(parser.parseFile(), lexed.sourceMap)
        } catch (e: ParseException) {
            ParseResult.Invalid(listOf(ParseError(e.loc, e.endLoc, e.message)), lexed.sourceMap)
        }
    }
}
