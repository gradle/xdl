package xdl.data

import xdl.text.Loc
import xdl.text.SourceMap
import xdl.data.ast.AnonymousBlock
import xdl.data.ast.BoolValue
import xdl.data.ast.ConfigFile
import xdl.data.ast.DocComment
import xdl.data.ast.FloatValue
import xdl.data.ast.IdentifierValue
import xdl.data.ast.IntValue
import xdl.data.ast.ListValue
import xdl.data.ast.MapEntry
import xdl.data.ast.MapValue
import xdl.data.ast.NamedBlock
import xdl.data.ast.PropertyAssignment
import xdl.data.ast.StringValue
import xdl.data.ast.SymbolValue
import xdl.data.ast.Value

/**
 * The text form of a [ConfigFile] that a valid [golden scenario][Scenario] holds under `ast:`, in the YAML files of
 * this module's `data-scenarios/` resources. The format:
 * - one node per line, `<NodeKind> [fields] @line:column`, indented by two spaces per level;
 * - a [NamedBlock] as `Body` for a top-level body and as `TypedRecord` elsewhere, the only node whose kind depends on
 *   its position. Each component of its head is a field, as in `Body "A" "B"`;
 * - a map entry as `Entry`, with its key and its value in `key:` and `value:` sections;
 * - a [`///` run][DocComment] in a `docs:` section, as a `Doc` line and, under it, each line of its text after a `|`.
 *   A node with no run has no `docs:` section;
 * - a name or a string value in `"…"`, with Kotlin's escapes.
 *
 * Deliberate: it is in this module, not in the tests of the parser module, so that other modules can compare two
 * parses by their dumps.
 */
object Dumper {
    fun dump(file: ConfigFile, sourceMap: SourceMap): String {
        val out = StringBuilder()
        val w = Writer(out, sourceMap)
        w.line("ConfigFile", emptyList(), file.loc)
        w.indent {
            file.bodies.forEach { dumpTopLevelBody(w, it) }
        }
        return out.toString()
    }

    private fun dumpTopLevelBody(w: Writer, body: NamedBlock) {
        w.line("Body", body.head.map { quote(it.text) }, body.loc)
        w.indent {
            dumpDocComment(w, body.docComment)
            body.properties.forEach { dumpProperty(w, it) }
        }
    }

    private fun dumpProperty(w: Writer, prop: PropertyAssignment) {
        w.line("Property", listOf(quote(prop.name.name)), prop.loc)
        w.indent {
            dumpDocComment(w, prop.docComment)
            dumpValue(w, prop.value)
        }
    }

    private fun dumpValue(w: Writer, value: Value) {
        when (value) {
            is BoolValue -> dumpScalar(w, "BoolValue", value.value.toString(), value.loc, value.docComment)
            is IntValue -> dumpScalar(w, "IntValue", value.value.toString(), value.loc, value.docComment)
            is FloatValue -> dumpScalar(w, "FloatValue", value.value.toString(), value.loc, value.docComment)
            is StringValue -> dumpScalar(w, "StringValue", quote(value.value), value.loc, value.docComment)
            is SymbolValue -> dumpScalar(w, "SymbolValue", ":" + value.value, value.loc, value.docComment)
            is IdentifierValue -> dumpScalar(w, "IdentifierValue", quote(value.name), value.loc, value.docComment)
            is NamedBlock -> {
                w.line("TypedRecord", value.head.map { quote(it.text) }, value.loc)
                w.indent {
                    dumpDocComment(w, value.docComment)
                    value.properties.forEach { dumpProperty(w, it) }
                }
            }
            is AnonymousBlock -> {
                w.line("Record", emptyList(), value.loc)
                w.indent {
                    dumpDocComment(w, value.docComment)
                    value.properties.forEach { dumpProperty(w, it) }
                }
            }
            is ListValue -> {
                w.line("List", emptyList(), value.loc)
                w.indent {
                    dumpDocComment(w, value.docComment)
                    value.elements.forEach { dumpValue(w, it) }
                }
            }
            is MapValue -> {
                w.line("Map", emptyList(), value.loc)
                w.indent {
                    dumpDocComment(w, value.docComment)
                    value.entries.forEach { dumpEntry(w, it) }
                }
            }
        }
    }

    private fun dumpScalar(w: Writer, kind: String, field: String, loc: Loc, doc: DocComment?) {
        w.line(kind, listOf(field), loc)
        w.indent { dumpDocComment(w, doc) }
    }

    private fun dumpEntry(w: Writer, entry: MapEntry) {
        w.line("Entry", emptyList(), entry.loc)
        w.indent {
            dumpDocComment(w, entry.docComment)
            w.section("key") { dumpValue(w, entry.key) }
            w.section("value") { dumpValue(w, entry.value) }
        }
    }

    /**
     * Writes [doc] in a `docs:` section, although a node has at most one run. The section has the shape of the runs of
     * a node in the golden scenarios of `:schema-fixtures`.
     */
    private fun dumpDocComment(w: Writer, doc: DocComment?) {
        if (doc == null) return
        w.section("docs") {
            w.line("Doc", emptyList(), doc.loc)
            w.indent {
                doc.text.split('\n').forEach { piece -> w.rawLine("| $piece") }
            }
        }
    }

    private fun quote(s: String): String = buildString {
        append('"')
        for (c in s) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(c)
            }
        }
        append('"')
    }

    private class Writer(private val out: StringBuilder, private val sourceMap: SourceMap) {
        private var depth = 0

        fun indent(block: () -> Unit) {
            depth++
            try {
                block()
            } finally {
                depth--
            }
        }

        fun section(name: String, block: () -> Unit) {
            rawLine("$name:")
            indent(block)
        }

        fun line(kind: String, fields: List<String>, loc: Loc) {
            val sb = StringBuilder()
            sb.append(kind)
            for (f in fields) sb.append(' ').append(f)
            sb.append(" @").append(formatLoc(loc))
            rawLine(sb.toString())
        }

        fun rawLine(content: String) {
            repeat(depth) { out.append("  ") }
            out.append(content)
            out.append('\n')
        }

        private fun formatLoc(loc: Loc): String {
            val resolved = sourceMap.resolve(loc)
            return "${resolved.line}:${resolved.column}"
        }
    }
}
