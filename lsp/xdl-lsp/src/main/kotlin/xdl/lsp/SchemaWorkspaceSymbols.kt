package xdl.lsp

import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.WorkspaceSymbol
import org.eclipse.lsp4j.WorkspaceSymbolLocation
import org.eclipse.lsp4j.jsonrpc.messages.Either
import xdl.schema.ast.TopLevelDecl

/**
 * The `workspace/symbol` answer of the language server, from the [SchemaIndex] of each universe. It keeps the
 * declarations whose simple name holds the query, ignoring case. An empty query gives every declaration, and the
 * client filters them further.
 *
 * Deliberate: it answers with the [WorkspaceSymbol] of LSP 3.17, and not the older
 * [org.eclipse.lsp4j.SymbolInformation]. The deserializer of `Either<List<SymbolInformation>, List<WorkspaceSymbol>>`
 * in LSP4J reads an ambiguous payload as the right side, so a client built on LSP4J reads even a `SymbolInformation`
 * answer as a `WorkspaceSymbol`.
 */
internal object SchemaWorkspaceSymbols {

    /**
     * The symbols of the declarations of [indexes] whose simple name holds [query], one for each qname and kind. A
     * schema that several contexts share, or that has a source and an extracted twin, then gives one symbol.
     *
     * It ranks a source ([isSource]) above a library or an extracted twin, and then a [writable] document above a
     * read-only document. It keeps the copy of the highest rank, the first of them on a tie, so that navigation
     * reaches an editable source.
     */
    fun buildUnion(
        indexes: List<SchemaIndex>,
        query: String,
        isSource: (String) -> Boolean,
        writable: (String) -> Boolean,
    ): List<WorkspaceSymbol> {
        val needle = query.lowercase()
        fun score(uri: String): Int = (if (isSource(uri)) 2 else 0) + (if (writable(uri)) 1 else 0)
        val byKey = LinkedHashMap<Pair<xdl.eval.QName, DeclKind>, IndexedDecl<TopLevelDecl>>()
        for (index in indexes) {
            for (decl in index.allIndexedDecls()) {
                if (needle.isNotEmpty() && !decl.qname.last.lowercase().contains(needle)) continue
                val key = decl.qname to SchemaDecls.kindOf(decl.decl)
                val existing = byKey[key]
                if (existing == null || score(decl.uri) > score(existing.uri)) {
                    byKey[key] = decl
                }
            }
        }
        return byKey.values.map { symbolFor(it) }
    }

    private fun symbolFor(indexed: IndexedDecl<TopLevelDecl>): WorkspaceSymbol {
        val location: Either<Location, WorkspaceSymbolLocation> =
            Either.forLeft(SchemaDecls.locationOfDecl(indexed))
        return WorkspaceSymbol(indexed.qname.last, SchemaDecls.symbolKindOf(indexed.decl), location)
            .apply { containerName = SchemaDecls.packageOf(indexed.qname) }
    }
}
