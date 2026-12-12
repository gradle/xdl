package xdl.lsp

import xdl.defaults.PresetEntry
import xdl.defaults.PresetLayer
import xdl.defaults.PresetTable
import xdl.eval.ExtensibleScope
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRoot
import xdl.eval.SchemaRegistry
import xdl.eval.kindLabel
import xdl.lsp.protocol.*

/**
 * The completion items of the presets of a table (`docs/specs/presets-spec.md` §10), with the lookups of the table that
 * the items are built from. The other features of the language server that read a preset invocation read those
 * lookups too.
 */
object PresetItems {

    // region Target and liveness lookups
    /**
     * The name of [scope] as it is written in a configuration without a preset, such as `javaLib` or `Jvm`.
     * [xdl.eval.renderScopeLabel] names a scope the same way. A head equal to it names the declaration and not a
     * preset, except at a record-typed property (`docs/specs/presets-spec.md` §6.1).
     */
    fun targetName(scope: ExtensibleScope): String = when (scope) {
        is ResolvedRoot -> scope.blockName
        is ResolvedExtension -> scope.blockName
        is ResolvedRecord -> scope.qname.last
    }

    /**
     * The live layers of [table] ([liveLayerOf]), the only entries that completion offers. An invocation of a poisoned
     * name is an error, and the composition warns that a shadowed one is never invocable ([PresetEntry.shadowedBy]).
     */
    private fun liveLayers(table: PresetTable): List<PresetLayer> =
        if (table.isEmpty) emptyList()
        else table.entries().values.mapNotNull(::liveLayerOf)

    /** [entry] when it is live, a layer that is not poisoned and that no schema name shadows, else null. */
    private fun liveLayerOf(entry: PresetEntry?): PresetLayer? =
        (entry as? PresetLayer)?.takeIf { it.shadowedBy == null }

    /**
     * The scope that the preset [name] of [table] targets when it is live ([liveLayerOf]), else null. A shadowed name
     * gives null, though the evaluator still invokes one at some positions ([PresetEntry.shadowedBy]).
     *
     * It is the half of the resolution of a head that reads the table. That resolution takes schema names first
     * (`docs/specs/presets-spec.md` §6.1). A caller then reads this function only when its lookup of the schema names
     * at its position finds nothing. It returns a scope of any kind. A caller refuses a scope of the wrong kind for its
     * position, such as a record at the top level. The evaluation reports such a scope as an error (§6.2).
     */
    fun liveTarget(table: PresetTable, name: String): ExtensibleScope? = liveLayerOf(table[name])?.scope
    // endregion

    // region Completion
    // The items of the live presets at the positions of an invocation (`docs/specs/presets-spec.md` §6.2) and at the
    // head of a named rule (§17.3). A `*Layers` function gives the layers of its items, for a reader that builds no
    // completion item.

    /**
     * The items of the live root-headed presets, at the head of a top-level body.
     *
     * TODO: Offer no root-headed preset at the head of a document that hosts the defaults environment being built, such
     * as a settings document. Its head resolves against roots only (`docs/specs/presets-spec.md` §6.2). Today this
     * function offers each live root-headed preset, whatever the document.
     */
    fun rootItems(table: PresetTable): List<CompletionItem> = rootLayers(table).map(::invocationItem)

    /** The layers of [rootItems]. */
    fun rootLayers(table: PresetTable): List<PresetLayer> = liveLayers(table).filter { it.scope is ResolvedRoot }

    /**
     * The items of the live record-headed presets whose record is one of [candidates], by identity. [candidates] are
     * the record of a record-typed property, or each record branch of a union-typed one, at its value position.
     */
    fun valueItems(table: PresetTable, candidates: List<ResolvedRecord>): List<CompletionItem> =
        valueLayers(table, candidates).map(::invocationItem)

    /** The layers of [valueItems]. */
    fun valueLayers(table: PresetTable, candidates: List<ResolvedRecord>): List<PresetLayer> {
        if (candidates.isEmpty()) return emptyList()
        return liveLayers(table).filter { layer ->
            val record = layer.scope as? ResolvedRecord
            record != null && candidates.any { it === record }
        }
    }

    /**
     * The items of the live presets at the head of a named rule, as in `presets [ name: | ]`. That head may name
     * another preset (`docs/specs/presets-spec.md` §17.3). This function offers every kind, since the refining rule
     * takes the kind of its base. Completion offers these items beside the head names of the schema. A schema name
     * comes first at a head (§6.1), and [liveLayers] leaves out a preset that one shadows. The head then resolves to
     * the preset of an item, except in the case of the `TODO` below. This function is not for the head of an ambient
     * rule, in a `[default]` list, which takes no preset (§17.3).
     *
     * [excluding] is the name that this rule defines, its map key. This function does not offer it, since a rule whose
     * head names itself is a cycle, which the composition poisons (§14).
     *
     * Deliberate: this function offers a name that closes a longer cycle, such as `b` in `a: b` when `b: a`. Only the
     * graph of references shows such a cycle, and the composition reports it, with its chain (§14), when the author
     * writes it.
     *
     * TODO: Offer no preset whose name is the simple name of a trait. Today a trait shadows no preset, so this function
     * offers such a preset, for a quotation-only trait too. Writing it at the head gives the error of a trait at the
     * head of a preset (§4).
     */
    fun headItems(table: PresetTable, excluding: String? = null): List<CompletionItem> =
        liveLayers(table).filter { it.name != excluding }.map(::invocationItem)

    /**
     * The items of the live extension-headed presets whose extension applies to [scope]
     * ([SchemaRegistry.extensionsFor]), at a property-name position of its body, where an activation is written.
     *
     * [activated] holds the names that the body activates or invokes. This function leaves out a preset when its name
     * or the block name of its extension is there. A second activation of an extension in a body is an error
     * (`docs/specs/presets-spec.md` §6.2).
     */
    fun activationItems(
        table: PresetTable,
        scope: ExtensibleScope,
        registry: SchemaRegistry,
        activated: Set<String> = emptySet(),
    ): List<CompletionItem> = activationLayers(table, scope, registry, activated).map(::invocationItem)

    /** The layers of [activationItems]. */
    fun activationLayers(
        table: PresetTable,
        scope: ExtensibleScope,
        registry: SchemaRegistry,
        activated: Set<String> = emptySet(),
    ): List<PresetLayer> {
        val applicable = registry.extensionsFor(scope)
        if (applicable.isEmpty()) return emptyList()
        return liveLayers(table).filter { layer ->
            val ext = layer.scope as? ResolvedExtension
            ext != null && ext in applicable && layer.name !in activated && ext.blockName !in activated
        }
    }

    /**
     * The item that writes an invocation of [layer], its name and an open block, as the item of an extension writes
     * them. Its documentation is the doc of the preset (`docs/specs/presets-spec.md` §13).
     */
    private fun invocationItem(layer: PresetLayer): CompletionItem {
        val scope = layer.scope
        val kind = when (scope) {
            is ResolvedRoot -> CompletionItemKind.Class
            is ResolvedExtension -> CompletionItemKind.Module
            is ResolvedRecord -> CompletionItemKind.Struct
        }
        return CompletionItem(layer.name).apply {
            this.kind = kind
            insertTextFormat = InsertTextFormat.Snippet
            insertText = layer.name + " " + ValueSnippets.OPEN_BLOCK
            detail = "preset → ${scope.kindLabel} ${targetName(scope)}"
            applyDoc(layer.doc)
        }
    }
    // endregion
}
