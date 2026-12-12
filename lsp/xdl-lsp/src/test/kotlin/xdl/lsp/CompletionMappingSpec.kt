package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.defaults.PresetTable
import xdl.eval.Evaluator
import xdl.lsp.support.LspScenarioLoader
import xdl.lsp.support.buildIndex
import xdl.lsp.support.buildRegistry
import xdl.lsp.support.positionToOffset
import xdl.schema.ParseResult as SchemaParseResult
import xdl.schema.Parser as SchemaParser

private fun docText(item: org.eclipse.lsp4j.CompletionItem): String? {
    val doc = item.documentation ?: return null
    return if (doc.isLeft) doc.left else doc.right?.value
}

/**
 * The completion items at the cursor of each scenario of `lsp-scenarios/` that has `expectedCompletions:`, in the
 * order computed. The test reads the cursor's context as `Coordinator.computeCompletion` does, with no presets.
 */
class CompletionMappingSpec : FunSpec({
    LspScenarioLoader.loadAll()
        .filter { it.expectedCompletions != null && it.cursor != null }
        .forEach { scenario ->
            test("${scenario.file}: ${scenario.name}") {
                val xdlsDocs = scenario.docs.filter { it.uri.endsWith(".xdls") }
                val registry = buildRegistry(xdlsDocs)
                val index = buildIndex(xdlsDocs)
                val cursor = scenario.cursor!!
                val cursorDoc = scenario.docs.first { it.uri == cursor.uri }
                val cursorOffset = positionToOffset(cursorDoc.text, cursor.position.line, cursor.position.character)
                val items = if (cursor.uri.endsWith(".xdls")) {
                    val schemaCtx = SchemaCompletionContext.probe(cursorDoc.text, cursorOffset)
                    // As in `Coordinator.computeCompletion`, a doc reference completes in the scope of its `///` run,
                    // which the parse gives.
                    val docScope = (SchemaParser.parse(cursorDoc.uri, cursorDoc.text) as? SchemaParseResult.Valid)
                        ?.let { DocReferences.scopeAt(it.file, cursorOffset) }
                    Completions.computeForSchema(
                        schemaCtx,
                        index,
                        SchemaEditContext.from(cursorDoc.text),
                        docScope,
                        registry,
                    )
                } else {
                    val parsed = DataParser.parse(cursorDoc.uri, cursorDoc.text)
                    val cached = (parsed as? DataParseResult.Valid)
                        ?.let { Evaluator.evaluate(registry, it.file, it.sourceMap).definition }
                    val textCtx = CompletionContext.probe(cursorDoc.text, cursorOffset)
                    val ctx = if (textCtx == CompletionContext.NotInBody) {
                        cached?.let { EffectiveCompletionContext.from(it, cursorOffset) } ?: textCtx
                    } else textCtx
                    Completions.computeFor(ctx, registry, index, PresetTable.EMPTY)
                }

                val expected = scenario.expectedCompletions!!
                items.size shouldBe expected.size
                for ((idx, exp) in expected.withIndex()) {
                    val a = items[idx]
                    a.label shouldBe exp.label
                    a.kind shouldBe exp.kind
                    if (exp.detail != null) a.detail shouldBe exp.detail
                    if (exp.insertText != null) a.insertText shouldBe exp.insertText
                    if (exp.insertTextFormat != null) a.insertTextFormat shouldBe exp.insertTextFormat
                    if (exp.sortText != null) a.sortText shouldBe exp.sortText
                    if (exp.labelDetailsDetail != null) a.labelDetails?.detail shouldBe exp.labelDetailsDetail
                    if (exp.labelDetailsDescription != null) {
                        a.labelDetails?.description shouldBe exp.labelDetailsDescription
                    }
                    if (exp.documentation != null) {
                        docText(a) shouldBe exp.documentation.trimEnd()
                    }
                    if (exp.noDocumentation) docText(a) shouldBe null
                    if (exp.importEdit != null) {
                        a.additionalTextEdits?.singleOrNull()?.newText shouldBe exp.importEdit
                    }
                    if (exp.noImport) {
                        a.additionalTextEdits.orEmpty() shouldBe emptyList()
                    }
                    if (exp.command != null) a.command?.command shouldBe exp.command
                    if (exp.noCommand) a.command shouldBe null
                }
            }
        }
})
