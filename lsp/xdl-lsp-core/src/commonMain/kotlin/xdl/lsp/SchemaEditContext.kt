package xdl.lsp

import xdl.lsp.protocol.*

/**
 * The imports of a `.xdls` document, read from its header, the `package` and `import` lines before its first
 * declaration. Completion at a type position reads it to add an `import` for a type of another package, as an
 * additional edit of the item ([importEdit]).
 *
 * The scan admits spaces and tabs between the tokens of a line, around a dot too, and either line ending, as the lexer
 * does. Today a line break in a `package` or `import` line ends the header there; see the `TODO` in [from].
 *
 * Deliberate: the scan reads the text and not the AST, since a document being edited may not parse, and its header
 * comes before the cursor.
 */
class SchemaEditContext private constructor(
    /** The package of the document, or `""` for the default package. */
    val currentPackage: String,
    private val importedPackages: Set<String>,
    private val importAnchor: Position,
    private val newlineBefore: Boolean,
    private val eol: String,
) {
    /**
     * Whether [pkg] is a package other than the document's, and not the default package. A type from it takes an
     * import or a qualified name.
     */
    fun isForeign(pkg: String): Boolean = pkg.isNotEmpty() && pkg != currentPackage

    fun isImported(pkg: String): Boolean = pkg in importedPackages

    /**
     * The edit that inserts `import <pkg>` after the last import, else after the `package` line, else at the start of
     * the document. It writes the line ending of the document. A text that parses still parses after it, whatever
     * newlines the document ends in, when [from] read the whole header.
     */
    fun importEdit(pkg: String): TextEdit {
        val newText = if (newlineBefore) "${eol}import $pkg" else "import $pkg$eol"
        return TextEdit(Range(importAnchor, importAnchor), newText)
    }

    companion object {
        private val WS_AROUND_DOT = Regex("""\s*\.\s*""")

        fun from(text: String): SchemaEditContext {
            val eol = if ("\r\n" in text) "\r\n" else "\n"
            // A line without its CR, so that its length is the column of its end in an LSP position, with CRLF as with
            // LF.
            val lines = text.split("\n").map { it.removeSuffix("\r") }
            var currentPackage = ""
            val imported = LinkedHashSet<String>()
            var lastImportLine = -1
            var packageLine = -1
            for ((i, line) in lines.withIndex()) {
                val content = line.substringBefore("//").trim()
                if (content.isEmpty()) continue
                val keyword = content.takeWhile { !it.isWhitespace() }
                // The lexer skips the whitespace around a dot of a qualified name.
                val rest = content.removePrefix(keyword).trim().replace(WS_AROUND_DOT, ".")
                // TODO: Read a `package` or an `import` whose name is on a later line, which the parser accepts. Today
                // the scan ends the header at such a line. A split `package` leaves `currentPackage` empty, and
                // `importEdit` then inserts the import before the `package`, where the text no longer parses.
                when (keyword) {
                    "package" -> { if (rest.isEmpty()) break; currentPackage = rest; packageLine = i }
                    "import" -> { if (rest.isEmpty()) break; imported += rest; lastImportLine = i }
                    // The first declaration ends the header.
                    else -> break
                }
            }
            // The end of a line is always a position of the document. Only an empty header puts the import at the
            // start, with the newline after it.
            val (anchor, newlineBefore) = when {
                lastImportLine >= 0 -> Position(lastImportLine, lines[lastImportLine].length) to true
                packageLine >= 0 -> Position(packageLine, lines[packageLine].length) to true
                else -> Position(0, 0) to false
            }
            return SchemaEditContext(currentPackage, imported, anchor, newlineBefore, eol)
        }
    }
}
