package xdl.format

// The literals that the printers of both languages copy from the source text.

import xdl.text.Located

/**
 * The float [literal] as the source spells it.
 *
 * Deliberate: it copies the source text, and does not write the value again with `Double.toString`
 * (`docs/specs/canonical-format.md` §6.2).
 */
internal fun floatLexeme(source: String, literal: Located): Doc = text(source.substring(literal.loc, literal.endLoc))

/**
 * The string [literal] as the source spells it, raw (`r"…"`) or regular, with its escapes.
 *
 * Deliberate: it copies the source text, and does not write the string again from its value
 * (`docs/specs/canonical-format.md` §6.1).
 */
internal fun stringLexeme(source: String, literal: Located): Doc =
    verbatimIfMultiline(source.substring(literal.loc, literal.endLoc))
