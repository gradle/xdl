package xdl.lsp

import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.SymbolKind
import xdl.data.ast.AnonymousBlock
import xdl.data.ast.BoolValue
import xdl.data.ast.ConfigFile
import xdl.data.ast.FloatValue
import xdl.data.ast.IdentifierValue
import xdl.data.ast.IntValue
import xdl.data.ast.ListValue
import xdl.data.ast.MapEntry
import xdl.data.ast.MapValue
import xdl.data.ast.NamedBlock
import xdl.data.ast.PropertyAssignment
import xdl.data.ast.QualifiedName as ConfigQualifiedName
import xdl.data.ast.StringValue
import xdl.data.ast.SymbolValue
import xdl.data.ast.Value
import xdl.data.ast.headText
import xdl.text.SourceMap

/**
 * The outline of a configuration (`textDocument/documentSymbol`), which an editor shows in its breadcrumbs and its
 * outline. In a version catalog, a cursor on `ref "..."` gives the path
 * `versionCatalog > libraries > groovy-core > version > ref`. The symbols are:
 *
 * - a top-level body, a symbol of kind `Class`, with its property assignments as children;
 * - an assignment of a primitive, a leaf with the literal as its `detail`;
 * - an assignment of a block, a list, a map or a typed record, with the nested structure as children. A typed record
 *   such as `p Pizza { ... }` gives its head as the `detail`, and its properties as children of the assignment;
 * - a map entry, a symbol of kind `Field`, the usual kind of a map key in LSP, named by its key;
 * - an element of a list that is a record, a list or a map, a symbol `[i]`. A primitive element is left out, so that
 *   the outline shows the structure that navigates.
 *
 * Deliberate: it reads the AST and not the effective tree, so that it works while an edit leaves no tree. It shows no
 * type, since an outline shows structure.
 */
internal object XdlDocumentSymbols {

    fun build(file: ConfigFile, sourceMap: SourceMap): List<DocumentSymbol> =
        file.bodies.map { bodySymbol(it, sourceMap) }

    /**
     * The range of every component of [head], since a `DocumentSymbol` takes one name and one `selectionRange`, which
     * then span a whole compound head. A qualified component spans all its segments, as the outline names the head as
     * written.
     */
    private fun headRange(head: List<ConfigQualifiedName>, sm: SourceMap): Range =
        Positions.rangeFor(head.first().loc, head.last().endLoc, sm)

    private fun bodySymbol(body: NamedBlock, sm: SourceMap): DocumentSymbol = DocumentSymbol(
        body.head.headText(),
        SymbolKind.Class,
        body.rangeIn(sm),
        headRange(body.head, sm),
        null,
        body.properties.map { propertySymbol(it, sm) }.toMutableList(),
    )

    private fun propertySymbol(prop: PropertyAssignment, sm: SourceMap): DocumentSymbol = DocumentSymbol(
        prop.name.name,
        SymbolKind.Property,
        prop.rangeIn(sm),
        prop.name.rangeIn(sm),
        detailFor(prop.value),
        childrenFor(prop.value, sm).toMutableList(),
    )

    private fun childrenFor(value: Value, sm: SourceMap): List<DocumentSymbol> = when (value) {
        is AnonymousBlock -> value.properties.map { propertySymbol(it, sm) }
        is NamedBlock -> value.properties.map { propertySymbol(it, sm) }
        is ListValue -> value.elements.mapIndexedNotNull { i, e -> listElementSymbol(i, e, sm) }
        is MapValue -> value.entries.map { mapEntrySymbol(it, sm) }
        else -> emptyList()
    }

    /**
     * The text beside the name of a symbol in the outline. For a primitive, it is the literal, so that `version 17`
     * reads as `version: 17`. For a typed record or a `[default]` rule, it is the head, so that `p Pizza { ... }` reads
     * as `p: Pizza`. A value with no one-line summary has none.
     */
    private fun detailFor(value: Value): String? = when (value) {
        is BoolValue -> if (value.value) "true" else "false"
        is IntValue -> value.value.toString()
        is FloatValue -> value.value.toString()
        is StringValue -> "\"${value.value}\""
        is SymbolValue -> ":${value.value}"
        is NamedBlock -> value.head.headText()
        else -> null
    }

    private fun listElementSymbol(index: Int, value: Value, sm: SourceMap): DocumentSymbol? {
        if (isPrimitive(value)) return null
        return DocumentSymbol(
            "[$index]",
            SymbolKind.Field,
            value.rangeIn(sm),
            value.rangeIn(sm),
            detailFor(value),
            childrenFor(value, sm).toMutableList(),
        )
    }

    private fun mapEntrySymbol(entry: MapEntry, sm: SourceMap): DocumentSymbol = DocumentSymbol(
        keyText(entry.key),
        SymbolKind.Field,
        entry.rangeIn(sm),
        entry.key.rangeIn(sm),
        detailFor(entry.value),
        childrenFor(entry.value, sm).toMutableList(),
    )

    private fun keyText(key: Value): String = when (key) {
        is IdentifierValue -> key.name
        is StringValue -> key.value
        is IntValue -> key.value.toString()
        is SymbolValue -> ":${key.value}"
        else -> "?"
    }

    private fun isPrimitive(value: Value): Boolean = value is BoolValue || value is IntValue ||
        value is FloatValue || value is StringValue || value is SymbolValue
}
