package xdl.playground

// The completion of a schema and of a configuration, by the engine of `:xdl-lsp-core` that the language server runs
// too. A configuration completes against the defaults and the presets that it declares (`documentResolution`). A
// cursor is an offset into the text, in UTF-16 code units, as a JS string counts them.

import xdl.lsp.protocol.*
import xdl.defaults.PresetTable
import xdl.json.Json
import xdl.lsp.CompletionContext
import xdl.lsp.Completions
import xdl.lsp.DocReferences
import xdl.lsp.EffectiveCompletionContext
import xdl.lsp.SchemaCompletionContext
import xdl.lsp.SchemaEditContext

fun completeSchemaItems(schemaSource: String, cursor: Int): List<CompletionItem> {
    // While the schema does not parse, the index is the last valid one (see `lastValidIndex` in `Session.kt`).
    val artifacts = schemaArtifacts(schemaSource)
    // A `///` doc reference completes only in a schema that parses and builds (see `Completions.computeForSchema`).
    val valid = artifacts.parse as? xdl.schema.ParseResult.Valid
    return Completions.computeForSchema(
        SchemaCompletionContext.probe(schemaSource, cursor),
        artifacts.index,
        SchemaEditContext.from(schemaSource),
        valid?.let { DocReferences.scopeAt(it.file, cursor) },
        artifacts.registry,
    )
}

fun completeSchemaToJson(schemaSource: String, cursor: Int): String =
    renderItems(completeSchemaItems(schemaSource, cursor))

fun completeConfigItems(schemaSource: String, configSource: String, cursor: Int): List<CompletionItem> {
    val artifacts = schemaArtifacts(schemaSource)
    val registry = artifacts.registry ?: return emptyList()
    val index = artifacts.index

    // While the configuration does not parse, the resolution is the last one remembered (see `lastGoodResolution` in
    // `Session.kt`).
    val configParse = xdl.data.Parser.parse(CONFIG_DOC, configSource)
    val resolution = (configParse as? xdl.data.ParseResult.Valid)
        ?.let { documentResolution(registry, it.file) }
        ?.also { rememberConfigResolution(artifacts, it) }
        ?: lastGoodConfigResolution(artifacts)

    // This function evaluates the configuration, and reads its tree, only where the probe gives `NotInBody` (see
    // `CompletionContext`). The language server reads its tree there too (`docs/specs/language-server.md` §3.3).
    //
    // TODO: Offer no completion in a `//` or `///` comment. Today the probe gives `NotInBody` there, and the items are
    // those of the body that `EffectiveCompletionContext.from` gives (see its `TODO`).
    val textCtx = CompletionContext.probe(configSource, cursor)
    val effCtx = if (textCtx == CompletionContext.NotInBody && configParse is xdl.data.ParseResult.Valid && resolution != null) {
        evaluate(registry, configParse.file, configParse.sourceMap, resolution)
            .definition?.let { EffectiveCompletionContext.from(it, cursor) }
    } else null

    return Completions.computeFor(effCtx ?: textCtx, registry, index, resolution?.presets ?: PresetTable.EMPTY, configParse.sourceMap)
}

fun completeConfigToJson(schemaSource: String, configSource: String, cursor: Int): String =
    renderItems(completeConfigItems(schemaSource, configSource, cursor))

private fun renderItems(items: List<CompletionItem>): String =
    Json.Obj(listOf("items" to Json.Arr(items.map { renderItem(it) }))).render()

private fun renderItem(item: CompletionItem): Json {
    val entries = mutableListOf<Pair<String, Json>>("label" to Json.Str(item.label))
    item.kind?.let { entries += "kind" to Json.Str(it.name) }
    item.detail?.let { entries += "detail" to Json.Str(it) }
    item.labelDetails?.detail?.let { entries += "labelDetail" to Json.Str(it) }
    item.labelDetails?.description?.let { entries += "labelDescription" to Json.Str(it) }
    item.insertText?.let { entries += "insertText" to Json.Str(it) }
    item.insertTextFormat?.let { entries += "insertTextFormat" to Json.Str(it.name) }
    // An item of the engine holds only the `TextEdit` arm of its `textEdit` (see `InsertReplaceEdit`).
    item.textEdit?.let { entries += "textEdit" to renderTextEdit(it.left) }
    item.filterText?.let { entries += "filterText" to Json.Str(it) }
    // Deliberate: the JSON holds the id of the command (see `ClientCommands`), and not its title, which is display
    // text that no reader of the JSON uses.
    item.command?.let { entries += "command" to Json.Str(it.commandId) }
    item.sortText?.let { entries += "sortText" to Json.Str(it) }
    item.documentation?.right?.let { entries += "documentation" to Json.Str(it.value) }
    item.additionalTextEdits?.takeIf { it.isNotEmpty() }?.let { edits ->
        entries += "additionalTextEdits" to Json.Arr(edits.map { renderTextEdit(it) })
    }
    return Json.Obj(entries)
}

private fun renderTextEdit(edit: TextEdit): Json = Json.Obj(
    listOf(
        "startLine" to Json.Num(edit.range.start.line.toLong()),
        "startCharacter" to Json.Num(edit.range.start.character.toLong()),
        "endLine" to Json.Num(edit.range.end.line.toLong()),
        "endCharacter" to Json.Num(edit.range.end.character.toLong()),
        "newText" to Json.Str(edit.newText),
    ),
)
