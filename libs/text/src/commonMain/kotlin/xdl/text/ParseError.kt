package xdl.text

import xdl.annotations.StableContract

/**
 * A parse error, with its message and the source span, from [loc] to before [endLoc], at which the parser reports it.
 * A tool that formats or publishes diagnostics handles one type for both languages, since both parsers report a failure
 * as one of these.
 */
@StableContract
data class ParseError(val loc: Int, val endLoc: Int, val message: String)
