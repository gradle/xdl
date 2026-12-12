package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Diagnostic
import xdl.data.ParseResult
import xdl.data.Parser as DataParser
import xdl.eval.Evaluator
import xdl.eval.SchemaRegistry
import xdl.lsp.support.LspDoc
import xdl.lsp.support.LspScenarioLoader

/**
 * The diagnostics of each scenario of `lsp-scenarios/` that expects no completion, hover, definition or semantic
 * tokens. The test evaluates the scenario's documents in a fallback context, with no defaults and no presets, and
 * compares their range, message, severity and source.
 *
 * The test drops `code` and `data` before it compares, since the scenario format has no field for them. The tests of
 * the quick fixes assert the `code` and `data` of the diagnostics they read.
 */
class DiagnosticMappingSpec : FunSpec({
    LspScenarioLoader.loadAll()
        .filter {
            it.expectedCompletions == null &&
                it.expectedHover == null &&
                it.expectedDefinition == null &&
                it.expectedSemanticTokens == null
        }
        .forEach { scenario ->
            test("${scenario.file}: ${scenario.name}") {
                val actual = computeDiagnostics(scenario.docs).filterValues { it.isNotEmpty() }
                    .mapValues { (_, diags) -> diags.map { it.withoutCodeAndData() } }
                actual shouldBe scenario.expectedDiagnostics
            }
        }
})

private fun Diagnostic.withoutCodeAndData(): Diagnostic =
    Diagnostic(range, Diagnostics.messageText(this), severity, source)

private fun computeDiagnostics(docs: List<LspDoc>): Map<String, List<Diagnostic>> {
    val pool = DocumentPool()
    val context = ContextSet(pool).fallback
    docs.filter { it.uri.endsWith(".xdls") }
        .forEach { pool.upsert(it.uri, it.text) }
    context.rebuild()

    val result = mutableMapOf<String, List<Diagnostic>>()
    context.schemaDiagnostics().forEach { (uri, diags) -> result[uri] = diags }

    docs.filter { it.uri.endsWith(".xdl") }.forEach { doc ->
        result[doc.uri] = diagnosticsForXdl(doc, context.universe.registry)
    }
    return result
}

private fun diagnosticsForXdl(doc: LspDoc, registry: SchemaRegistry): List<Diagnostic> =
    when (val parsed = DataParser.parse(doc.uri, doc.text)) {
        is ParseResult.Valid -> {
            val evalResult = Evaluator.evaluate(
                registry,
                parsed.file,
                parsed.sourceMap,
            )
            evalResult.errors.map { Diagnostics.fromEvalError(it, parsed.sourceMap) }
        }
        is ParseResult.Invalid -> parsed.errors.map {
            Diagnostics.fromParseError(it, parsed.sourceMap, Diagnostics.SOURCE_XDL_PARSE)
        }
    }
