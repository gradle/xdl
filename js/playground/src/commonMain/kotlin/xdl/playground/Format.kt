package xdl.playground

// The canonical form of a schema and of a configuration (`docs/specs/canonical-format.md`). Each function returns
// unchanged a text that does not parse (see `Formatter.format`).

import xdl.format.Formatter

fun formatSchemaText(source: String): String = Formatter.format(source, Formatter.Language.Xdls)

fun formatConfigText(source: String): String = Formatter.format(source, Formatter.Language.Xdl)
