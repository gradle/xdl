package xdl.data

import xdl.text.ParseError
import xdl.text.SourceMap

/**
 * The text form of parse errors that an invalid golden scenario holds under `errors:`, one
 * `config:<line>:<column>:<message>` line per error, in source order. [GoldenSpec] compares it with the scenario.
 */
object ErrorFormatter {
    fun format(errors: List<ParseError>, sourceMap: SourceMap, documentKind: String = "config"): String {
        return errors
            .map { err ->
                val loc = sourceMap.resolve(err.loc)
                Triple(loc.line, loc.column, err.message) to "$documentKind:${loc.line}:${loc.column}:${err.message}"
            }
            .sortedWith(compareBy({ it.first.first }, { it.first.second }, { it.first.third }))
            .joinToString("\n", postfix = "\n") { it.second }
    }
}
